//! The Windows service: its registration and its life under the service manager.

use crate::{Outcome, install::Kind, runtime, server};
use std::{
    error::Error,
    ffi::{OsStr, OsString},
    io,
    os::windows::ffi::OsStringExt,
    path::{Path, PathBuf},
    ptr::null_mut,
    sync::Mutex,
    time::Duration,
};
use tokio::sync::oneshot;
use windows_service::{
    define_windows_service,
    service::{
        Service, ServiceAccess, ServiceAction, ServiceActionType, ServiceControl,
        ServiceControlAccept, ServiceErrorControl, ServiceExitCode, ServiceFailureActions,
        ServiceFailureResetPeriod, ServiceInfo, ServiceStartType, ServiceState, ServiceStatus,
        ServiceType,
    },
    service_control_handler::{self, ServiceControlHandlerResult},
    service_dispatcher,
    service_manager::{ServiceManager, ServiceManagerAccess},
};
use windows_sys::Win32::{
    Foundation::CloseHandle,
    System::{
        Com::CoTaskMemFree,
        Threading::{INFINITE, OpenProcess, PROCESS_SYNCHRONIZE, WaitForSingleObject},
    },
    UI::Shell::{FOLDERID_ProgramFiles, SHGetKnownFolderPath},
};

const TYPE: ServiceType = ServiceType::OWN_PROCESS;
const NOT_INSTALLED: i32 = 1060; // ERROR_SERVICE_DOES_NOT_EXIST
const NOT_STOPPED: i32 = 1053; // ERROR_SERVICE_REQUEST_TIMEOUT

/// The code that this program and the service end with when Windows was the one to refuse.
const UNKNOWN: i32 = 1;

define_windows_service!(entry, main);

fn name(kind: Kind) -> &'static str {
    match kind {
        Kind::Installed => "WaevueService",
        Kind::Portable => "WaevuePortable",
    }
}

/// The process of the portable app, the second argument of this program.
fn app() -> Option<u32> {
    std::env::args().nth(2)?.parse().ok()
}

/// The error of the system behind an error, which the app then tells in the words of Windows.
pub fn code(error: &(dyn Error + 'static)) -> i32 {
    let system = match error.downcast_ref::<windows_service::Error>() {
        Some(windows_service::Error::Winapi(e)) => Some(e),
        _ => error.downcast_ref::<io::Error>(),
    };
    system.and_then(io::Error::raw_os_error).unwrap_or(UNKNOWN)
}

pub fn dispatch() -> Outcome {
    Ok(service_dispatcher::start(own_name(), entry)?)
}

fn own_name() -> &'static str {
    name(app().map_or(Kind::Installed, |_| Kind::Portable))
}

fn main(_arguments: Vec<OsString>) {
    // There is nobody to tell about an error: the service manager sees that the service has stopped.
    let _ = run();
}

fn run() -> Outcome {
    let (sender, stop) = oneshot::channel();
    let sender = Mutex::new(Some(sender));
    let handle = service_control_handler::register(own_name(), move |control| match control {
        ServiceControl::Stop | ServiceControl::Shutdown => {
            if let Some(sender) = sender.lock().ok().and_then(|mut sender| sender.take()) {
                let _ = sender.send(());
            }
            ServiceControlHandlerResult::NoError
        }
        ServiceControl::Interrogate => ServiceControlHandlerResult::NoError,
        _ => ServiceControlHandlerResult::NotImplemented,
    })?;
    let report = |state, failed: i32| {
        handle.set_service_status(ServiceStatus {
            service_type: TYPE,
            current_state: state,
            controls_accepted: match state {
                ServiceState::Running => {
                    ServiceControlAccept::STOP | ServiceControlAccept::SHUTDOWN
                }
                _ => ServiceControlAccept::empty(),
            },
            exit_code: if failed == 0 {
                ServiceExitCode::Win32(0)
            } else {
                ServiceExitCode::ServiceSpecific(failed as u32)
            },
            checkpoint: 0,
            wait_hint: Duration::from_secs(15),
            process_id: None,
        })
    };
    report(ServiceState::Running, 0)?;
    let result = runtime().map_err(Into::into).and_then(|runtime| {
        runtime.block_on(server::serve(async {
            match app() {
                // The service of a portable app ends with it.
                Some(app) => tokio::select! {
                    _ = stop => {}
                    _ = end_of(app) => {}
                },
                None => drop(stop.await),
            }
            let _ = report(ServiceState::StopPending, 0);
        }))
    });
    let failed = result.as_ref().err().map_or(0, |e| code(&**e));
    report(ServiceState::Stopped, failed)?;
    result
}

/// Resolves when the process is gone.
fn end_of(process: u32) -> oneshot::Receiver<()> {
    let (sender, receiver) = oneshot::channel();
    std::thread::spawn(move || {
        // SAFETY: the handle is checked, and closed after the wait.
        unsafe {
            let handle = OpenProcess(PROCESS_SYNCHRONIZE, 0, process);
            if !handle.is_null() {
                WaitForSingleObject(handle, INFINITE);
                CloseHandle(handle);
            }
        }
        drop(sender);
    });
    receiver
}

/// Asked from the system: a variable of the environment could name any folder.
fn program_files() -> Outcome<PathBuf> {
    let mut text: *mut u16 = null_mut();
    // SAFETY: the text ends with a zero and is freed after it has been copied.
    unsafe {
        let result = SHGetKnownFolderPath(&FOLDERID_ProgramFiles, 0, null_mut(), &mut text);
        let folder = (result == 0).then(|| {
            let length = (0..).take_while(|&i| *text.add(i) != 0).count();
            PathBuf::from(OsString::from_wide(std::slice::from_raw_parts(
                text, length,
            )))
        });
        CoTaskMemFree(text.cast());
        folder.ok_or_else(|| "Windows не назвала папку Program Files".into())
    }
}

pub fn home(kind: Kind) -> Outcome<PathBuf> {
    Ok(program_files()?.join(match kind {
        Kind::Installed => "Waevue Service",
        Kind::Portable => "Waevue Portable",
    }))
}

pub fn is_protected(folder: &Path) -> bool {
    program_files()
        .and_then(|path| Ok(path.canonicalize()?))
        .is_ok_and(|path| folder.starts_with(path))
}

pub fn register(home: &Path) -> Outcome {
    create(home, None)
}

/// Runs the service until the portable app has ended.
pub fn serve(home: &Path) -> Outcome {
    create(home, Some(app().ok_or("нет номера процесса")?))?;
    let Some(service) = open(Kind::Portable, ServiceAccess::QUERY_STATUS)? else {
        return Ok(());
    };
    loop {
        let status = service.query_status()?;
        if status.current_state == ServiceState::Stopped {
            return match status.exit_code {
                ServiceExitCode::Win32(0) => Ok(()),
                ServiceExitCode::Win32(code) | ServiceExitCode::ServiceSpecific(code) => {
                    Err(io::Error::from_raw_os_error(code as i32).into())
                }
            };
        }
        std::thread::sleep(Duration::from_millis(500));
    }
}

/// None when there is no such service.
fn open(kind: Kind, access: ServiceAccess) -> Outcome<Option<Service>> {
    let manager = ServiceManager::local_computer(None::<&str>, ServiceManagerAccess::CONNECT)?;
    match manager.open_service(name(kind), access) {
        Ok(service) => Ok(Some(service)),
        Err(windows_service::Error::Winapi(e)) if e.raw_os_error() == Some(NOT_INSTALLED) => {
            Ok(None)
        }
        Err(e) => Err(e.into()),
    }
}

/// Returns whether the service has stopped.
fn stop(service: &Service) -> Outcome<bool> {
    let _ = service.stop();
    for _ in 0..100 {
        if service.query_status()?.current_state == ServiceState::Stopped {
            return Ok(true);
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    Ok(false)
}

/// Stops the installed service. Returns whether it was running.
pub fn pause() -> Outcome<bool> {
    let access = ServiceAccess::STOP | ServiceAccess::QUERY_STATUS;
    let Some(service) = open(Kind::Installed, access)? else {
        return Ok(false);
    };
    if service.query_status()?.current_state == ServiceState::Stopped {
        return Ok(false);
    }
    if !stop(&service)? {
        return Err(io::Error::from_raw_os_error(NOT_STOPPED).into());
    }
    Ok(true)
}

pub fn resume() -> Outcome {
    if let Some(service) = open(Kind::Installed, ServiceAccess::START)? {
        service.start(&[] as &[&OsStr])?;
    }
    Ok(())
}

fn create(home: &Path, app: Option<u32>) -> Outcome {
    let kind = app.map_or(Kind::Installed, |_| Kind::Portable);
    // canonicalize() gives \\?\C:\..., which the service manager and people read worse.
    let home = home.to_str().ok_or("имя папки")?;
    let program = Path::new(home.strip_prefix(r"\\?\").unwrap_or(home)).join("waevue-service.exe");
    let manager =
        ServiceManager::local_computer(None::<&str>, ServiceManagerAccess::CREATE_SERVICE)?;
    let service = manager.create_service(
        &ServiceInfo {
            name: name(kind).into(),
            display_name: match kind {
                Kind::Installed => "Waevue VPN",
                Kind::Portable => "Waevue VPN (portable)",
            }
            .into(),
            service_type: TYPE,
            start_type: if app.is_some() {
                ServiceStartType::OnDemand
            } else {
                ServiceStartType::AutoStart
            },
            error_control: ServiceErrorControl::Normal,
            executable_path: program,
            launch_arguments: std::iter::once("service".into())
                .chain(app.map(|app| app.to_string().into()))
                .collect(),
            dependencies: vec![],
            account_name: None, // LocalSystem: Wintun and the filters need it
            account_password: None,
        },
        ServiceAccess::CHANGE_CONFIG | ServiceAccess::START,
    )?;
    service.set_description(
        "Создаёт защищённый туннель Waevue и настраивает сеть, пока VPN включён.",
    )?;
    if app.is_some() {
        return Ok(service.start(&[] as &[&OsStr])?);
    }
    let again = ServiceAction {
        action_type: ServiceActionType::Restart,
        delay: Duration::from_secs(2),
    };
    service.update_failure_actions(ServiceFailureActions {
        reset_period: ServiceFailureResetPeriod::After(Duration::from_secs(3600)),
        reboot_msg: None,
        command: None,
        actions: Some(vec![again.clone(), again.clone(), again]),
    })?;
    Ok(service.start(&[] as &[&OsStr])?)
}

pub fn remove(kind: Kind) -> Outcome {
    let access = ServiceAccess::STOP | ServiceAccess::QUERY_STATUS | ServiceAccess::DELETE;
    let Some(service) = open(kind, access)? else {
        return Ok(());
    };
    stop(&service)?;
    service.delete()?;
    drop(service);
    // The name is free again when every program has closed the service.
    for _ in 0..50 {
        if !matches!(open(kind, ServiceAccess::QUERY_STATUS), Ok(Some(_))) {
            break;
        }
        std::thread::sleep(Duration::from_millis(100));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn codes_of_errors() {
        let refused = || io::Error::from_raw_os_error(5);
        let told = |error: Box<dyn Error>| code(&*error);
        assert_eq!(told(refused().into()), 5);
        assert_eq!(told(windows_service::Error::Winapi(refused()).into()), 5);
        assert_eq!(told("words".into()), UNKNOWN);
    }
}
