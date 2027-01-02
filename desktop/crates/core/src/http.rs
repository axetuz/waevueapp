//! HTTPS requests: no redirects, no cookies, short timeouts, limited answers. Certificates are checked
//! against the Mozilla list built into the program, so a root certificate that some other program has added
//! to the system cannot read the traffic of the account.

use std::{io::Read, sync::LazyLock, time::Duration};
use ureq::{Agent, http};

pub struct Response {
    pub status: u16,
    pub headers: http::HeaderMap,
    pub body: Vec<u8>,
}

#[derive(Debug)]
pub enum Failure {
    Offline,
    NoHost,
    Timeout,
    Refused,
    Tls,
    /// The answer is not what it should be.
    Invalid,
    Other(String),
}

static AGENT: LazyLock<Agent> = LazyLock::new(|| {
    Agent::config_builder()
        .https_only(true)
        .max_redirects(0)
        .http_status_as_error(false)
        .timeout_connect(Some(Duration::from_secs(12)))
        .timeout_recv_response(Some(Duration::from_secs(15)))
        .timeout_global(Some(Duration::from_secs(30)))
        // A pooled connection would not survive the tunnel going up or down.
        .max_idle_connections(0)
        .user_agent(user_agent())
        .accept("application/json")
        .build()
        .into()
});

pub fn send(request: http::Request<Vec<u8>>, limit: u64) -> Result<Response, Failure> {
    let (parts, body) = request.into_parts();
    let result = if body.is_empty() && parts.method != http::Method::POST {
        AGENT.run(http::Request::from_parts(parts, ()))
    } else {
        AGENT.run(http::Request::from_parts(parts, body))
    };
    let response = result.map_err(Failure::from)?;
    let (parts, body) = response.into_parts();
    let mut content = Vec::new();
    body.into_reader()
        .take(limit + 1)
        .read_to_end(&mut content)
        .map_err(|_| Failure::Offline)?;
    if content.len() as u64 > limit {
        return Err(Failure::Invalid);
    }
    Ok(Response {
        status: parts.status.as_u16(),
        headers: parts.headers,
        body: content,
    })
}

impl From<ureq::Error> for Failure {
    fn from(error: ureq::Error) -> Self {
        use std::io::ErrorKind;
        match error {
            ureq::Error::Timeout(_) => Failure::Timeout,
            ureq::Error::HostNotFound => Failure::NoHost,
            ureq::Error::Rustls(_) | ureq::Error::Tls(_) => Failure::Tls,
            ureq::Error::ConnectionFailed => Failure::Refused,
            ureq::Error::BadUri(_) | ureq::Error::RequireHttpsOnly(_) => Failure::Invalid,
            ureq::Error::Io(e) => match e.kind() {
                ErrorKind::TimedOut | ErrorKind::WouldBlock => Failure::Timeout,
                ErrorKind::ConnectionRefused => Failure::Refused,
                ErrorKind::InvalidData => Failure::Tls,
                _ => Failure::Offline,
            },
            other => Failure::Other(other.to_string()),
        }
    }
}

/// The app under its own name, with the system: "Waevue/1.0.0 (Windows; x86_64)".
fn user_agent() -> String {
    format!(
        "Waevue/{} ({}; {})",
        crate::VERSION,
        system(),
        std::env::consts::ARCH
    )
}

pub fn system() -> &'static str {
    match std::env::consts::OS {
        "windows" => "Windows",
        "macos" => "macOS",
        _ => "Linux",
    }
}
