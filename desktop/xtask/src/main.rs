//! Builds the desktop app with everything it needs.
//!
//!     cargo xtask stage     the service, the core, Wintun and the geo files in target/stage
//!     cargo xtask dev       the same for debugging, then starts the app
//!     cargo xtask bundle    installers and the portable archive for this system in target/release/bundle
//!
//! Needs Go of the version in android/backend/go.mod; `bundle` also needs Node.js, for the Tauri command line.

use std::{
    collections::{BTreeMap, BTreeSet},
    env, fs,
    path::{Path, PathBuf},
    process::{Command, ExitCode},
};

use serde_json::Value;
use sha2::{Digest, Sha256};

type Outcome<T = ()> = Result<T, Box<dyn std::error::Error>>;

const TAURI: &str = "@tauri-apps/cli@2.13.1";

/// The driver of the interface on Windows, signed by its author. https://www.wintun.net
const WINTUN: &str = "https://www.wintun.net/builds/wintun-0.14.1.zip";
const WINTUN_SHA256: &str = "07c256185d6ee3652e09fa55c0b673e2624b565e02c4b9091c79ca7d2f24ef51";

fn main() -> ExitCode {
    let result = match env::args().nth(1).as_deref() {
        Some("stage") => stage(true).map(|folder| println!("{}", folder.display())),
        Some("dev") => dev(),
        Some("bundle") => bundle(),
        _ => Err("cargo xtask stage | dev | bundle".into()),
    };
    match result {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("{e}");
            ExitCode::FAILURE
        }
    }
}

fn root() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .expect("xtask lies in the workspace")
        .to_owned()
}

fn program(name: &str) -> String {
    format!("{name}{}", env::consts::EXE_SUFFIX)
}

fn run(command: &mut Command) -> Outcome {
    let status = command
        .status()
        .map_err(|e| format!("{}: {e}", command.get_program().display()))?;
    if status.success() {
        Ok(())
    } else {
        Err(format!("{} failed", command.get_program().display()).into())
    }
}

fn stage(release: bool) -> Outcome<PathBuf> {
    let root = root();
    let folder = root
        .join("target")
        .join(if release { "stage" } else { "debug" });
    fs::create_dir_all(&folder)?;
    engines(&root, &folder)?;
    for name in ["geoip.dat", "geosite.dat"] {
        copy_new(
            &root.join("../android/src/main/assets").join(name),
            &folder.join(name),
        )?;
    }
    if cfg!(windows) {
        wintun(&root, &folder)?;
    }
    let mut cargo = Command::new(env!("CARGO"));
    cargo
        .current_dir(&root)
        .args(["build", "--locked", "--package", "waevue-service"]);
    if release {
        run(cargo.arg("--release"))?;
        let name = program("waevue-service");
        fs::copy(root.join("target/release").join(&name), folder.join(&name))?;
    } else {
        run(&mut cargo)?;
    }
    Ok(folder)
}

/// The cores as programs: Xray, the one of the phone apps, see android/backend/desktop.go, and mihomo, see
/// cores/mihomo/main.go. Without cgo, so they need no C compiler and no libraries of the system.
fn engines(root: &Path, folder: &Path) -> Outcome {
    // -checklinkname=0: Xray takes procyield from the Go runtime for its interface on Windows.
    let cores = [
        (
            "../android/backend",
            "waevue_desktop",
            "-s -w -checklinkname=0",
            "waevue-engine",
        ),
        ("cores/mihomo", "with_gvisor", "-s -w", "waevue-mihomo"),
    ];
    let mut builds = Vec::new();
    for (source, tags, flags, name) in cores {
        let build = Command::new("go")
            .current_dir(root.join(source))
            .env("CGO_ENABLED", "0")
            .args(["build", "-mod=readonly", "-trimpath", "-tags", tags])
            .args(["-ldflags", flags, "-o"])
            .arg(folder.join(program(name)))
            .arg(".")
            .spawn();
        builds.push((name, build.map_err(|e| format!("go: {e}"))?));
    }
    for (name, mut build) in builds {
        if !build.wait()?.success() {
            return Err(format!("{name} was not built").into());
        }
    }
    Ok(())
}

fn wintun(root: &Path, folder: &Path) -> Outcome {
    let library = folder.join("wintun.dll");
    if library.exists() {
        return Ok(());
    }
    let cache = root.join("target/wintun");
    fs::create_dir_all(&cache)?;
    let archive = cache.join("wintun.zip");
    run(Command::new("curl.exe")
        .args([
            "--fail",
            "--silent",
            "--show-error",
            "--location",
            "--output",
        ])
        .arg(&archive)
        .arg(WINTUN))?;
    let digest = Sha256::digest(fs::read(&archive)?);
    let hex: String = digest.iter().map(|byte| format!("{byte:02x}")).collect();
    if hex != WINTUN_SHA256 {
        fs::remove_file(&archive)?;
        return Err(format!("Wintun has another checksum: {hex}").into());
    }
    let architecture = if cfg!(target_arch = "aarch64") {
        "arm64"
    } else {
        "amd64"
    };
    let inner = format!("wintun/bin/{architecture}/wintun.dll");
    // tar of Windows reads zip files; one from Git, which may come first in PATH, does not.
    let tar = Path::new(&env::var("SystemRoot")?).join("System32/tar.exe");
    run(Command::new(tar)
        .arg("-xf")
        .arg(&archive)
        .arg("-C")
        .arg(&cache)
        .arg(&inner))?;
    fs::copy(cache.join(inner), library)?;
    Ok(())
}

/// The license texts of the Rust libraries inside the app and the service, equal texts once.
fn notices(root: &Path, file: &Path) -> Outcome {
    let rustc = Command::new("rustc").arg("-vV").output()?;
    let rustc = String::from_utf8(rustc.stdout)?;
    let host = rustc
        .lines()
        .find_map(|line| line.strip_prefix("host: "))
        .ok_or("rustc names no host")?;
    let output = Command::new(env!("CARGO"))
        .current_dir(root)
        .args([
            "metadata",
            "--locked",
            "--format-version",
            "1",
            "--filter-platform",
            host,
        ])
        .output()?;
    let metadata: Value = serde_json::from_slice(&output.stdout)?;
    let list = |value: &Value| value.as_array().cloned().unwrap_or_default();
    let nodes = list(&metadata["resolve"]["nodes"]);
    let packages = list(&metadata["packages"]);

    let ours = |package: &&Value| {
        matches!(
            package["name"].as_str(),
            Some("waevue-app" | "waevue-service")
        )
    };
    let mut open: Vec<Value> = packages
        .iter()
        .filter(ours)
        .map(|package| package["id"].clone())
        .collect();
    let mut used = BTreeSet::new();
    while let Some(id) = open.pop() {
        if !used.insert(id.to_string()) {
            continue;
        }
        let Some(node) = nodes.iter().find(|node| node["id"] == id) else {
            continue;
        };
        // Not what only builds or tests the programs.
        let linked = |dependency: &Value| {
            list(&dependency["dep_kinds"])
                .iter()
                .any(|kind| kind["kind"].is_null())
        };
        open.extend(
            list(&node["deps"])
                .into_iter()
                .filter(linked)
                .map(|dependency| dependency["pkg"].clone()),
        );
    }

    let mut texts = Texts::new();
    let mut summary = String::new();
    // The packages of this repository have no source.
    for package in packages
        .iter()
        .filter(|p| used.contains(&p["id"].to_string()) && !p["source"].is_null())
    {
        let field = |name: &str| package[name].as_str().unwrap_or_default();
        let name = format!("{} {}", field("name"), field("version"));
        summary += &format!("{name}: {} {}\n", field("license"), field("repository"));
        let folder = Path::new(field("manifest_path"))
            .parent()
            .ok_or("a package without a folder")?;
        collect_licenses(&name, folder, &mut texts)?;
    }
    fs::write(file, summary + &license_texts(texts))?;
    Ok(())
}

/// The license texts of the Go libraries inside a core.
fn go_notices(module: &Path, file: &Path) -> Outcome {
    let output = Command::new("go")
        .current_dir(module)
        .env("CGO_ENABLED", "0")
        .args(["list", "-deps", "-tags", "with_gvisor", "-f"])
        .arg("{{with .Module}}{{if not .Main}}{{.Path}} {{.Version}}\t{{.Dir}}{{end}}{{end}}")
        .arg(".")
        .output()?;
    let modules: BTreeSet<String> = String::from_utf8(output.stdout)?
        .lines()
        .filter(|line| !line.is_empty() && !line.starts_with("waevue"))
        .map(Into::into)
        .collect();
    if modules.is_empty() {
        return Err("go lists no libraries".into());
    }
    let mut texts = Texts::new();
    let mut summary = String::new();
    for module in modules {
        let (name, folder) = module.split_once('\t').ok_or("a module without a folder")?;
        summary += &format!("{name}\n");
        collect_licenses(name, Path::new(folder), &mut texts)?;
    }
    fs::write(file, summary + &license_texts(texts))?;
    Ok(())
}

type Texts = BTreeMap<String, BTreeSet<String>>;

fn collect_licenses(name: &str, folder: &Path, texts: &mut Texts) -> Outcome {
    for entry in fs::read_dir(folder)? {
        let path = entry?.path();
        let title = path
            .file_name()
            .unwrap_or_default()
            .to_string_lossy()
            .to_uppercase();
        if path.is_file()
            && ["LICEN", "COPYING", "COPYRIGHT", "NOTICE"]
                .iter()
                .any(|start| title.starts_with(start))
        {
            let text = String::from_utf8_lossy(&fs::read(&path)?).replace('\r', "");
            texts
                .entry(text.trim().to_owned())
                .or_default()
                .insert(name.to_owned());
        }
    }
    Ok(())
}

fn license_texts(texts: Texts) -> String {
    let mut all = String::new();
    for (text, names) in texts {
        let names: Vec<String> = names.into_iter().collect();
        all += &format!("\n{}\n{}\n\n{text}\n", "-".repeat(80), names.join(", "));
    }
    all
}

fn copy_new(from: &Path, to: &Path) -> Outcome {
    let same =
        |a: &Path, b: &Path| Some(fs::metadata(a).ok()?.len() == fs::metadata(b).ok()?.len());
    if same(from, to) != Some(true) {
        fs::copy(from, to).map_err(|e| format!("{}: {e}", from.display()))?;
    }
    Ok(())
}

fn dev() -> Outcome {
    stage(false)?;
    run(Command::new(env!("CARGO"))
        .current_dir(root())
        .args(["run", "--package", "waevue-app"]))
}

fn bundle() -> Outcome {
    let root = root();
    let folder = stage(true)?;
    notices(&root, &folder.join("NOTICE-Rust.txt"))?;
    go_notices(
        &root.join("cores/mihomo"),
        &folder.join("NOTICE-mihomo.txt"),
    )?;
    let app = root.join("crates/app");
    let config = root
        .join("bundle")
        .join(format!("{}.json", env::consts::OS));
    let npx = if cfg!(windows) { "npx.cmd" } else { "npx" };
    run(Command::new(npx)
        .current_dir(&app)
        .args(["--yes", TAURI, "build", "--config"])
        .arg(&config)
        .args(env::args().skip(2)))?;
    if cfg!(target_os = "macos") {
        return Ok(());
    }
    portable(&root, &app, &config)
}

/// The files of the installer in one folder. By portable.txt the app knows that it is not installed.
fn portable(root: &Path, app: &Path, config: &Path) -> Outcome {
    // An archive that was unpacked next to itself has the data of whoever tries it: only the stage is cleared.
    let output = root.join("target/release/bundle/portable");
    fs::create_dir_all(&output)?;
    let stage = root.join("target/portable");
    if stage.exists() {
        fs::remove_dir_all(&stage)?;
    }
    let folder = stage.join("Waevue");
    let copy = |from: &Path, name: &str| -> Outcome {
        let to = folder.join(name);
        fs::create_dir_all(to.parent().ok_or("a file without a folder")?)?;
        fs::copy(from, to).map_err(|e| format!("{}: {e}", from.display()))?;
        Ok(())
    };
    let config: Value = serde_json::from_slice(&fs::read(config)?)?;
    let resources = config["bundle"]["resources"].as_object();
    for (from, name) in resources.ok_or("the configuration names no files")? {
        copy(
            &app.join(from),
            name.as_str().ok_or("a file without a name")?,
        )?;
    }
    let name = program("waevue");
    copy(&root.join("target/release").join(&name), &name)?;
    copy(&root.join("bundle/portable.txt"), "portable.txt")?;

    let version = env!("CARGO_PKG_VERSION");
    let mut tar;
    if cfg!(windows) {
        let architecture = if cfg!(target_arch = "aarch64") {
            "arm64"
        } else {
            "x64"
        };
        // tar of Windows makes a zip file when the name asks for one.
        tar = Command::new(Path::new(&env::var("SystemRoot")?).join("System32/tar.exe"));
        tar.args(["-a", "-c", "-f"])
            .arg(output.join(format!("Waevue_{version}_{architecture}-portable.zip")));
    } else {
        let architecture = if cfg!(target_arch = "aarch64") {
            "arm64"
        } else {
            "amd64"
        };
        tar = Command::new("tar");
        tar.args(["--owner=0", "--group=0", "-czf"])
            .arg(output.join(format!("Waevue_{version}_{architecture}-portable.tar.gz")));
    }
    run(tar.arg("-C").arg(&stage).arg("Waevue"))
}
