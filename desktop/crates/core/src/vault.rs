//! Encrypted files of the account: the session and the servers. The key is in the keychain of the system
//! (Credential Manager, Keychain, Secret Service), the files are sealed with AES-256-GCM. Without a keychain
//! nothing is written: the account then lasts until the app is closed.

use crate::sha256;
use aws_lc_rs::{
    aead::{AES_256_GCM, Aad, LessSafeKey, NONCE_LEN, Nonce, UnboundKey},
    rand::{SecureRandom, SystemRandom},
};
use base64::{Engine, prelude::BASE64_STANDARD};
use std::{fs, io, path::PathBuf};
use zeroize::Zeroizing;

const SERVICE: &str = "app.waevue.desktop";

pub struct Vault {
    folder: PathBuf,
    key: Option<LessSafeKey>,
    device: Option<String>,
}

impl Vault {
    pub fn open(folder: PathBuf) -> Self {
        // On Linux the keychain is reached through a runtime of its own, which cannot start inside another.
        let (key, device) = std::thread::spawn(Self::secrets).join().unwrap_or_default();
        Self {
            folder,
            key,
            device,
        }
    }

    /// The key of the files and the device id.
    fn secrets() -> (Option<LessSafeKey>, Option<String>) {
        let key = keychain("vault", || Some(BASE64_STANDARD.encode(random::<32>()?)))
            .and_then(|text| {
                BASE64_STANDARD
                    .decode(text.as_bytes())
                    .ok()
                    .map(Zeroizing::new)
            })
            .and_then(|bytes| UnboundKey::new(&AES_256_GCM, &bytes).ok())
            .map(LessSafeKey::new);
        // One random id of this computer, the subscription counts devices by it. Only a keychain that says
        // that there is none gets a new one: another id would take another place in the subscription.
        let device = keychain("device", || {
            Some(random::<16>()?.iter().map(|b| format!("{b:02x}")).collect())
        })
        .map(|id| id.to_string())
        .or_else(machine_id);
        (key, device)
    }

    /// Whether the account outlives the app.
    pub fn is_persistent(&self) -> bool {
        self.key.is_some()
    }

    /// The device id for one account and one subscription server: two of them cannot be told to be the same
    /// computer.
    pub fn hwid(&self, api: &str, account: &str, host: &str) -> Option<String> {
        let scope = sha256(&format!("{api}\n{account}\n{host}"));
        Some(sha256(&format!(
            "waevue-v1\n{scope}\n{}",
            self.device.as_ref()?
        )))
    }

    pub fn read(&self, name: &str) -> Option<Zeroizing<Vec<u8>>> {
        let mut data = fs::read(self.path(name)).ok()?;
        let key = self.key.as_ref()?;
        let nonce = Nonce::try_assume_unique_for_key(data.get(..NONCE_LEN)?).ok()?;
        // The name is a part of the seal: a file cannot be passed off as another one.
        let length = key
            .open_in_place(
                nonce,
                Aad::from(name.as_bytes()),
                data.get_mut(NONCE_LEN..)?,
            )
            .ok()?
            .len();
        let mut data = Zeroizing::new(data);
        data.copy_within(NONCE_LEN..NONCE_LEN + length, 0);
        data.truncate(length);
        Some(data)
    }

    pub fn write(&self, name: &str, content: &[u8]) -> io::Result<()> {
        let Some(key) = &self.key else { return Ok(()) };
        let nonce = random::<NONCE_LEN>().ok_or(io::ErrorKind::Other)?;
        let mut sealed = content.to_vec();
        key.seal_in_place_append_tag(
            Nonce::assume_unique_for_key(nonce),
            Aad::from(name.as_bytes()),
            &mut sealed,
        )
        .map_err(|_| io::ErrorKind::Other)?;
        sealed.splice(..0, nonce);
        write_private(&self.path(name), &sealed)
    }

    pub fn remove(&self, name: &str) {
        let _ = fs::remove_file(self.path(name));
    }

    fn path(&self, name: &str) -> PathBuf {
        self.folder.join(name).with_extension("bin")
    }
}

/// Writes a file for the user alone. A crash leaves the previous content, not half of the new one.
pub fn write_private(path: &std::path::Path, content: &[u8]) -> io::Result<()> {
    if let Some(folder) = path.parent() {
        fs::create_dir_all(folder)?;
    }
    let temporary = path.with_extension("new");
    let mut options = fs::OpenOptions::new();
    options.write(true).create(true).truncate(true);
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600);
    let mut file = options.open(&temporary)?;
    io::Write::write_all(&mut file, content)?;
    file.sync_all()?;
    drop(file);
    fs::rename(temporary, path)
}

fn random<const N: usize>() -> Option<[u8; N]> {
    let mut bytes = [0; N];
    SystemRandom::new().fill(&mut bytes).ok()?;
    Some(bytes)
}

fn keychain(name: &str, make: impl FnOnce() -> Option<String>) -> Option<Zeroizing<String>> {
    let entry = keyring::Entry::new(SERVICE, name).ok()?;
    match entry.get_password() {
        Ok(text) => Some(Zeroizing::new(text)),
        Err(keyring::Error::NoEntry) => {
            let text = Zeroizing::new(make()?);
            entry.set_password(&text).ok()?;
            Some(text)
        }
        Err(_) => None,
    }
}

/// Linux without a keychain still has an id of the installation. It is hashed before it is sent.
fn machine_id() -> Option<String> {
    let id = fs::read_to_string("/etc/machine-id").ok()?;
    Some(id.trim().to_owned()).filter(|id| !id.is_empty())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn vault(name: &str, key: u8) -> Vault {
        let folder =
            std::env::temp_dir().join(format!("waevue-test-{}-{name}", std::process::id()));
        let key = LessSafeKey::new(UnboundKey::new(&AES_256_GCM, &[key; 32]).unwrap());
        Vault {
            folder,
            key: Some(key),
            device: Some("id".into()),
        }
    }

    #[test]
    fn sealed_files() {
        let vault = vault("seal", 1);
        vault.write("session", b"token").unwrap();
        assert_eq!(vault.read("session").unwrap().as_slice(), b"token");
        let raw = fs::read(vault.path("session")).unwrap();
        assert!(!raw.windows(5).any(|part| part == b"token"));

        // Under another name, with another key, or changed, the file does not open.
        fs::copy(vault.path("session"), vault.path("servers")).unwrap();
        assert!(vault.read("servers").is_none());
        let key = LessSafeKey::new(UnboundKey::new(&AES_256_GCM, &[2; 32]).unwrap());
        assert!(
            Vault {
                folder: vault.folder.clone(),
                key: Some(key),
                device: None
            }
            .read("session")
            .is_none()
        );
        let mut changed = raw.clone();
        *changed.last_mut().unwrap() ^= 1;
        fs::write(vault.path("session"), changed).unwrap();
        assert!(vault.read("session").is_none());
        fs::write(vault.path("session"), b"short").unwrap();
        assert!(vault.read("session").is_none());

        vault.remove("session");
        assert!(vault.read("session").is_none());
        fs::remove_dir_all(&vault.folder).unwrap();
    }

    #[test]
    fn nothing_is_written_without_a_key() {
        let vault = Vault {
            key: None,
            ..vault("nokey", 1)
        };
        vault.write("session", b"token").unwrap();
        assert!(!vault.path("session").exists());
    }

    #[test]
    fn device_id_differs_by_account_and_host() {
        let vault = vault("hwid", 1);
        let ids = [("a", "x"), ("b", "x"), ("a", "y")]
            .map(|(account, host)| vault.hwid("api", account, host).unwrap());
        assert!(ids[0] != ids[1] && ids[0] != ids[2] && ids[0].len() == 64);
    }
}
