//! The window of Waevue. It runs without special rights; the tunnel belongs to the service.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod commands;
mod elevate;
mod model;
mod programs;
mod system;
mod tray;
mod words;

use model::{App, Place};
use std::{path::PathBuf, sync::Arc, time::Duration};
use tauri::{AppHandle, Manager, WebviewWindowBuilder, WindowEvent};
use tray::Tray;
use waevue_core::settings::Close;
use waevue_ipc::Phase;

fn main() {
    tauri::Builder::default()
        // A second start shows the window of the first one.
        .plugin(tauri_plugin_single_instance::init(|handle, _, _| {
            show(handle)
        }))
        .invoke_handler(commands::handler())
        .setup(|app| {
            let place = place(app.handle())?;
            let browser = place.portable.then(|| place.data.join("webview"));
            let state = Arc::new(App::open(place));
            app.manage(state.clone());
            // Started by the system, not by the user, and told to stay in the tray.
            let hidden = std::env::args().any(|argument| argument == system::AUTOSTART)
                && state.settings().hidden;
            // Here and not by the configuration: the page needs the state from its first moment.
            let window = &app.config().app.windows[0];
            let mut window =
                WebviewWindowBuilder::from_config(app.handle(), window)?.visible(!hidden);
            if let Some(folder) = browser {
                window = window.data_directory(folder);
            }
            if let Err(error) = window.build() {
                let advice = if cfg!(windows) {
                    "Установите Microsoft Edge WebView2 Runtime или перезагрузите компьютер."
                } else {
                    "Перезагрузите компьютер и попробуйте снова."
                };
                system::fail(&format!(
                    "Не удалось открыть окно Waevue. {advice}\n\n{error}"
                ));
            }
            let tray = Tray::new(app.handle())?;
            tauri::async_runtime::spawn(watch(app.handle().clone(), state.clone(), tray));
            if state.settings().connect {
                tauri::async_runtime::spawn(state.connect_at_start());
            }
            Ok(())
        })
        .on_window_event(|window, event| {
            let WindowEvent::CloseRequested { api, .. } = event else {
                return;
            };
            api.prevent_close();
            let _ = window.hide();
            if window.state::<Arc<App>>().settings().close == Close::Quit {
                quit(window.app_handle());
            }
        })
        .build(tauri::generate_context!())
        .expect("the window system")
        .run(|handle, event| match event {
            tauri::RunEvent::Exit => handle.state::<Arc<App>>().save_history(),
            #[cfg(target_os = "macos")]
            tauri::RunEvent::Reopen { .. } => show(handle),
            _ => {}
        });
}

/// Ends the app. Without it nobody would see that the VPN is on, so the VPN goes first.
fn quit(handle: &AppHandle) {
    let handle = handle.clone();
    let app = handle.state::<Arc<App>>().inner().clone();
    tauri::async_runtime::spawn(async move {
        if app.is_connected() {
            let _ = app.disconnect().await;
        }
        handle.exit(0);
    });
}

/// The service and the core come with the app. In a build folder and in a portable one they lie next to it.
fn place(handle: &AppHandle) -> tauri::Result<Place> {
    let program = std::env::current_exe()?;
    let folder = program.parent().map(PathBuf::from).unwrap_or_default();
    // The archive has this file, see bundle/portable.txt.
    if !cfg!(target_os = "macos") && folder.join("portable.txt").is_file() {
        let data = folder.join("data");
        let probe = data.join("check");
        let written = std::fs::create_dir_all(&data).and_then(|()| std::fs::write(&probe, ""));
        if let Err(error) = written.and_then(|()| std::fs::remove_file(&probe)) {
            system::fail(&format!(
                "Портативный Waevue хранит данные рядом с собой, но не может писать в папку {}. Распакуйте архив в другое место.\n\n{error}",
                data.display()
            ));
        }
        return Ok(Place {
            data,
            service: folder,
            portable: true,
        });
    }
    Ok(Place {
        data: handle.path().app_local_data_dir()?,
        service: if cfg!(debug_assertions) {
            folder
        } else {
            handle.path().resource_dir()?
        },
        portable: false,
    })
}

fn show(handle: &AppHandle) {
    if let Some(window) = handle.get_webview_window("main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

/// Keeps the tray right while the window is hidden, and the servers fresh.
async fn watch(handle: AppHandle, app: Arc<App>, mut tray: Tray) {
    loop {
        let phase = app.poll().await;
        // The user must learn that the traffic is not protected any more.
        if tray.update(phase) && phase == Phase::Failed {
            show(&handle);
        }
        app.refresh_if_due();
        app.check_updates_if_due();
        tokio::time::sleep(Duration::from_secs(3)).await;
    }
}
