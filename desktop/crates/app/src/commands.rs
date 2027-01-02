//! What the window may ask for. The list is repeated in build.rs and capabilities/main.json: a command that
//! is missing there is refused.

use crate::model::{self, App, Changes, NewAccount, Profile, View};
use serde_json::{Map, Value};
use std::{sync::Arc, time::Duration};
use tauri::{State, Wry, ipc::Invoke};
use waevue_core::settings::Group;
use waevue_ipc::{AppRule, Request, call};
use zeroize::Zeroizing;

type Shared<'a> = State<'a, Arc<App>>;
type Outcome<T = ()> = Result<T, String>;

pub fn handler() -> impl Fn(Invoke<Wry>) -> bool + Send + Sync + 'static {
    tauri::generate_handler![
        state,
        refresh,
        connect,
        disconnect,
        reconnect,
        select,
        choose_node,
        inspect,
        set_chain,
        choose_chain,
        delete_chain,
        measure,
        change,
        place_rules,
        remove_rule,
        geo,
        traffic,
        history,
        apps,
        app_icon,
        connections,
        close,
        set_app_rule,
        set_autostart,
        profile,
        save_profile,
        sign_in,
        verify_factor,
        cancel_factor,
        request_sign_up,
        confirm_sign_up,
        request_reset,
        confirm_reset,
        sign_out,
        logs,
        log_level,
        check_updates,
        download_update,
    ]
}

async fn ask(request: Request, seconds: u64) -> Outcome<Value> {
    call(&request, Duration::from_secs(seconds))
        .await
        .map_err(|e| e.to_string())
}

/// `zone` is what the page knows better: the minutes between the time of the user and the one of the world.
#[tauri::command]
async fn state(app: Shared<'_>, zone: i32) -> Outcome<View> {
    Ok(app.view(zone).await)
}

#[tauri::command]
async fn refresh(app: Shared<'_>) -> Outcome {
    app.inner().clone().refresh().await;
    Ok(())
}

#[tauri::command]
async fn connect(app: Shared<'_>) -> Outcome {
    app.connect().await
}

#[tauri::command]
async fn disconnect(app: Shared<'_>) -> Outcome {
    app.disconnect().await
}

#[tauri::command]
async fn reconnect(app: Shared<'_>) -> Outcome {
    app.reconnect().await
}

#[tauri::command]
async fn select(app: Shared<'_>, name: Option<String>) -> Outcome {
    app.select(name).await
}

/// Takes one of the servers of a location, or the fastest.
#[tauri::command]
async fn choose_node(app: Shared<'_>, name: String, node: Option<String>) -> Outcome {
    app.choose_node(name, node).await
}

/// Finds out what the servers of a location are good for. The state has the answers as they come.
#[tauri::command]
async fn inspect(app: Shared<'_>, name: String) -> Outcome {
    app.inspect(name).await
}

#[tauri::command]
async fn set_chain(app: Shared<'_>, names: Vec<String>) -> Outcome {
    app.set_chain(names).await
}

#[tauri::command]
async fn choose_chain(app: Shared<'_>) -> Outcome {
    app.choose_chain().await
}

#[tauri::command]
async fn delete_chain(app: Shared<'_>) -> Outcome {
    app.delete_chain().await
}

#[tauri::command]
async fn measure(app: Shared<'_>) -> Outcome {
    app.measure().await
}

/// Changes the settings that are named, see model/settings.rs.
#[tauri::command]
async fn change(app: Shared<'_>, changes: Map<String, Value>) -> Outcome {
    app.change(changes).await
}

#[tauri::command]
async fn place_rules(
    app: Shared<'_>,
    group: Group,
    text: String,
    instead: Option<String>,
) -> Outcome {
    app.place_rules(group, &text, instead).await
}

#[tauri::command]
async fn remove_rule(app: Shared<'_>, group: Group, rule: String) -> Outcome {
    app.remove_rule(group, &rule)
}

/// The categories that a rule may name.
#[tauri::command]
async fn geo() -> Outcome<Value> {
    ask(Request::Geo, 20).await
}

/// The traffic of the running tunnel, second by second.
#[tauri::command]
async fn traffic(after: i64) -> Outcome<Value> {
    ask(Request::Traffic { after }, 4).await
}

/// The traffic of the last weeks, day by day.
#[tauri::command]
async fn history(app: Shared<'_>) -> Outcome<Vec<u64>> {
    Ok(app.history())
}

#[tauri::command]
async fn apps(app: Shared<'_>) -> Outcome<Value> {
    app.apps().await
}

#[tauri::command]
async fn app_icon(app: Shared<'_>, id: String) -> Outcome<Option<String>> {
    app.app_icon(id).await
}

#[tauri::command]
async fn connections(id: String) -> Outcome<Value> {
    ask(Request::Connections { app: id }, 4).await
}

/// Ends a connection of a program, or with 0 all of them.
#[tauri::command]
async fn close(id: String, connection: i64) -> Outcome<Value> {
    ask(
        Request::Close {
            app: id,
            connection,
        },
        4,
    )
    .await
}

#[tauri::command]
async fn set_app_rule(app: Shared<'_>, rule: AppRule) -> Outcome {
    app.set_app_rule(rule).await
}

#[tauri::command]
async fn set_autostart(app: Shared<'_>, on: bool) -> Outcome {
    app.set_autostart(on).await
}

#[tauri::command]
async fn profile(app: Shared<'_>) -> Outcome<Profile> {
    app.profile().await
}

#[tauri::command]
async fn save_profile(app: Shared<'_>, form: Changes) -> Outcome {
    app.save_profile(form).await
}

#[tauri::command]
async fn sign_in(app: Shared<'_>, login: String, password: String) -> Outcome {
    app.sign_in(login, Zeroizing::new(password)).await
}

#[tauri::command]
async fn verify_factor(app: Shared<'_>, code: String) -> Outcome {
    app.verify_factor(code).await
}

#[tauri::command]
async fn cancel_factor(app: Shared<'_>) -> Outcome {
    app.cancel_factor();
    Ok(())
}

#[tauri::command]
async fn request_sign_up(email: String) -> Outcome<u64> {
    model::request_code(email, false).await
}

#[tauri::command]
async fn confirm_sign_up(app: Shared<'_>, form: NewAccount) -> Outcome {
    app.confirm_sign_up(form).await
}

#[tauri::command]
async fn request_reset(email: String) -> Outcome<u64> {
    model::request_code(email, true).await
}

#[tauri::command]
async fn confirm_reset(email: String, code: String, password: String) -> Outcome {
    model::confirm_reset(email, code, Zeroizing::new(password)).await
}

#[tauri::command]
async fn sign_out(app: Shared<'_>) -> Outcome {
    app.sign_out().await
}

#[tauri::command]
async fn check_updates(app: Shared<'_>) -> Outcome {
    app.inner().clone().check_updates().await;
    Ok(())
}

/// The page does not name the address: it opens what the server has given.
#[tauri::command]
async fn download_update(app: Shared<'_>) -> Outcome {
    app.download_update().await
}

/// The log of the core after a line number: the number of the last line, then the lines.
#[tauri::command]
async fn logs(after: i64) -> Outcome<Value> {
    ask(Request::Logs { after }, 5).await
}

#[tauri::command]
async fn log_level(level: u8, access: bool) -> Outcome<Value> {
    ask(Request::LogLevel { level, access }, 5).await
}
