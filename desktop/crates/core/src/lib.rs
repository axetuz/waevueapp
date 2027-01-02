//! What the Waevue app does besides drawing: the account, the subscription with its servers, the encrypted
//! storage and the settings. Secrets stay here and in the service; the interface gets names and numbers.

pub mod api;
pub mod country;
pub mod history;
mod http;
pub mod routes;
pub mod server;
pub mod settings;
pub mod subscription;
pub mod vault;

pub use http::Failure;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");

/// Hex of SHA-256, as the phone apps write it.
pub fn sha256(text: &str) -> String {
    let digest = aws_lc_rs::digest::digest(&aws_lc_rs::digest::SHA256, text.as_bytes());
    digest
        .as_ref()
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect()
}

/// A text field of a JSON object: empty when it is missing or is not a text or a number.
pub(crate) fn text(value: &serde_json::Value, key: &str) -> String {
    match &value[key] {
        serde_json::Value::String(text) => text.clone(),
        serde_json::Value::Number(number) => number.to_string(),
        _ => String::new(),
    }
}

/// The first of the fields that has something in it.
pub(crate) fn first(value: &serde_json::Value, keys: &[&str]) -> String {
    keys.iter()
        .map(|key| text(value, key).trim().to_owned())
        .find(|text| !text.is_empty())
        .unwrap_or_default()
}
