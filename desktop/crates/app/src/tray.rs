//! The icon near the clock: the mark alone, without a background, drawn for the size and the colour of the
//! taskbar.

use crate::{model::App, quit, show};
use std::sync::Arc;
use tauri::{
    AppHandle, Manager, Wry,
    image::Image,
    menu::{MenuBuilder, MenuItem, MenuItemBuilder},
    tray::{MouseButton, MouseButtonState, TrayIcon, TrayIconBuilder, TrayIconEvent},
};
use waevue_ipc::Phase;

/// The strokes of the mark on a field of 52 by 52, the ones of `i-mark` in ui/index.html less its corner.
const FIELD: f32 = 52.0;
const STROKES: [[f32; 4]; 4] = [
    [6.0, 33.0, 22.0, 5.0],
    [7.0, 50.0, 23.0, 22.0],
    [28.0, 30.0, 44.0, 2.0],
    [29.0, 47.0, 45.0, 19.0],
];
const WIDTH: f32 = 5.5;
/// Nobody tells the colour of a Linux panel: a thin dark edge keeps the white mark visible on a light one.
const EDGE: f32 = if cfg!(target_os = "linux") { 3.0 } else { 0.0 };

pub struct Tray {
    icon: TrayIcon,
    toggle: MenuItem<Wry>,
    phase: Option<Phase>,
    light: bool,
}

impl Tray {
    pub fn new(handle: &AppHandle) -> tauri::Result<Self> {
        let toggle = MenuItemBuilder::with_id("toggle", "Подключиться").build(handle)?;
        let menu = MenuBuilder::new(handle)
            .text("open", "Открыть Waevue")
            .item(&toggle)
            .separator()
            .text("quit", "Выйти")
            .build()?;
        let light = is_light();
        let icon = TrayIconBuilder::with_id("main")
            // macOS colours the mark for its menu bar.
            .icon_templated(mark(light))
            .tooltip("Waevue")
            .menu(&menu)
            .show_menu_on_left_click(cfg!(target_os = "macos"))
            .on_menu_event(|handle, event| {
                let app = handle.state::<Arc<App>>().inner().clone();
                let handle = handle.clone();
                match event.id().as_ref() {
                    "open" => show(&handle),
                    "toggle" => {
                        tauri::async_runtime::spawn(async move {
                            // An error is shown in the window.
                            if app.toggle().await.is_err() {
                                show(&handle);
                            }
                        });
                    }
                    "quit" => quit(&handle),
                    _ => {}
                }
            })
            .on_tray_icon_event(|tray, event| {
                if let TrayIconEvent::Click {
                    button: MouseButton::Left,
                    button_state: MouseButtonState::Up,
                    ..
                } = event
                    && !cfg!(target_os = "macos")
                {
                    show(tray.app_handle());
                }
            })
            .build(handle)?;
        Ok(Self {
            icon,
            toggle,
            phase: None,
            light,
        })
    }

    /// Follows the tunnel and the colour of the taskbar. Returns whether the tunnel has another phase now.
    pub fn update(&mut self, phase: Phase) -> bool {
        let light = is_light();
        if light != self.light {
            self.light = light;
            let _ = self.icon.set_icon_templated(Some(mark(light)));
        }
        if self.phase.replace(phase) == Some(phase) {
            return false;
        }
        let _ = self.toggle.set_text(if phase == Phase::Off {
            "Подключиться"
        } else {
            "Отключиться"
        });
        let _ = self.icon.set_tooltip(Some(if phase == Phase::On {
            "Waevue: VPN включён"
        } else {
            "Waevue: VPN выключен"
        }));
        true
    }
}

/// The mark in the colour that a light or a dark taskbar needs.
fn mark(light: bool) -> Image<'static> {
    let size = size();
    let shade = if light { 0x17 } else { 0xff };
    let pixels = (0..size * size).flat_map(|i| {
        let (x, y) = ((i % size) as f32, (i / size) as f32);
        let scale = FIELD / size as f32;
        let ink = coverage(x, y, scale, WIDTH);
        let edge = if EDGE > 0.0 {
            coverage(x, y, scale, WIDTH + EDGE) * 0.6
        } else {
            0.0
        };
        let alpha = ink + edge * (1.0 - ink);
        let colour = if alpha > 0.0 {
            (f32::from(shade as u8) * ink / alpha) as u8
        } else {
            0
        };
        [colour, colour, colour, (alpha * 255.0) as u8]
    });
    Image::new_owned(pixels.collect(), size, size)
}

/// How much of a pixel the strokes take, from 8 by 8 points in it.
fn coverage(x: f32, y: f32, scale: f32, width: f32) -> f32 {
    let inside = (0..64)
        .filter(|i| {
            let point = |start: f32, n: i32| (start + (n as f32 + 0.5) / 8.0) * scale;
            let (px, py) = (point(x, i % 8), point(y, i / 8));
            STROKES.iter().any(|[x1, y1, x2, y2]| {
                let (dx, dy) = (x2 - x1, y2 - y1);
                let length = dx.hypot(dy);
                let along = ((px - x1) * dx + (py - y1) * dy) / length;
                let across = ((px - x1) * dy - (py - y1) * dx) / length;
                let end = (width - WIDTH) / 2.0;
                (-end..=length + end).contains(&along) && across.abs() <= width / 2.0
            })
        })
        .count();
    inside as f32 / 64.0
}

/// Windows shows the icon as it is only in this size. Elsewhere the system makes it smaller.
fn size() -> u32 {
    #[cfg(windows)]
    {
        use windows_sys::Win32::UI::WindowsAndMessaging::{GetSystemMetrics, SM_CXSMICON};
        // SAFETY: no arguments but a constant.
        unsafe { GetSystemMetrics(SM_CXSMICON) }.clamp(16, 64) as u32
    }
    #[cfg(not(windows))]
    44
}

/// Whether the taskbar of Windows is a light one.
fn is_light() -> bool {
    #[cfg(windows)]
    {
        use windows_sys::{
            Win32::System::Registry::{HKEY_CURRENT_USER, RRF_RT_REG_DWORD, RegGetValueW},
            w,
        };
        let (mut light, mut size) = (0u32, 4);
        // SAFETY: the names end with a zero, the size is the one of the number.
        let result = unsafe {
            RegGetValueW(
                HKEY_CURRENT_USER,
                w!("Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize"),
                w!("SystemUsesLightTheme"),
                RRF_RT_REG_DWORD,
                std::ptr::null_mut(),
                (&raw mut light).cast(),
                &mut size,
            )
        };
        result == 0 && light == 1
    }
    #[cfg(not(windows))]
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_mark_has_no_background() {
        for light in [false, true] {
            let image = mark(light);
            let size = image.width();
            let at = |x: f32, y: f32| {
                let place = |n: f32| (n / FIELD * size as f32) as u32;
                let i = (place(y) * size + place(x)) as usize * 4;
                <[u8; 4]>::try_from(&image.rgba()[i..i + 4]).unwrap()
            };
            for (x, y) in [(0.0, 0.0), (51.9, 51.9), (0.0, 51.9), (28.0, 1.0)] {
                assert_eq!(at(x, y)[3], 0);
            }
            let shade = if light { 0x17 } else { 0xff };
            // The middle of two strokes. A small icon has no pixel that they fill completely.
            for (x, y) in [(14.0, 19.0), (37.0, 33.0)] {
                let [red, green, blue, alpha] = at(x, y);
                assert!([red, green, blue] == [shade; 3] && alpha > 200, "{alpha}");
            }
        }
    }
}
