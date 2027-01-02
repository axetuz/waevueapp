//! The names and the pictures of the programs whose connections go through the tunnel. They are read with the
//! rights of the user and only for programs that the core has named.

use std::{
    collections::HashMap,
    path::Path,
    sync::{Arc, Mutex, PoisonError},
};

/// A picture larger than this is no icon.
const PICTURE: u64 = 512 * 1024;
const KEPT: usize = 2000;

/// The names that were looked up, by the path of the program.
#[derive(Clone, Default)]
pub struct Programs(Arc<Mutex<HashMap<String, String>>>);

impl Programs {
    pub fn name(&self, id: &str) -> String {
        let key = key(id);
        let names = || self.0.lock().unwrap_or_else(PoisonError::into_inner);
        if let Some(name) = names().get(&key) {
            return name.clone();
        }
        let name = name(id);
        let mut names = names();
        if names.len() >= KEPT {
            names.clear();
        }
        names.insert(key, name.clone());
        name
    }

    pub fn knows(&self, id: &str) -> bool {
        let names = self.0.lock().unwrap_or_else(PoisonError::into_inner);
        !id.is_empty() && names.contains_key(&key(id))
    }
}

/// What tells programs apart: Windows does not mind the case of a path.
pub fn key(id: &str) -> String {
    if cfg!(windows) {
        id.to_lowercase()
    } else {
        id.into()
    }
}

fn name(id: &str) -> String {
    if id.is_empty() {
        return "Без программы".into();
    }
    let path = Path::new(id);
    system::name(path)
        .map(|name| name.trim().chars().take(80).collect::<String>())
        .filter(|name| !name.is_empty())
        .or_else(|| {
            let bare = if cfg!(target_os = "linux") {
                path.file_name()
            } else {
                path.file_stem()
            };
            bare.map(|name| name.to_string_lossy().into_owned())
        })
        .unwrap_or_else(|| id.into())
}

/// The media type and the content.
pub fn icon(id: &str) -> Option<(&'static str, Vec<u8>)> {
    system::icon(Path::new(id))
}

#[cfg(unix)]
fn read(path: &Path) -> Option<Vec<u8>> {
    let size = std::fs::metadata(path).ok()?;
    (size.is_file() && size.len() <= PICTURE * 8)
        .then(|| std::fs::read(path).ok())
        .flatten()
}

#[cfg(windows)]
mod system {
    use super::PICTURE;
    use std::{ffi::c_void, os::windows::ffi::OsStrExt, path::Path, ptr::null_mut};
    use windows_sys::Win32::{
        Graphics::Gdi::{
            BI_RGB, BITMAP, BITMAPINFO, BITMAPINFOHEADER, DIB_RGB_COLORS, DeleteObject, GetDC,
            GetDIBits, GetObjectW, HBITMAP, HDC, ReleaseDC,
        },
        Storage::FileSystem::{GetFileVersionInfoSizeW, GetFileVersionInfoW, VerQueryValueW},
        UI::{
            Shell::{SHFILEINFOW, SHGFI_ICON, SHGFI_LARGEICON, SHGetFileInfoW},
            WindowsAndMessaging::{DestroyIcon, GetIconInfo, ICONINFO},
        },
    };

    fn wide(text: impl AsRef<std::ffi::OsStr>) -> Vec<u16> {
        text.as_ref().encode_wide().chain([0]).collect()
    }

    /// The description from the version of the file, as in the Task Manager.
    pub fn name(path: &Path) -> Option<String> {
        let path = wide(path);
        // SAFETY: the path ends with a zero, the block is as large as the call is told.
        let block = unsafe {
            let size = GetFileVersionInfoSizeW(path.as_ptr(), null_mut());
            if size == 0 || u64::from(size) > PICTURE {
                return None;
            }
            // Whole words: the content is aligned to them.
            let mut block = vec![0u32; size.div_ceil(4) as usize];
            if GetFileVersionInfoW(path.as_ptr(), 0, size, block.as_mut_ptr().cast()) == 0 {
                return None;
            }
            block
        };
        let find = |name: &str| -> Option<&[u16]> {
            let (mut value, mut length) = (null_mut::<c_void>(), 0u32);
            // SAFETY: the pointer goes into the block, which lives longer than the slice.
            unsafe {
                let found = VerQueryValueW(
                    block.as_ptr().cast(),
                    wide(name).as_ptr(),
                    &mut value,
                    &mut length,
                );
                if found == 0 || value.is_null() || length == 0 {
                    return None;
                }
                let start = (value as usize).checked_sub(block.as_ptr() as usize)?;
                let end = start.checked_add(length as usize * 2)?;
                (end <= block.len() * 4 && start % 2 == 0)
                    .then(|| std::slice::from_raw_parts(value.cast::<u16>(), length as usize))
            }
        };
        // Pairs of a language and a code page. The length of this one is in bytes, so half of it is asked for.
        let languages = {
            let (mut value, mut length) = (null_mut::<c_void>(), 0u32);
            // SAFETY: as above.
            unsafe {
                let query = wide("\\VarFileInfo\\Translation");
                let found = VerQueryValueW(
                    block.as_ptr().cast(),
                    query.as_ptr(),
                    &mut value,
                    &mut length,
                );
                let start = (value as usize).wrapping_sub(block.as_ptr() as usize);
                if found == 0 || length < 4 || start.saturating_add(4) > block.len() * 4 {
                    (0x0409, 0x04b0)
                } else {
                    let pair = value.cast::<u16>();
                    (pair.read_unaligned(), pair.add(1).read_unaligned())
                }
            }
        };
        let (language, page) = languages;
        [(language, page), (0x0409, 0x04b0), (0x0409, 0x04e4)]
            .into_iter()
            .find_map(|(language, page)| {
                let text = find(&format!(
                    "\\StringFileInfo\\{language:04x}{page:04x}\\FileDescription"
                ))?;
                let end = text.iter().position(|&c| c == 0).unwrap_or(text.len());
                let text = String::from_utf16_lossy(&text[..end]);
                Some(text).filter(|text| !text.trim().is_empty())
            })
    }

    pub fn icon(path: &Path) -> Option<(&'static str, Vec<u8>)> {
        if !path.is_file() {
            return None;
        }
        let path = wide(path);
        // SAFETY: the structures are plain numbers; what the calls give is released below.
        unsafe {
            let mut info: SHFILEINFOW = std::mem::zeroed();
            let size = size_of::<SHFILEINFOW>() as u32;
            let flags = SHGFI_ICON | SHGFI_LARGEICON;
            if SHGetFileInfoW(path.as_ptr(), 0, &mut info, size, flags) == 0 || info.hIcon.is_null()
            {
                return None;
            }
            let mut parts: ICONINFO = std::mem::zeroed();
            let known = GetIconInfo(info.hIcon, &mut parts) != 0;
            DestroyIcon(info.hIcon);
            if !known {
                return None;
            }
            let screen = GetDC(null_mut());
            let image = image(screen, parts.hbmColor, parts.hbmMask);
            ReleaseDC(null_mut(), screen);
            for bitmap in [parts.hbmColor, parts.hbmMask] {
                if !bitmap.is_null() {
                    DeleteObject(bitmap);
                }
            }
            image.map(|png| ("image/png", png))
        }
    }

    unsafe fn image(screen: HDC, color: HBITMAP, mask: HBITMAP) -> Option<Vec<u8>> {
        // SAFETY: the bitmap comes from the system, the structure has the size that the call is told.
        let (width, height) = unsafe {
            let mut bitmap: BITMAP = std::mem::zeroed();
            let size = size_of::<BITMAP>() as i32;
            if color.is_null() || GetObjectW(color, size, (&raw mut bitmap).cast()) == 0 {
                return None;
            }
            (bitmap.bmWidth, bitmap.bmHeight)
        };
        if !(1..=256).contains(&width) || !(1..=256).contains(&height) {
            return None;
        }
        let pixels = |bitmap: HBITMAP| -> Option<Vec<u8>> {
            let mut buffer = vec![0u8; (width * height * 4) as usize];
            // SAFETY: with 32 bits a line is exactly width × 4 bytes, so the buffer holds all lines.
            let lines = unsafe {
                let mut info: BITMAPINFO = std::mem::zeroed();
                info.bmiHeader = BITMAPINFOHEADER {
                    biSize: size_of::<BITMAPINFOHEADER>() as u32,
                    biWidth: width,
                    // From top to bottom.
                    biHeight: -height,
                    biPlanes: 1,
                    biBitCount: 32,
                    biCompression: BI_RGB,
                    ..std::mem::zeroed()
                };
                GetDIBits(
                    screen,
                    bitmap,
                    0,
                    height as u32,
                    buffer.as_mut_ptr().cast(),
                    &mut info,
                    DIB_RGB_COLORS,
                )
            };
            (lines == height).then_some(buffer)
        };
        let mut image = pixels(color)?;
        let opaque = image.as_chunks::<4>().0.iter().all(|pixel| pixel[3] == 0);
        // An old icon has no transparency of its own, only the mask.
        let mask = if opaque { Some(pixels(mask)?) } else { None };
        for (i, pixel) in image.as_chunks_mut::<4>().0.iter_mut().enumerate() {
            pixel.swap(0, 2);
            if let Some(mask) = &mask {
                pixel[3] = if mask[i * 4] == 0 { 255 } else { 0 };
            }
        }
        let mut content = Vec::new();
        let mut encoder = png::Encoder::new(&mut content, width as u32, height as u32);
        encoder.set_color(png::ColorType::Rgba);
        encoder.set_depth(png::BitDepth::Eight);
        encoder.write_header().ok()?.write_image_data(&image).ok()?;
        Some(content)
    }
}

#[cfg(target_os = "linux")]
mod system {
    use super::{PICTURE, read};
    use std::{
        fs,
        path::{Path, PathBuf},
        sync::Mutex,
        time::{Duration, Instant},
    };

    /// A line in the menu of the desktop.
    #[derive(Clone, Default)]
    struct Launcher {
        name: String,
        icon: String,
        /// The first word of the command.
        program: PathBuf,
    }

    fn data_folders() -> Vec<PathBuf> {
        let home = std::env::var_os("HOME").map(PathBuf::from);
        let own = std::env::var_os("XDG_DATA_HOME")
            .map(PathBuf::from)
            .or_else(|| Some(home.as_ref()?.join(".local/share")));
        let common = std::env::var("XDG_DATA_DIRS")
            .ok()
            .filter(|list| !list.is_empty())
            .unwrap_or_else(|| "/usr/local/share:/usr/share".into());
        own.into_iter()
            .chain(home.map(|home| home.join(".local/share/flatpak/exports/share")))
            .chain(common.split(':').map(PathBuf::from))
            .chain(["/var/lib/flatpak/exports/share", "/var/lib/snapd/desktop"].map(PathBuf::from))
            .filter(|folder| folder.is_absolute())
            .collect()
    }

    pub(super) fn parse(text: &str) -> Option<(String, String, PathBuf)> {
        let (mut name, mut icon, mut program) = Default::default();
        let mut inside = false;
        for line in text.lines().map(str::trim) {
            if line.starts_with('[') {
                inside = line == "[Desktop Entry]";
                continue;
            }
            let Some((key, value)) = line.split_once('=').filter(|_| inside) else {
                continue;
            };
            let value = value.trim();
            match key.trim() {
                "Name" => name = value.to_owned(),
                "Icon" => icon = value.to_owned(),
                "Exec" => program = first_word(value),
                "NoDisplay" | "Hidden" if value == "true" => return None,
                _ => {}
            }
        }
        (!name.is_empty() && program != PathBuf::new()).then_some((name, icon, program))
    }

    /// The program of a command: not "env" and not the settings before it.
    fn first_word(command: &str) -> PathBuf {
        let mut words = command
            .split_whitespace()
            .map(|word| word.trim_matches('"'))
            .filter(|word| !word.contains('=') && *word != "env" && *word != "/usr/bin/env");
        PathBuf::from(words.next().unwrap_or_default())
    }

    fn launchers() -> Vec<Launcher> {
        static KNOWN: Mutex<Option<(Instant, Vec<Launcher>)>> = Mutex::new(None);
        let mut known = KNOWN
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        if let Some((time, list)) = &*known
            && time.elapsed() < Duration::from_secs(300)
        {
            return list.clone();
        }
        let files = data_folders()
            .into_iter()
            .filter_map(|folder| fs::read_dir(folder.join("applications")).ok())
            .flat_map(|files| files.flatten().take(3000).map(|file| file.path()))
            .filter(|path| path.extension().is_some_and(|kind| kind == "desktop"));
        let list: Vec<_> = files
            .filter_map(|path| parse(&String::from_utf8_lossy(&read(&path)?)))
            .map(|(name, icon, program)| Launcher {
                name,
                icon,
                program,
            })
            .collect();
        *known = Some((Instant::now(), list.clone()));
        list
    }

    /// The line that starts this program: by its path, or else by the name of the file.
    fn launcher(path: &Path) -> Option<Launcher> {
        let list = launchers();
        let same = |launcher: &&Launcher| {
            launcher.program == path
                || launcher.program.is_absolute()
                    && fs::canonicalize(&launcher.program).is_ok_and(|real| real == path)
        };
        let base = path.file_name()?;
        // An interpreter is not the program that it runs.
        let common = [
            "python", "node", "java", "bash", "sh", "electron", "perl", "wine",
        ];
        let is_common = common
            .iter()
            .any(|name| base.to_string_lossy().starts_with(name));
        let named = |launcher: &&Launcher| !is_common && launcher.program.file_name() == Some(base);
        list.iter()
            .find(same)
            .or_else(|| list.iter().find(named))
            .cloned()
    }

    pub fn name(path: &Path) -> Option<String> {
        launcher(path).map(|launcher| launcher.name)
    }

    pub fn icon(path: &Path) -> Option<(&'static str, Vec<u8>)> {
        let icon = launcher(path)?.icon;
        if icon.is_empty() {
            return None;
        }
        let load = |file: PathBuf| {
            let kind = match file.extension()?.to_str()? {
                "png" => "image/png",
                "svg" => "image/svg+xml",
                _ => return None,
            };
            let content = read(&file)?;
            (content.len() as u64 <= PICTURE).then_some((kind, content))
        };
        if icon.starts_with('/') {
            return load(PathBuf::from(icon));
        }
        if icon.contains('/') {
            return None;
        }
        let sizes = ["64x64", "48x48", "128x128", "256x256", "32x32"];
        let folders = data_folders();
        let themed = folders.iter().flat_map(|folder| {
            let theme = folder.join("icons/hicolor");
            sizes
                .map(|size| theme.join(size).join("apps").join(format!("{icon}.png")))
                .into_iter()
                .chain([
                    theme.join("scalable/apps").join(format!("{icon}.svg")),
                    folder.join("pixmaps").join(format!("{icon}.png")),
                    folder.join("pixmaps").join(format!("{icon}.svg")),
                ])
        });
        themed.into_iter().find_map(load)
    }
}

#[cfg(target_os = "macos")]
mod system {
    use super::{PICTURE, read};
    use std::path::Path;

    /// The name of the application is the one of its folder.
    pub fn name(_: &Path) -> Option<String> {
        None
    }

    pub fn icon(path: &Path) -> Option<(&'static str, Vec<u8>)> {
        let files = std::fs::read_dir(path.join("Contents/Resources")).ok()?;
        let mut icons: Vec<_> = files
            .flatten()
            .take(3000)
            .map(|file| file.path())
            .filter(|path| path.extension().is_some_and(|kind| kind == "icns"))
            .collect();
        // The application's own before those of its documents.
        let own = path.file_stem()?.to_string_lossy().to_lowercase();
        icons.sort_by_key(|path| {
            let name = path
                .file_stem()
                .unwrap_or_default()
                .to_string_lossy()
                .to_lowercase();
            let rank = match name.as_str() {
                "appicon" => 0,
                "icon" | "app" => 1,
                name if name == own => 0,
                _ => 2,
            };
            (rank, name)
        });
        let content = super::largest_png(&read(icons.first()?)?)?;
        (content.len() as u64 <= PICTURE).then_some(("image/png", content))
    }
}

/// The smallest picture of an .icns file that is at least 64 pixels wide.
#[cfg(any(target_os = "macos", test))]
fn largest_png(file: &[u8]) -> Option<Vec<u8>> {
    let mut rest = file.strip_prefix(b"icns")?.get(4..)?;
    let mut found: Option<(u32, &[u8])> = None;
    while let Some((head, _)) = rest.split_at_checked(8) {
        let size = u32::from_be_bytes(head[4..].try_into().ok()?) as usize;
        let body = rest.get(8..size)?;
        rest = &rest[size..];
        let width = body
            .strip_prefix(b"\x89PNG\r\n\x1a\n")
            .and_then(|png| Some(u32::from_be_bytes(png.get(8..12)?.try_into().ok()?)));
        if let Some(width) = width.filter(|&width| width >= 64)
            && found.is_none_or(|(other, _)| width < other)
        {
            found = Some((width, body));
        }
    }
    found.map(|(_, body)| body.to_vec())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names() {
        let programs = Programs::default();
        assert!(!programs.knows("/opt/tool"));
        assert_eq!(programs.name("/opt/tool"), "tool");
        assert!(programs.knows("/opt/tool") && !programs.knows(""));
        assert_eq!(programs.name(""), "Без программы");
    }

    #[test]
    fn pictures_of_a_mac() {
        let file = include_bytes!("../icons/icon.icns");
        let png = largest_png(file).unwrap();
        assert!(png.starts_with(b"\x89PNG") && png.len() < file.len());
        assert!(largest_png(b"icns\0\0\0\x10ic07\0\0\0\x03").is_none());
        assert!(largest_png(&file[..file.len() / 2]).is_none() && largest_png(b"").is_none());
    }

    #[cfg(windows)]
    #[test]
    fn windows_programs() {
        let system = std::env::var("SystemRoot").unwrap();
        let path = format!("{system}\\explorer.exe");
        let name = Programs::default().name(&path);
        assert!(!name.is_empty() && name != "explorer", "{name}");
        let (kind, content) = icon(&path).unwrap();
        assert!(kind == "image/png" && content.starts_with(b"\x89PNG"));
        assert!(icon("C:\\none.exe").is_none());
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn launchers() {
        let text = "[Desktop Entry]\nName=Fire\nName[ru]=Огонь\nIcon=fire\nExec=env A=1 \"/opt/fire/fire\" %u\n[Desktop Action new]\nName=Other\nExec=x";
        let (name, icon, program) = system::parse(text).unwrap();
        assert_eq!((&*name, &*icon), ("Fire", "fire"));
        assert_eq!(program, Path::new("/opt/fire/fire"));
        assert!(system::parse("[Desktop Entry]\nName=a\nExec=a\nNoDisplay=true").is_none());
    }
}
