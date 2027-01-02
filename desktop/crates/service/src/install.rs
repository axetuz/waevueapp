//! Registers the service with the system. It runs with the highest rights, so its files must lie where only
//! administrators can write: from any other place (a disk image, a folder of the user) they are copied first.

use crate::Outcome;
use std::{
    fs,
    path::{Path, PathBuf},
};

/// Everything the service needs, next to its own program.
const FILES: &[&str] = &[
    #[cfg(windows)]
    "waevue-service.exe",
    #[cfg(windows)]
    "waevue-engine.exe",
    #[cfg(windows)]
    "waevue-mihomo.exe",
    #[cfg(windows)]
    "wintun.dll",
    #[cfg(unix)]
    "waevue-service",
    #[cfg(unix)]
    "waevue-engine",
    #[cfg(unix)]
    "waevue-mihomo",
    "geoip.dat",
    "geosite.dat",
];

/// The two services there can be. Both answer on the same channel, so only one of them runs at a time.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    Installed,
    /// Of a portable app. It runs while the app does, and nothing of it stays.
    #[cfg(not(target_os = "macos"))]
    Portable,
}

/// The folder of this program, with everything the service needs.
fn source() -> Outcome<PathBuf> {
    let source = std::env::current_exe()?
        .canonicalize()?
        .parent()
        .ok_or("нет папки службы")?
        .to_owned();
    for name in FILES {
        fs::metadata(source.join(name)).inspect_err(|_| eprint!("{name}: "))?;
    }
    Ok(source)
}

pub fn install() -> Outcome {
    let source = source()?;
    #[cfg(not(target_os = "macos"))]
    system::remove(Kind::Portable)?;
    system::remove(Kind::Installed)?;
    let home = if system::is_protected(&source) {
        source
    } else {
        copy(&source, Kind::Installed)?
    };
    system::register(&home)
}

/// The service of a portable app. Its files are copied like those of an installed one, since the user can
/// write to the folder of the app. An installed service of another version makes way meanwhile.
#[cfg(not(target_os = "macos"))]
pub fn session() -> Outcome {
    let source = source()?;
    let paused = system::pause()?;
    // The first step is for what a power failure has left.
    let result = uninstall(Kind::Portable)
        .and_then(|()| copy(&source, Kind::Portable))
        .and_then(|home| system::serve(&home));
    let result = result.and(uninstall(Kind::Portable));
    if paused {
        system::resume()?;
    }
    result
}

pub fn uninstall(kind: Kind) -> Outcome {
    system::remove(kind)?;
    crate::dns::restore_after_crash();
    let home = system::home(kind)?;
    // A folder of a package is left to the package manager.
    let own = std::env::current_exe()?.canonicalize()?;
    if home.exists() && !own.starts_with(&home) {
        // Windows keeps the files of a program for a moment after its end.
        let mut tries = 20;
        while let Err(e) = fs::remove_dir_all(&home) {
            tries -= 1;
            if tries == 0 {
                return Err(e.into());
            }
            std::thread::sleep(std::time::Duration::from_millis(250));
        }
    }
    Ok(())
}

fn copy(source: &Path, kind: Kind) -> Outcome<PathBuf> {
    let home = system::home(kind)?;
    if home.exists() {
        fs::remove_dir_all(&home)?;
    }
    system::create_home(&home)?;
    for name in FILES {
        // The error itself goes on as it is: its code is all that Windows tells the app.
        fs::copy(source.join(name), home.join(name)).inspect_err(|_| eprint!("{name}: "))?;
    }
    system::seal(&home, FILES)?;
    Ok(home)
}

#[cfg(unix)]
mod unix {
    use super::*;
    use std::os::unix::fs::{MetadataExt, PermissionsExt, chown};

    /// Whether root owns the folder and all above it, and nobody else may write there.
    pub fn is_protected(folder: &Path) -> bool {
        folder.ancestors().all(|path| {
            fs::metadata(path).is_ok_and(|data| data.uid() == 0 && data.mode() & 0o022 == 0)
        }) && FILES.iter().all(|name| {
            fs::symlink_metadata(folder.join(name))
                .is_ok_and(|data| data.is_file() && data.uid() == 0 && data.mode() & 0o022 == 0)
        })
    }

    pub fn create_home(home: &Path) -> Outcome {
        fs::create_dir_all(home)?;
        fs::set_permissions(home, fs::Permissions::from_mode(0o755))?;
        Ok(())
    }

    pub fn seal(home: &Path, files: &[&str]) -> Outcome {
        for name in files {
            let path = home.join(name);
            chown(&path, Some(0), Some(0))?;
            let mode = if name.ends_with(".dat") { 0o644 } else { 0o755 };
            fs::set_permissions(&path, fs::Permissions::from_mode(mode))?;
        }
        if is_protected(home) {
            Ok(())
        } else {
            Err(format!("{}: папка доступна для записи", home.display()).into())
        }
    }

    pub fn command(program: &str, arguments: &[&str]) -> Outcome {
        let output = std::process::Command::new(program)
            .args(arguments)
            .output()?;
        if output.status.success() {
            return Ok(());
        }
        Err(format!(
            "{program} {}: {}",
            arguments.join(" "),
            String::from_utf8_lossy(&output.stderr).trim()
        )
        .into())
    }
}

#[cfg(target_os = "linux")]
mod system {
    pub use super::unix::{create_home, is_protected, seal};
    use super::{unix::command, *};

    /// The name of the service and its file. The one of a portable app is gone after a restart of the computer.
    fn unit(kind: Kind) -> (&'static str, &'static str) {
        match kind {
            Kind::Installed => ("waevue.service", "/etc/systemd/system/waevue.service"),
            Kind::Portable => (
                "waevue-portable.service",
                "/run/systemd/system/waevue-portable.service",
            ),
        }
    }

    pub fn home(kind: Kind) -> Outcome<PathBuf> {
        Ok(match kind {
            Kind::Installed => "/usr/local/lib/waevue",
            Kind::Portable => "/usr/local/lib/waevue-portable",
        }
        .into())
    }

    fn write(kind: Kind, home: &Path) -> Outcome {
        if !Path::new("/run/systemd/system").exists() {
            return Err("Служба Waevue работает только с systemd".into());
        }
        let text = include_str!("../files/waevue.service")
            .replace("@HOME@", home.to_str().ok_or("имя папки")?);
        fs::write(unit(kind).1, text)?;
        command("systemctl", &["daemon-reload"])
    }

    pub fn register(home: &Path) -> Outcome {
        write(Kind::Installed, home)?;
        command("systemctl", &["enable", "--now", unit(Kind::Installed).0])
    }

    /// Stops the installed service. Returns whether it was running.
    pub fn pause() -> Outcome<bool> {
        let (name, _) = unit(Kind::Installed);
        let running = command("systemctl", &["is-active", "--quiet", name]).is_ok();
        if running {
            command("systemctl", &["stop", name])?;
        }
        Ok(running)
    }

    pub fn resume() -> Outcome {
        command("systemctl", &["start", unit(Kind::Installed).0])
    }

    /// Runs the service until the app closes the input of this program, which its end does as well.
    pub fn serve(home: &Path) -> Outcome {
        write(Kind::Portable, home)?;
        command("systemctl", &["start", unit(Kind::Portable).0])?;
        let (sender, closed) = tokio::sync::oneshot::channel::<()>();
        std::thread::spawn(move || {
            let _ = std::io::copy(&mut std::io::stdin(), &mut std::io::sink());
            drop(sender);
        });
        crate::runtime()?.block_on(async {
            tokio::select! {
                _ = closed => {}
                () = crate::stop_signal() => {}
            }
        });
        Ok(())
    }

    pub fn remove(kind: Kind) -> Outcome {
        let (name, file) = unit(kind);
        if Path::new(file).exists() {
            let _ = command("systemctl", &["disable", "--now", name]);
            fs::remove_file(file)?;
            let _ = command("systemctl", &["daemon-reload"]);
        }
        Ok(())
    }
}

#[cfg(target_os = "macos")]
mod system {
    pub use super::unix::{create_home, is_protected, seal};
    use super::{unix::command, *};
    use std::os::unix::fs::{PermissionsExt, chown};

    const LAUNCHCTL: &str = "/bin/launchctl";
    const PLIST: &str = "/Library/LaunchDaemons/app.waevue.service.plist";

    pub fn home(_kind: Kind) -> Outcome<PathBuf> {
        Ok("/Library/PrivilegedHelperTools/app.waevue.service".into())
    }

    pub fn register(home: &Path) -> Outcome {
        let plist = include_str!("../files/app.waevue.service.plist");
        fs::write(
            PLIST,
            plist.replace("@HOME@", home.to_str().ok_or("имя папки")?),
        )?;
        chown(PLIST, Some(0), Some(0))?;
        fs::set_permissions(PLIST, fs::Permissions::from_mode(0o644))?;
        command(LAUNCHCTL, &["bootstrap", "system", PLIST])
    }

    pub fn remove(_kind: Kind) -> Outcome {
        if Path::new(PLIST).exists() {
            let _ = command(LAUNCHCTL, &["bootout", "system/app.waevue.service"]);
            fs::remove_file(PLIST)?;
        }
        Ok(())
    }
}

#[cfg(windows)]
mod system {
    use super::*;
    pub use crate::windows::{home, is_protected, pause, register, remove, resume, serve};

    /// Program Files gives its own access rules to whatever is made in it.
    pub fn create_home(home: &Path) -> Outcome {
        Ok(fs::create_dir_all(home)?)
    }

    pub fn seal(_home: &Path, _files: &[&str]) -> Outcome {
        Ok(())
    }
}
