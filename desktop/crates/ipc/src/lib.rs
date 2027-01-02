//! The channel between the Waevue app and its privileged service: a named pipe on Windows, a Unix socket
//! elsewhere. Each request has a connection of its own. Both sides check who is at the other end: the
//! service learns the user from the system, the app makes sure that it talks to a program of the system
//! and not to one that only took the name of the channel.

use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{io, time::Duration};
use tokio::{
    io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt},
    time::timeout,
};

#[cfg(unix)]
mod unix;
#[cfg(unix)]
use unix as system;
#[cfg(windows)]
mod windows;
#[cfg(windows)]
use windows as system;

pub use system::{Connection, Listener, is_admin, peer};

/// The app and the service are built together. Another version on the other side asks for an update.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");

/// Subscriptions are up to 4 MiB.
const LIMIT: usize = 5 << 20;

#[derive(Debug, Serialize, Deserialize)]
#[serde(tag = "cmd", rename_all = "snake_case")]
pub enum Request {
    Status,
    Connect(Box<Tunnel>),
    /// Another server for the running tunnel. Nothing leaves outside the tunnel meanwhile.
    Switch {
        server: Server,
        profile: Value,
    },
    Disconnect,
    /// Which of the profiles the core accepts.
    Check {
        core: Core,
        profiles: Vec<Value>,
    },
    /// Time of a TLS handshake through the server, or of a connection to the server itself, ms, or -1.
    Probe {
        core: Core,
        profile: Value,
        direct: bool,
    },
    /// Exit address, its country, the ping and whether there is IPv6, of a server without a tunnel.
    Inspect {
        core: Core,
        profile: Value,
    },
    /// Exit address, its country and the ping of the running tunnel.
    Info,
    /// 1 a domain, 2 an address, 0 not a rule, -1 a list that does not exist.
    Rules {
        rules: Vec<String>,
    },
    /// The categories of the geo files, see android/backend/geoindex.go.
    Geo,
    /// The traffic of the running tunnel, second by second, after a number that an earlier answer gave.
    Traffic {
        after: i64,
    },
    /// The programs whose connections go through the tunnel.
    Apps,
    /// The connections of one of them.
    Connections {
        app: String,
    },
    /// What the user has decided for the programs. The running tunnel follows at once.
    AppRules {
        rules: Vec<AppRule>,
    },
    /// Ends a connection of a program, or with 0 all of them.
    Close {
        app: String,
        connection: i64,
    },
    Logs {
        after: i64,
    },
    LogLevel {
        level: u8,
        access: bool,
    },
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Tunnel {
    pub core: Core,
    pub server: Server,
    pub profile: Value,
    /// The routing document, see android/backend/routes.go.
    pub routes: Value,
    pub dns: Vec<String>,
    pub ads: bool,
    pub strict: bool,
    pub mtu: u16,
    pub apps: Vec<AppRule>,
    /// Whether addresses of IPv6 wait until the server has shown that it reaches them.
    #[serde(default)]
    pub auto_ipv6: bool,
}

/// The programs that can carry the tunnel. The service knows where they are; the app only names one.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Core {
    #[default]
    Xray,
    Mihomo,
}

/// What the user has decided for a program, see android/backend/kit/tracker.go.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct AppRule {
    /// Its path.
    pub app: String,
    pub route: AppRoute,
    /// Bytes a second, 0 is no limit.
    pub down: u64,
    pub up: u64,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AppRoute {
    /// As the rules say.
    #[default]
    #[serde(rename = "")]
    Rules,
    Vpn,
    Direct,
    Block,
}

/// What the app shows for a server. The service only gives it back.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Server {
    pub name: String,
    pub code: String,
    /// Which one it is of the servers that have this name.
    #[serde(default)]
    pub node: String,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Phase {
    #[default]
    Off,
    Starting,
    On,
    Stopping,
    /// The core stopped and could not be started again: the traffic goes outside the VPN.
    Failed,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct Status {
    pub version: String,
    pub phase: Phase,
    /// None when another user of this computer runs the tunnel.
    pub server: Option<Server>,
    /// The core that carries the tunnel.
    pub core: Core,
    /// Seconds since the tunnel started.
    pub uptime: u64,
    pub down: u64,
    pub up: u64,
    pub error: Option<String>,
    /// Another user of this computer runs the tunnel.
    pub foreign: bool,
}

#[derive(Debug)]
pub enum CallError {
    /// There is no service to talk to.
    Absent,
    /// The program at the other end does not belong to the system.
    Untrusted,
    /// The answer did not come in time or could not be read.
    Broken(io::Error),
    /// The service refused, with a text for the user.
    Refused(String),
}

impl std::fmt::Display for CallError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            CallError::Absent => f.write_str("Служба Waevue не запущена"),
            CallError::Untrusted => f.write_str("Канал службы занят посторонней программой"),
            CallError::Broken(e) => write!(f, "Служба Waevue не ответила ({e})"),
            CallError::Refused(text) => f.write_str(text),
        }
    }
}

impl std::error::Error for CallError {}

/// Sends a request to the service and waits for the answer.
pub async fn call(request: &Request, limit: Duration) -> Result<Value, CallError> {
    let exchange = async {
        let mut stream = system::connect().await?;
        write_frame(&mut stream, request)
            .await
            .map_err(CallError::Broken)?;
        let answer: Result<Value, String> =
            read_frame(&mut stream).await.map_err(CallError::Broken)?;
        answer.map_err(CallError::Refused)
    };
    timeout(limit, exchange)
        .await
        .unwrap_or_else(|_| Err(CallError::Broken(io::ErrorKind::TimedOut.into())))
}

pub async fn read_frame<T: serde::de::DeserializeOwned>(
    stream: &mut (impl AsyncRead + Unpin),
) -> io::Result<T> {
    let size = stream.read_u32_le().await? as usize;
    if size > LIMIT {
        return Err(io::ErrorKind::InvalidData.into());
    }
    // Grows with what really arrives: the size alone does not take memory.
    let mut body = Vec::new();
    if stream.take(size as u64).read_to_end(&mut body).await? != size {
        return Err(io::ErrorKind::UnexpectedEof.into());
    }
    Ok(serde_json::from_slice(&body)?)
}

pub async fn write_frame(
    stream: &mut (impl AsyncWrite + Unpin),
    value: &impl Serialize,
) -> io::Result<()> {
    let body = serde_json::to_vec(value)?;
    if body.len() > LIMIT {
        return Err(io::ErrorKind::InvalidData.into());
    }
    stream.write_u32_le(body.len() as u32).await?;
    stream.write_all(&body).await?;
    stream.flush().await
}

#[cfg(test)]
mod tests {
    use super::*;

    fn run<T>(future: impl Future<Output = T>) -> T {
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
            .block_on(future)
    }

    #[test]
    fn frames_round_trip() {
        run(async {
            let (mut a, mut b) = tokio::io::duplex(64);
            let sent = Request::Rules {
                rules: vec!["geosite:google".into(), "пример.рф".into()],
            };
            let (wrote, read) =
                tokio::join!(write_frame(&mut a, &sent), read_frame::<Request>(&mut b));
            wrote.unwrap();
            assert!(matches!(read.unwrap(), Request::Rules { rules } if rules.len() == 2));
        });
    }

    #[test]
    fn bad_frames_are_refused() {
        run(async {
            // A size that nothing backs, a short body, and JSON that is not a request.
            for raw in [
                &[255u8, 255, 255, 255][..],
                &[9, 0, 0, 0, b'{'],
                b"\x0e\0\0\0{\"cmd\":\"boot\"}",
            ] {
                assert!(read_frame::<Request>(&mut &raw[..]).await.is_err());
            }
        });
    }
}
