use crate::CallError;
use std::{fs, io, os::unix::fs::PermissionsExt, path::Path};
use tokio::net::{UnixListener, UnixStream};

/// The folder belongs to root, so nobody else can put a socket there.
const FOLDER: &str = "/var/run/waevue";
const SOCKET: &str = "/var/run/waevue/service.sock";

/// People start with this id; below it are the accounts of system services.
const FIRST_USER: u32 = if cfg!(target_os = "macos") { 501 } else { 1000 };
const NOBODY: u32 = 65534;

pub type Connection = UnixStream;

pub struct Listener(UnixListener);

impl Listener {
    pub fn new() -> io::Result<Self> {
        fs::create_dir_all(FOLDER)?;
        fs::set_permissions(FOLDER, fs::Permissions::from_mode(0o755))?;
        if Path::new(SOCKET).exists() {
            fs::remove_file(SOCKET)?;
        }
        let listener = UnixListener::bind(SOCKET)?;
        // Any user of this computer may ask; accept() tells who it is.
        fs::set_permissions(SOCKET, fs::Permissions::from_mode(0o666))?;
        Ok(Self(listener))
    }

    pub async fn accept(&mut self) -> io::Result<Connection> {
        Ok(self.0.accept().await?.0)
    }
}

impl Drop for Listener {
    fn drop(&mut self) {
        let _ = fs::remove_file(SOCKET);
    }
}

/// The user at the other end, as the system knows it. None for system accounts, which have no business here.
pub fn peer(stream: &Connection) -> Option<String> {
    let id = stream.peer_cred().ok()?.uid();
    (id == 0 || id >= FIRST_USER && id != NOBODY).then(|| id.to_string())
}

/// Whether this user may act for everyone.
pub fn is_admin(user: &str) -> bool {
    user == "0"
}

pub async fn connect() -> Result<Connection, CallError> {
    let stream = UnixStream::connect(SOCKET)
        .await
        .map_err(|_| CallError::Absent)?;
    match stream.peer_cred() {
        Ok(owner) if owner.uid() == 0 => Ok(stream),
        _ => Err(CallError::Untrusted),
    }
}
