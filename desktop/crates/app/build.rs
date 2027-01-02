/// The window may call these commands and nothing else, see capabilities/main.json.
const COMMANDS: &[&str] = &[
    "state",
    "refresh",
    "connect",
    "disconnect",
    "reconnect",
    "select",
    "choose_node",
    "inspect",
    "set_chain",
    "choose_chain",
    "delete_chain",
    "measure",
    "change",
    "place_rules",
    "remove_rule",
    "geo",
    "traffic",
    "history",
    "apps",
    "app_icon",
    "connections",
    "close",
    "set_app_rule",
    "set_autostart",
    "profile",
    "save_profile",
    "sign_in",
    "verify_factor",
    "cancel_factor",
    "request_sign_up",
    "confirm_sign_up",
    "request_reset",
    "confirm_reset",
    "sign_out",
    "logs",
    "log_level",
    "check_updates",
    "download_update",
];

fn main() {
    println!("cargo:rerun-if-env-changed=WAEVUE_API_URL");
    let manifest = tauri_build::AppManifest::new().commands(COMMANDS);
    tauri_build::try_build(tauri_build::Attributes::new().app_manifest(manifest))
        .expect("the Tauri configuration");
}
