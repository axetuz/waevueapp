//! The DNS servers of the system while the tunnel runs. On Windows Xray sets them on its interface and
//! filters the others; on Linux and macOS it leaves that to us. What was there before is kept in a file of
//! root, so that a crash or a power cut does not leave the computer with the servers of a tunnel that is gone.

pub use system::{apply, restore_after_crash, revert};

#[cfg(windows)]
mod system {
    pub async fn apply(_servers: &[String]) -> Result<(), String> {
        Ok(())
    }
    pub async fn revert() {}
    pub fn restore_after_crash() {}
}

#[cfg(target_os = "linux")]
mod system {
    use std::{fs, os::unix::fs::PermissionsExt, path::Path};
    use tokio::process::Command;

    const RESOLV: &str = "/etc/resolv.conf";
    const FOLDER: &str = "/var/lib/waevue";
    const SAVED: &str = "/var/lib/waevue/resolv.conf";
    const MARK: &str =
        "# Waevue: the DNS of the VPN. The previous file comes back when it is turned off.\n";
    /// See desktop.go.
    const INTERFACE: &str = "waevue0";

    pub async fn apply(servers: &[String]) -> Result<(), String> {
        if resolved_is_used() {
            let servers: Vec<&str> = servers.iter().map(String::as_str).collect();
            resolvectl("dns", &servers).await?;
            // Every name goes to this interface, not only those that no other one claims.
            resolvectl("domain", &["~."]).await?;
            resolvectl("default-route", &["true"]).await?;
            let _ = Command::new("resolvectl")
                .arg("flush-caches")
                .output()
                .await;
            return Ok(());
        }
        replace_file(servers).map_err(|e| format!("{RESOLV}: {e}"))
    }

    /// The settings in systemd-resolved belong to the interface and go away with it.
    pub async fn revert() {
        restore_after_crash();
    }

    fn resolved_is_used() -> bool {
        // The name of the folder, or the address of its local server in a plain file.
        fs::canonicalize(RESOLV).is_ok_and(|path| path.starts_with("/run/systemd/resolve"))
            || fs::read_to_string(RESOLV).is_ok_and(|text| {
                text.lines()
                    .any(|line| line.trim() == "nameserver 127.0.0.53")
            })
    }

    async fn resolvectl(action: &str, values: &[&str]) -> Result<(), String> {
        let output = Command::new("resolvectl")
            .args([action, INTERFACE])
            .args(values)
            .output()
            .await;
        match output {
            Ok(output) if output.status.success() => Ok(()),
            Ok(output) => Err(format!(
                "resolvectl {action}: {}",
                String::from_utf8_lossy(&output.stderr).trim()
            )),
            Err(e) => Err(format!("resolvectl: {e}")),
        }
    }

    fn replace_file(servers: &[String]) -> std::io::Result<()> {
        let before = fs::read_to_string(RESOLV)?;
        if !before.starts_with(MARK) {
            fs::create_dir_all(FOLDER)?;
            fs::set_permissions(FOLDER, fs::Permissions::from_mode(0o700))?;
            fs::write(SAVED, &before)?;
        }
        let mut text = String::from(MARK);
        for server in servers {
            text += &format!("nameserver {server}\n");
        }
        // Written in place: the path may be a link or, in a container, a mount.
        fs::write(RESOLV, text)
    }

    pub fn restore_after_crash() {
        let Ok(saved) = fs::read_to_string(SAVED) else {
            return;
        };
        // Something else may have written the file since, a DHCP client for example: then it knows better.
        let ours = fs::read_to_string(RESOLV).is_ok_and(|text| text.starts_with(MARK));
        if !ours || !Path::new(RESOLV).exists() || fs::write(RESOLV, saved).is_ok() {
            let _ = fs::remove_file(SAVED);
        }
    }
}

#[cfg(target_os = "macos")]
mod system {
    use std::{
        collections::BTreeMap,
        fs,
        io::Write,
        process::{Command, Stdio},
    };

    const NETWORKSETUP: &str = "/usr/sbin/networksetup";
    const FOLDER: &str = "/Library/Application Support/Waevue";
    const SAVED: &str = "/Library/Application Support/Waevue/dns.json";

    pub async fn apply(servers: &[String]) -> Result<(), String> {
        // A file that is still there holds the real settings: ours must not replace them.
        if !fs::exists(SAVED).unwrap_or(false) {
            let mut before = BTreeMap::new();
            for service in services()? {
                let list = networksetup(&["-getdnsservers", &service])?;
                // Without servers it answers with a sentence.
                let list: Vec<String> = list
                    .lines()
                    .map(str::trim)
                    .filter(|line| line.parse::<std::net::IpAddr>().is_ok())
                    .map(String::from)
                    .collect();
                before.insert(service, list);
            }
            let text = serde_json::to_vec(&before).map_err(|e| e.to_string())?;
            fs::create_dir_all(FOLDER)
                .and_then(|()| fs::write(SAVED, text))
                .map_err(|e| e.to_string())?;
        }
        let mut set = 0;
        for service in services()? {
            let mut arguments = vec!["-setdnsservers", service.as_str()];
            arguments.extend(servers.iter().map(String::as_str));
            set += usize::from(networksetup(&arguments).is_ok());
        }
        flush();
        if set == 0 {
            Err("ни одна сетевая служба macOS не приняла DNS".into())
        } else {
            Ok(())
        }
    }

    pub async fn revert() {
        restore_after_crash();
    }

    pub fn restore_after_crash() {
        forget_service();
        let Ok(text) = fs::read(SAVED) else { return };
        let before: BTreeMap<String, Vec<String>> =
            serde_json::from_slice(&text).unwrap_or_default();
        for (service, servers) in &before {
            let mut arguments = vec!["-setdnsservers", service.as_str()];
            if servers.is_empty() {
                arguments.push("Empty");
            }
            arguments.extend(servers.iter().map(String::as_str));
            let _ = networksetup(&arguments);
        }
        let _ = fs::remove_file(SAVED);
        flush();
    }

    /// A core takes back itself what it has told the system about IPv6, unless it was killed. See
    /// android/backend/kit/announce_darwin.go.
    fn forget_service() {
        const LINES: &[u8] = b"remove State:/Network/Service/waevue/IPv6\n\
            remove State:/Network/Service/waevue/IPv4\nquit\n";
        let scutil = Command::new("/usr/sbin/scutil")
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn();
        if let Ok(mut scutil) = scutil {
            if let Some(mut input) = scutil.stdin.take() {
                let _ = input.write_all(LINES);
            }
            let _ = scutil.wait();
        }
    }

    /// The first line explains the asterisk of services that are turned off.
    fn services() -> Result<Vec<String>, String> {
        let list = networksetup(&["-listallnetworkservices"])?;
        Ok(list
            .lines()
            .skip(1)
            .filter(|name| !name.starts_with('*') && !name.is_empty())
            .map(String::from)
            .collect())
    }

    fn networksetup(arguments: &[&str]) -> Result<String, String> {
        let output = Command::new(NETWORKSETUP)
            .args(arguments)
            .output()
            .map_err(|e| format!("networksetup: {e}"))?;
        let text = String::from_utf8_lossy(&output.stdout).into_owned();
        if output.status.success() {
            Ok(text)
        } else {
            Err(format!("networksetup: {}", text.trim()))
        }
    }

    fn flush() {
        let _ = Command::new("/usr/bin/dscacheutil")
            .arg("-flushcache")
            .output();
        let _ = Command::new("/usr/bin/killall")
            .args(["-HUP", "mDNSResponder"])
            .output();
    }
}
