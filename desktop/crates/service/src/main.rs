//! The privileged part of Waevue. It owns the tunnel: starts the core, which makes the interface, the routes
//! and the filters, and answers the app over a local channel (crate `waevue-ipc`). It has no network code,
//! opens no port and takes no paths or commands from the app.

mod dns;
mod engine;
mod install;
mod server;
#[cfg(windows)]
mod windows;

const USAGE: &str = "waevue-service install | uninstall | session | run";

fn main() {
    let result = match std::env::args().nth(1).as_deref() {
        Some("run") => run(),
        Some("install") => install::install(),
        Some("uninstall") => install::uninstall(install::Kind::Installed),
        // macOS runs a downloaded app from a random read-only folder, so there is no portable one.
        #[cfg(not(target_os = "macos"))]
        Some("session") => install::session(),
        #[cfg(windows)]
        Some("service") => windows::dispatch(),
        _ => Err(USAGE.into()),
    };
    if let Err(e) = result {
        eprintln!("{e}");
        // On Windows the app sees only the code, see crates/app/src/elevate.rs.
        #[cfg(windows)]
        std::process::exit(windows::code(&*e));
        #[cfg(not(windows))]
        std::process::exit(1);
    }
}

type Outcome<T = ()> = Result<T, Box<dyn std::error::Error>>;

fn run() -> Outcome {
    runtime()?.block_on(server::serve(stop_signal()))
}

/// One thread: the service only passes messages between the app and the core.
fn runtime() -> std::io::Result<tokio::runtime::Runtime> {
    tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
}

#[cfg(unix)]
async fn stop_signal() {
    use tokio::signal::unix::{SignalKind, signal};
    match (
        signal(SignalKind::terminate()),
        signal(SignalKind::hangup()),
    ) {
        (Ok(mut terminate), Ok(mut hangup)) => {
            tokio::select! {
                _ = terminate.recv() => {}
                _ = hangup.recv() => {}
                _ = tokio::signal::ctrl_c() => {}
            }
        }
        _ => {
            let _ = tokio::signal::ctrl_c().await;
        }
    }
}

#[cfg(windows)]
async fn stop_signal() {
    let _ = tokio::signal::ctrl_c().await;
}
