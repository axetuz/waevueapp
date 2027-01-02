//! Starts the service with the rights of an administrator: the system asks for the password or the consent.

use std::path::Path;

const REFUSED: &str = "Без прав администратора VPN не включить";
const NAME: &str = if cfg!(windows) {
    "waevue-service.exe"
} else {
    "waevue-service"
};

/// `waevue-service install`, which ends when the service is there, or `waevue-service session` for a portable
/// app, which ends after the app and removes the service.
pub fn start(folder: &Path, portable: bool) -> Result<Helper, String> {
    let program = folder.join(NAME);
    if !program.is_file() {
        return Err(
            "Рядом с приложением нет файлов службы. Распакуйте архив целиком или переустановите Waevue."
                .into(),
        );
    }
    Helper::start(&program, portable)
}

#[cfg(windows)]
pub struct Helper(std::os::windows::io::OwnedHandle);

#[cfg(windows)]
impl Helper {
    fn start(program: &Path, portable: bool) -> Result<Self, String> {
        use std::os::windows::{ffi::OsStrExt, io::FromRawHandle};
        use windows_sys::{
            Win32::UI::{
                Shell::{SEE_MASK_NOCLOSEPROCESS, SHELLEXECUTEINFOW, ShellExecuteExW},
                WindowsAndMessaging::SW_HIDE,
            },
            w,
        };
        let program: Vec<u16> = program.as_os_str().encode_wide().chain([0]).collect();
        let command = if portable {
            // The service watches this process.
            format!("session {}", std::process::id())
        } else {
            "install".into()
        };
        let command: Vec<u16> = command.encode_utf16().chain([0]).collect();
        let mut info = SHELLEXECUTEINFOW {
            cbSize: size_of::<SHELLEXECUTEINFOW>() as u32,
            fMask: SEE_MASK_NOCLOSEPROCESS,
            lpVerb: w!("runas"),
            lpFile: program.as_ptr(),
            lpParameters: command.as_ptr(),
            nShow: SW_HIDE,
            ..Default::default()
        };
        // SAFETY: the texts end with a zero and live through the call; the handle has no other owner.
        unsafe {
            if ShellExecuteExW(&mut info) == 0 {
                let error = std::io::Error::last_os_error();
                return Err(match error.raw_os_error() {
                    Some(1223) => REFUSED.into(), // ERROR_CANCELLED
                    _ => format!("Служба не запущена: {error}"),
                });
            }
            if info.hProcess.is_null() {
                return Err(REFUSED.into());
            }
            Ok(Self(FromRawHandle::from_raw_handle(info.hProcess)))
        }
    }

    /// None while it runs.
    pub fn result(&mut self) -> Option<Result<(), String>> {
        use std::os::windows::io::AsRawHandle;
        use windows_sys::Win32::{
            Foundation::WAIT_TIMEOUT,
            System::Threading::{GetExitCodeProcess, WaitForSingleObject},
        };
        let mut code = 1;
        // SAFETY: the handle is open as long as `self` lives.
        unsafe {
            if WaitForSingleObject(self.0.as_raw_handle(), 0) == WAIT_TIMEOUT {
                return None;
            }
            GetExitCodeProcess(self.0.as_raw_handle(), &mut code);
        }
        // The text of the program itself is lost with its hidden console. A code above 1 is one of Windows.
        Some(match code {
            0 => Ok(()),
            1 => Err("Служба не запущена. Перезагрузите компьютер и повторите.".into()),
            code => Err(format!(
                "Служба не запущена: {}",
                std::io::Error::from_raw_os_error(code as i32)
            )),
        })
    }
}

/// The input of the child stays open as long as the app runs: its end is the sign for `session`.
#[cfg(unix)]
pub struct Helper(std::process::Child);

#[cfg(unix)]
impl Helper {
    fn start(program: &Path, portable: bool) -> Result<Self, String> {
        use std::process::{Command, Stdio};
        let mut command;
        if cfg!(target_os = "macos") {
            // The path is an argument of the script, not a part of its text.
            command = Command::new("/usr/bin/osascript");
            command
                .args(["-e", "on run argv", "-e"])
                .arg(r#"do shell script (quoted form of item 1 of argv) & " install" with administrator privileges"#)
                .args(["-e", "end run"])
                .arg(program);
        } else {
            command = Command::new("pkexec");
            command
                .arg(program)
                .arg(if portable { "session" } else { "install" });
        }
        command
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::piped())
            .spawn()
            .map(Self)
            .map_err(|e| format!("Служба не запущена: {e}"))
    }

    /// None while it runs.
    pub fn result(&mut self) -> Option<Result<(), String>> {
        let status = match self.0.try_wait() {
            Ok(None) => return None,
            Ok(Some(status)) => status,
            Err(e) => return Some(Err(format!("Служба не запущена: {e}"))),
        };
        if status.success() {
            return Some(Ok(()));
        }
        let mut text = String::new();
        if let Some(mut errors) = self.0.stderr.take() {
            let _ = std::io::Read::read_to_string(&mut errors, &mut text);
        }
        let refused = if cfg!(target_os = "macos") {
            text.contains("-128")
        } else {
            matches!(status.code(), Some(126 | 127))
        };
        Some(Err(if refused {
            REFUSED.into()
        } else {
            format!("Служба не запущена: {}", text.trim())
        }))
    }
}
