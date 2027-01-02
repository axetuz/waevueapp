//! What the app asks from the system.

/// Opens a web page in the browser of the user.
#[cfg(windows)]
pub fn open_page(url: &str) -> Result<(), String> {
    use windows_sys::{
        Win32::UI::{Shell::ShellExecuteW, WindowsAndMessaging::SW_SHOWNORMAL},
        w,
    };
    let page: Vec<u16> = url.encode_utf16().chain([0]).collect();
    let none = std::ptr::null();
    // SAFETY: the texts end with a zero and live through the call.
    let result = unsafe {
        ShellExecuteW(
            std::ptr::null_mut(),
            w!("open"),
            page.as_ptr(),
            none,
            none,
            SW_SHOWNORMAL,
        )
    };
    // As documented, more than 32 is a success.
    if result as usize > 32 {
        Ok(())
    } else {
        Err(not_opened(url))
    }
}

#[cfg(unix)]
pub fn open_page(url: &str) -> Result<(), String> {
    use std::process::{Command, Stdio};
    let program = if cfg!(target_os = "macos") {
        "/usr/bin/open"
    } else {
        "xdg-open"
    };
    let mut child = Command::new(program)
        .arg(url)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|_| not_opened(url))?;
    // It may run as long as the browser does.
    std::thread::spawn(move || child.wait());
    Ok(())
}

fn not_opened(url: &str) -> String {
    format!("Не удалось открыть браузер. Адрес: {url}")
}

/// The end of an app that has no window to tell the reason in.
pub fn fail(text: &str) -> ! {
    eprintln!("{text}");
    #[cfg(windows)]
    {
        use windows_sys::{
            Win32::UI::WindowsAndMessaging::{MB_ICONERROR, MessageBoxW},
            w,
        };
        let text: Vec<u16> = text.encode_utf16().chain([0]).collect();
        let nobody = std::ptr::null_mut();
        // SAFETY: both texts end with a zero and live through the call.
        unsafe { MessageBoxW(nobody, text.as_ptr(), w!("Waevue"), MB_ICONERROR) };
    }
    std::process::exit(1)
}

/// The argument that the system starts the app with.
pub const AUTOSTART: &str = "--autostart";

/// Whether the system starts the app when the user signs in.
#[cfg(windows)]
pub fn is_autostarted() -> bool {
    use windows_sys::Win32::System::Registry::{
        HKEY_CURRENT_USER, RRF_RT_REG_BINARY, RRF_RT_REG_SZ, RegGetValueW,
    };
    let read = |key, kinds, buffer: &mut [u8]| {
        let mut size = buffer.len() as u32;
        // SAFETY: the names end with a zero, the size is the one of the buffer.
        let result = unsafe {
            RegGetValueW(
                HKEY_CURRENT_USER,
                key,
                VALUE,
                kinds,
                std::ptr::null_mut(),
                buffer.as_mut_ptr().cast(),
                &mut size,
            )
        };
        result == 0 && size > 0
    };
    let mut command = vec![0; 4096];
    let mut switch = [0; 12];
    // The Task Manager switches a program off with an odd number here and leaves the command where it is.
    read(RUN, RRF_RT_REG_SZ, &mut command)
        && !(read(APPROVED, RRF_RT_REG_BINARY, &mut switch) && switch[0] % 2 == 1)
}

#[cfg(windows)]
const RUN: *const u16 = windows_sys::w!("Software\\Microsoft\\Windows\\CurrentVersion\\Run");
#[cfg(windows)]
const APPROVED: *const u16 =
    windows_sys::w!("Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run");
/// The uninstaller of Tauri removes the value with this name.
#[cfg(windows)]
const VALUE: *const u16 = windows_sys::w!("Waevue");

#[cfg(windows)]
pub fn set_autostart(on: bool) -> Result<(), String> {
    use windows_sys::Win32::{
        Foundation::ERROR_FILE_NOT_FOUND,
        System::Registry::{HKEY_CURRENT_USER, REG_SZ, RegDeleteKeyValueW, RegSetKeyValueW},
    };
    let program = program()?;
    let command: Vec<u16> = format!("\"{program}\" {AUTOSTART}")
        .encode_utf16()
        .chain([0])
        .collect();
    // SAFETY: the texts end with a zero, the size is the one of the command in bytes.
    let result = unsafe {
        RegDeleteKeyValueW(HKEY_CURRENT_USER, APPROVED, VALUE);
        if on {
            let size = (command.len() * 2) as u32;
            RegSetKeyValueW(
                HKEY_CURRENT_USER,
                RUN,
                VALUE,
                REG_SZ,
                command.as_ptr().cast(),
                size,
            )
        } else {
            RegDeleteKeyValueW(HKEY_CURRENT_USER, RUN, VALUE)
        }
    };
    if result == 0 || !on && result == ERROR_FILE_NOT_FOUND {
        Ok(())
    } else {
        let error = std::io::Error::from_raw_os_error(result as i32);
        Err(format!("Автозапуск не изменён: {error}"))
    }
}

/// The file that tells the desktop to start the app.
#[cfg(unix)]
fn autostart_file() -> Option<std::path::PathBuf> {
    use std::path::PathBuf;
    let folder = |name: &str| {
        std::env::var_os(name)
            .map(PathBuf::from)
            .filter(|path| path.is_absolute())
    };
    if cfg!(target_os = "macos") {
        Some(folder("HOME")?.join("Library/LaunchAgents/app.waevue.desktop.plist"))
    } else {
        let config = folder("XDG_CONFIG_HOME").or_else(|| Some(folder("HOME")?.join(".config")))?;
        Some(config.join("autostart/waevue.desktop"))
    }
}

#[cfg(unix)]
pub fn is_autostarted() -> bool {
    autostart_file()
        .and_then(|path| std::fs::read_to_string(path).ok())
        // Desktops switch a program off with a line in its file.
        .is_some_and(|text| {
            !text
                .lines()
                .any(|line| line == "Hidden=true" || line == "X-GNOME-Autostart-enabled=false")
        })
}

#[cfg(unix)]
pub fn set_autostart(on: bool) -> Result<(), String> {
    use std::{fs, io};
    let error = |error: io::Error| format!("Автозапуск не изменён: {error}");
    let path = autostart_file().ok_or("Автозапуск не изменён: нет домашней папки")?;
    if !on {
        return match fs::remove_file(path) {
            Err(e) if e.kind() != io::ErrorKind::NotFound => Err(error(e)),
            _ => Ok(()),
        };
    }
    if let Some(folder) = path.parent() {
        fs::create_dir_all(folder).map_err(error)?;
    }
    fs::write(path, autostart_text(&program()?)).map_err(error)
}

#[cfg(any(unix, test))]
fn autostart_text(program: &str) -> String {
    if cfg!(target_os = "macos") {
        let program = program
            .replace('&', "&amp;")
            .replace('<', "&lt;")
            .replace('>', "&gt;");
        format!(
            r#"<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>app.waevue.desktop</string>
  <key>ProgramArguments</key><array><string>{program}</string><string>{AUTOSTART}</string></array>
  <key>RunAtLoad</key><true/>
  <key>ProcessType</key><string>Interactive</string>
</dict>
</plist>
"#
        )
    } else {
        // Inside the quotes of a command these have a meaning, and "%" has one everywhere.
        let mut quoted = String::new();
        for c in program.chars() {
            match c {
                '\\' => quoted.push_str(r"\\\\"),
                '"' | '`' | '$' => quoted.extend(['\\', '\\', c]),
                '%' => quoted.push_str("%%"),
                c => quoted.push(c),
            }
        }
        format!(
            "[Desktop Entry]\nType=Application\nName=Waevue\nExec=\"{quoted}\" {AUTOSTART}\nIcon=waevue\nTerminal=false\n"
        )
    }
}

fn program() -> Result<String, String> {
    let program = std::env::current_exe().map_err(|e| format!("Автозапуск не изменён: {e}"))?;
    program
        .into_os_string()
        .into_string()
        .map_err(|_| "Автозапуск не изменён: в пути к приложению есть недопустимые символы".into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn autostart_files() {
        let text = autostart_text("/opt/a b/100% $x");
        if cfg!(target_os = "macos") {
            assert!(text.contains("<string>/opt/a b/100% $x</string><string>--autostart</string>"));
        } else {
            assert!(
                text.contains("\nExec=\"/opt/a b/100%% \\\\$x\" --autostart\n"),
                "{text}"
            );
        }
    }
}
