//! The Waevue API, the App methods: see android/backend/README.md.

use crate::{
    first,
    http::{self, Failure},
    text,
    vault::Vault,
};
use serde_json::{Value, json};
use std::{
    sync::LazyLock,
    time::{Duration, Instant},
};
use ureq::http::{HeaderMap, Method, Request, header};
use url::Url;
use zeroize::Zeroizing;

/// The server of this build: WAEVUE_API_URL while building, otherwise the main one. With /api/v1 at the end.
pub static API: LazyLock<String> = LazyLock::new(|| {
    let base = option_env!("WAEVUE_API_URL")
        .filter(|url| !url.is_empty())
        .unwrap_or("https://waevue.cfd");
    let base = base.trim_end_matches('/');
    format!("{}/api/v1", base.strip_suffix("/api/v1").unwrap_or(base))
});

const SESSION: &str = "session";

#[derive(Debug)]
pub enum Error {
    /// The server answered with an error; 400 when it was a success without `success`.
    Status {
        status: u16,
        code: String,
    },
    Http(Failure),
    /// The subscription server wants a browser check: it does not know this app.
    Challenge,
    /// The subscription does not accept this device: the id is missing, or there are too many devices.
    Device {
        missing: bool,
    },
    /// The second factor is needed first.
    Factor(Challenge),
}

impl From<Failure> for Error {
    fn from(failure: Failure) -> Self {
        Error::Http(failure)
    }
}

impl Error {
    pub fn new(status: u16, code: &str) -> Self {
        Error::Status {
            status,
            code: code.into(),
        }
    }

    fn invalid() -> Self {
        Error::Http(Failure::Invalid)
    }

    pub fn status(&self) -> u16 {
        if let Error::Status { status, .. } = self {
            *status
        } else {
            0
        }
    }

    pub fn code(&self) -> &str {
        if let Error::Status { code, .. } = self {
            code
        } else {
            ""
        }
    }
}

type Result<T> = std::result::Result<T, Error>;

/// A sign-in that waits for the second factor. It is kept in memory only.
#[derive(Clone, Debug)]
pub struct Challenge {
    value: Zeroizing<String>,
    pub totp: bool,
    pub backup: bool,
    deadline: Instant,
}

impl Challenge {
    fn new(data: &Value) -> Result<Self> {
        let methods = data["methods"].as_array().ok_or_else(Error::invalid)?;
        let seconds = data["expiresIn"]
            .as_u64()
            .filter(|&s| s > 0)
            .ok_or_else(Error::invalid)?;
        let challenge = Self {
            value: Zeroizing::new(text(data, "challenge")),
            totp: methods.iter().any(|m| m == "totp"),
            backup: methods.iter().any(|m| m == "backup_code"),
            deadline: Instant::now() + Duration::from_secs(seconds.min(3600)),
        };
        if challenge.value.is_empty() || !challenge.totp && !challenge.backup {
            Err(Error::invalid())
        } else {
            Ok(challenge)
        }
    }

    pub fn is_expired(&self) -> bool {
        Instant::now() >= self.deadline
    }
}

#[derive(Clone)]
pub struct Session {
    pub id: String,
    pub label: String,
    token: Zeroizing<String>,
}

impl Session {
    fn new(token: &str, user: &Value) -> Result<Self> {
        let id = text(user, "id");
        if token.is_empty()
            || token.len() > 8192
            || !token.bytes().all(|b| b.is_ascii_graphic())
            || matches!(&*id, "" | "." | "..")
        {
            return Err(Error::invalid());
        }
        let name = first(user, &["username", "email", "name"]);
        let label = if name.is_empty() {
            "Аккаунт Waevue".into()
        } else {
            name
        };
        Ok(Self {
            id,
            label,
            token: Zeroizing::new(token.into()),
        })
    }

    fn completed(data: &Value) -> Result<Self> {
        if data["status"] != "authenticated" {
            return Err(Error::invalid());
        }
        Self::new(data["token"].as_str().unwrap_or(""), &data["user"])
    }

    pub fn store(&self, vault: &Vault) -> std::io::Result<()> {
        let saved =
            json!({ "api": *API, "token": *self.token, "id": self.id, "username": self.label });
        vault.write(SESSION, &Zeroizing::new(serde_json::to_vec(&saved)?))
    }

    /// The session of the last run. One of another server is of no use here.
    pub fn load(vault: &Vault) -> Option<Self> {
        let saved: Value = serde_json::from_slice(&vault.read(SESSION)?).ok()?;
        if saved["api"] != **API {
            return None;
        }
        Self::new(saved["token"].as_str()?, &saved).ok()
    }

    pub fn forget(vault: &Vault) {
        vault.remove(SESSION);
    }
}

// --- Requests

fn exchange(
    method: Method,
    path: &str,
    session: Option<&Session>,
    body: Option<&Value>,
) -> Result<Value> {
    let body = match body {
        Some(body) => {
            let body = serde_json::to_vec(body).map_err(|_| Error::invalid())?;
            Some(("application/json", body))
        }
        None => None,
    };
    transfer(method, path, session, body)
}

/// The same with a body of any kind.
fn transfer(
    method: Method,
    path: &str,
    session: Option<&Session>,
    body: Option<(&str, Vec<u8>)>,
) -> Result<Value> {
    let mut request = Request::builder()
        .method(method)
        .uri(format!("{}{path}", *API));
    if let Some(session) = session {
        request = request.header(header::AUTHORIZATION, format!("Bearer {}", *session.token));
    }
    let body = match body {
        Some((kind, body)) => {
            request = request.header(header::CONTENT_TYPE, kind);
            body
        }
        None => Vec::new(),
    };
    let request = request.body(body).map_err(|_| Error::invalid())?;
    let response = http::send(request, 512 * 1024)?;
    if !(200..300).contains(&response.status) {
        let answer: Value = serde_json::from_slice(&response.body).unwrap_or_default();
        return Err(Error::new(response.status, &text(&answer, "code")));
    }
    if response.body.is_empty() {
        return Ok(json!({ "success": true }));
    }
    serde_json::from_slice(&response.body).map_err(|_| Error::invalid())
}

fn payload(path: &str, session: Option<&Session>, body: Option<&Value>) -> Result<Value> {
    let method = if body.is_some() {
        Method::POST
    } else {
        Method::GET
    };
    let mut envelope = exchange(method, path, session, body)?;
    if envelope["success"] != true {
        return Err(Error::new(400, &text(&envelope, "code")));
    }
    Ok(envelope["data"].take())
}

fn object(path: &str, session: Option<&Session>, body: Option<&Value>) -> Result<Value> {
    Some(payload(path, session, body)?)
        .filter(Value::is_object)
        .ok_or_else(Error::invalid)
}

// --- Sign-in

pub fn sign_in(login: &str, password: &str) -> Result<Session> {
    let data = object(
        "/auth/app/sign-in",
        None,
        Some(&json!({ "login": login, "password": password })),
    )?;
    if data["status"] == "two_factor_required" {
        return Err(Error::Factor(Challenge::new(&data)?));
    }
    Session::completed(&data)
}

pub fn verify_factor(challenge: &Challenge, code: &str) -> Result<Session> {
    if challenge.is_expired() {
        return Err(Error::new(401, "CHALLENGE_EXPIRED"));
    }
    let digits = code.len() == 6 && code.bytes().all(|b| b.is_ascii_digit());
    if code.is_empty() || !(challenge.backup || challenge.totp && digits) {
        return Err(Error::new(400, "INVALID_CODE"));
    }
    let body = json!({ "challenge": *challenge.value, "code": code });
    Session::completed(&object("/auth/app/two-factor/verify", None, Some(&body))?)
}

/// Asks the server whether the session still holds.
pub fn verify(saved: &Session) -> Result<Session> {
    let data = object("/auth/app/session", Some(saved), None)?;
    if !data["session"].is_object() || !data["user"].is_object() {
        return Err(Error::new(401, ""));
    }
    let session = Session::new(&saved.token, &data["user"])?;
    if session.id == saved.id {
        Ok(session)
    } else {
        Err(Error::new(401, ""))
    }
}

pub fn sign_out(session: &Session) -> Result<()> {
    exchange(
        Method::POST,
        "/auth/app/sign-out",
        Some(session),
        Some(&json!({})),
    )
    .map(|_| ())
}

fn resend_after(data: &Value) -> u64 {
    data["resendAfter"].as_u64().unwrap_or(60)
}

/// Mails a code for a new account. Returns the seconds until another one may be asked for.
pub fn request_sign_up(email: &str) -> Result<u64> {
    Ok(resend_after(&object(
        "/auth/app/sign-up/request",
        None,
        Some(&json!({ "email": email })),
    )?))
}

pub fn confirm_sign_up(
    email: &str,
    code: &str,
    username: &str,
    password: &str,
    invite: &str,
) -> Result<Session> {
    let mut body =
        json!({ "email": email, "code": code, "username": username, "password": password });
    if !invite.is_empty() {
        body["referredByCode"] = json!(invite);
    }
    Session::completed(&object("/auth/app/sign-up/confirm", None, Some(&body))?)
}

/// Mails a code. The server answers the same whether or not the address has an account.
pub fn request_password_reset(email: &str) -> Result<u64> {
    Ok(resend_after(&object(
        "/auth/app/password-reset/request",
        None,
        Some(&json!({ "email": email })),
    )?))
}

/// Sets the password and signs the account out everywhere.
pub fn confirm_password_reset(email: &str, code: &str, password: &str) -> Result<()> {
    let body = json!({ "email": email, "code": code, "newPassword": password });
    payload("/auth/app/password-reset/confirm", None, Some(&body)).map(|_| ())
}

// --- Account

pub fn me(session: &Session) -> Result<Value> {
    let data = object("/app/me", Some(session), None)?;
    if text(&data["user"], "id") == session.id {
        Ok(data)
    } else {
        Err(Error::new(401, ""))
    }
}

/// The name of a plan by its key.
pub fn plan_name(session: &Session, key: &str) -> Result<String> {
    let presets = payload("/subscriptions/presets", Some(session), None)?;
    let preset = presets
        .as_array()
        .and_then(|list| list.iter().find(|preset| preset["key"] == key));
    Ok(preset
        .map(|preset| text(preset, "name"))
        .filter(|name| !name.is_empty())
        .unwrap_or_else(|| key.into()))
}

/// What the account says about its owner.
#[derive(Clone, Debug, PartialEq)]
pub struct Profile {
    pub name: String,
    pub username: String,
    pub email: String,
    pub verified: bool,
    pub image: Option<String>,
}

pub const PICTURE: usize = 256 * 1024;

pub fn profile(session: &Session) -> Result<Profile> {
    let user = object("/account/me", Some(session), None)?;
    if text(&user, "id") != session.id {
        return Err(Error::new(401, ""));
    }
    Ok(Profile {
        name: text(&user, "name"),
        username: text(&user, "username"),
        email: text(&user, "email"),
        verified: user["emailVerified"] == true,
        image: Some(text(&user, "image")).filter(|image| !image.is_empty()),
    })
}

/// Changes the name, the nickname or both.
pub fn update_profile(session: &Session, name: Option<&str>, username: Option<&str>) -> Result<()> {
    let mut changes = json!({});
    for (key, value) in [("name", name), ("username", username)] {
        if let Some(value) = value {
            changes[key] = json!(value);
        }
    }
    succeeded(&exchange(
        Method::PATCH,
        "/account/me",
        Some(session),
        Some(&changes),
    )?)
}

/// Sets a JPEG as the picture of the account, or removes the picture.
pub fn set_picture(session: &Session, jpeg: Option<Vec<u8>>) -> Result<()> {
    let method = if jpeg.is_some() {
        Method::PUT
    } else {
        Method::DELETE
    };
    if jpeg
        .as_ref()
        .is_some_and(|jpeg| jpeg.len() > PICTURE || !jpeg.starts_with(&[0xff, 0xd8, 0xff]))
    {
        return Err(Error::invalid());
    }
    let body = jpeg.map(|jpeg| ("image/jpeg", jpeg));
    succeeded(&transfer(
        method,
        "/account/me/avatar",
        Some(session),
        body,
    )?)
}

fn succeeded(answer: &Value) -> Result<()> {
    if answer["success"] == true {
        Ok(())
    } else {
        Err(Error::new(400, &text(answer, "code")))
    }
}

/// The path of a picture on the server of the API. Another address is not asked for anything.
fn picture_path(image: &str) -> Option<&str> {
    let origin = API.strip_suffix("/api/v1")?;
    let path = image.strip_prefix(origin).unwrap_or(image);
    let name = path.strip_prefix("/api/v1/account/avatars/")?;
    let (name, version) = name.split_once("?v=").unwrap_or((name, "1"));
    let plain = |text: &str, more: &str| {
        !text.is_empty()
            && text
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || more.contains(c))
    };
    (plain(name, "_-") && plain(version, "._-")).then_some(path)
}

/// The picture of an account with its media type.
pub fn picture(image: &str) -> Result<(&'static str, Vec<u8>)> {
    let path = picture_path(image).ok_or_else(Error::invalid)?;
    let origin = API.strip_suffix("/api/v1").ok_or_else(Error::invalid)?;
    let request = Request::builder()
        .uri(format!("{origin}{path}"))
        .header(header::ACCEPT, "image/*")
        .body(Vec::new())
        .map_err(|_| Error::invalid())?;
    let response = http::send(request, PICTURE as u64)?;
    if response.status != 200 {
        return Err(Error::new(response.status, ""));
    }
    let kind = image_type(&response.body).ok_or_else(Error::invalid)?;
    Ok((kind, response.body))
}

/// The media type by the first bytes: only what a page may show.
pub fn image_type(content: &[u8]) -> Option<&'static str> {
    match content {
        [0xff, 0xd8, 0xff, ..] => Some("image/jpeg"),
        [0x89, b'P', b'N', b'G', ..] => Some("image/png"),
        [
            b'R',
            b'I',
            b'F',
            b'F',
            _,
            _,
            _,
            _,
            b'W',
            b'E',
            b'B',
            b'P',
            ..,
        ] => Some("image/webp"),
        _ => None,
    }
}

/// The money of the account, "-" when it has never had any.
pub fn balance(session: &Session) -> Result<String> {
    let wallet = object(
        "/account/me/wallet/transactions?limit=1",
        Some(session),
        None,
    )?;
    Ok(money(&wallet["items"][0]["balanceAfter"]))
}

/// "1 234,50 ₽"
pub fn money(value: &Value) -> String {
    let number = match value {
        Value::Number(number) => number.as_f64(),
        Value::String(text) => text.trim().parse::<f64>().ok(),
        _ => None,
    };
    let Some(cents) = number
        .map(|n| (n * 100.0).round())
        .filter(|n| n.abs() < 1e15)
    else {
        return "-".into();
    };
    let sign = if cents < 0.0 { "−" } else { "" };
    let cents = cents.abs() as u64;
    let (whole, rest) = ((cents / 100).to_string(), cents % 100);
    let mut grouped = String::new();
    for (i, digit) in whole.chars().enumerate() {
        if i > 0 && (whole.len() - i) % 3 == 0 {
            grouped.push('\u{a0}');
        }
        grouped.push(digit);
    }
    if rest > 0 {
        format!("{sign}{grouped},{rest:02}\u{a0}₽")
    } else {
        format!("{sign}{grouped}\u{a0}₽")
    }
}

/// The countries of the service for someone who is not signed in.
pub fn countries() -> Result<Value> {
    Some(payload("/app/countries", None, None)?)
        .filter(Value::is_array)
        .ok_or_else(Error::invalid)
}

/// A newer version of the app.
#[derive(Clone, Debug)]
pub struct Release {
    pub version: String,
    pub notes: String,
    /// A mandatory release came out after this version.
    pub required: bool,
    /// Where to get it: a file or a page. None when the server gives no link that can be opened.
    pub url: Option<Url>,
}

/// Asks whether there is a newer version. The server compares, and learns nothing but the system and the
/// version.
pub fn update(system: &str, version: &str) -> Result<Option<Release>> {
    let path = format!("/app/updates?platform={system}&version={version}");
    Release::new(&object(&path, None, None)?)
}

impl Release {
    fn new(data: &Value) -> Result<Option<Self>> {
        let latest = &data["latest"];
        // The latest version also comes when it is already installed.
        if data["updateAvailable"] != true || !latest.is_object() {
            return Ok(None);
        }
        let version = text(latest, "version").trim().to_owned();
        let plain = |c: char| c.is_ascii_alphanumeric() || ".-+".contains(c);
        if version.is_empty() || version.len() > 32 || !version.chars().all(plain) {
            return Err(Error::invalid());
        }
        Ok(Some(Self {
            version,
            notes: text(latest, "notes").trim().chars().take(10_000).collect(),
            required: data["required"] == true,
            url: Url::parse(text(latest, "url").trim())
                .ok()
                .filter(is_plain_https),
        }))
    }
}

/// HTTPS and no name with a password in the address.
fn is_plain_https(url: &Url) -> bool {
    url.scheme() == "https"
        && url.host_str().is_some()
        && url.username().is_empty()
        && url.password().is_none()
}

/// The active subscription: where its servers are and which countries are allowed.
pub struct Subscription {
    pub url: Url,
    pub countries: Vec<String>,
    pub used: Option<u64>,
    /// 0 is no limit.
    pub limit: Option<u64>,
}

impl Subscription {
    pub fn new(session: &Session, data: &Value) -> Result<Self> {
        let subscription = &data["subscription"];
        if !subscription.is_object() {
            return Err(Error::new(404, "NO_SUBSCRIPTION"));
        }
        if subscription["active"] != true || subscription["status"] != "ACTIVE" {
            return Err(Error::new(410, "INACTIVE"));
        }
        let mut link = first(subscription, &["subscriptionUrl"]);
        if link.is_empty() {
            let id = percent_encoding::utf8_percent_encode(
                &session.id,
                percent_encoding::NON_ALPHANUMERIC,
            );
            let own = object(&format!("/subscriptions/{id}"), Some(session), None)?;
            if text(&own, "authUserId") != session.id || own["status"] != "ACTIVE" {
                return Err(Error::new(403, ""));
            }
            link = first(&own, &["subscriptionUrl"]);
        }
        Ok(Self {
            url: Self::address(&link).ok_or_else(|| Error::new(404, "NO_LINK"))?,
            countries: data["countries"]
                .as_array()
                .ok_or_else(Error::invalid)?
                .iter()
                .map(|c| first(c, &["code"]))
                .collect(),
            used: subscription["usedTrafficBytes"].as_u64(),
            limit: subscription["trafficLimitBytes"].as_u64(),
        })
    }

    /// A path alone belongs to the API server.
    fn address(link: &str) -> Option<Url> {
        if link.is_empty() {
            return None;
        }
        Some(Url::parse(&API).ok()?.join(link).ok()?).filter(is_plain_https)
    }

    /// The host and port that the device id is made for.
    pub fn host(&self) -> String {
        let port = self.url.port().map_or(-1, i32::from);
        format!(
            "{}:{port}",
            self.url.host_str().unwrap_or_default().to_lowercase()
        )
    }

    /// Downloads the servers. The token of the account is not sent: the address may be on another server.
    pub fn download(&self, hwid: Option<&str>) -> Result<String> {
        let mut request = Request::builder().uri(self.url.as_str());
        if let Some(hwid) = hwid {
            request = request
                .header("x-hwid", hwid)
                .header("x-device-os", http::system())
                .header(
                    "x-device-model",
                    format!("{} {}", http::system(), std::env::consts::ARCH),
                );
        }
        let response = http::send(
            request.body(Vec::new()).map_err(|_| Error::invalid())?,
            4 << 20,
        )?;
        let on = |name: &str| flag(&response.headers, name);
        let missing = on("x-hwid-not-supported");
        if missing || on("x-hwid-max-devices-reached") || on("x-hwid-limit") {
            return Err(Error::Device { missing });
        }
        let page = response
            .headers
            .get(header::CONTENT_TYPE)
            .is_some_and(|kind| {
                kind.to_str()
                    .is_ok_and(|kind| kind.to_lowercase().contains("text/html"))
            });
        if page {
            return Err(Error::Challenge);
        }
        if response.status != 200 {
            return Err(Error::new(response.status, "DOWNLOAD"));
        }
        String::from_utf8(response.body).map_err(|_| Error::invalid())
    }
}

fn flag(headers: &HeaderMap, name: &str) -> bool {
    headers
        .get(name)
        .is_some_and(|value| value.as_bytes().eq_ignore_ascii_case(b"true"))
}

/// "12 дней" until the end of the subscription.
pub fn remaining(expiry: &str, now: time::OffsetDateTime) -> String {
    let Ok(end) =
        time::OffsetDateTime::parse(expiry, &time::format_description::well_known::Rfc3339)
    else {
        return "-".into();
    };
    let seconds = (end - now).whole_seconds();
    if seconds <= 0 {
        return "Истекла".into();
    }
    let days = (seconds + 86399) / 86400;
    let word = match (days % 10, days % 100) {
        (_, 11..=14) => "дней",
        (1, _) => "день",
        (2..=4, _) => "дня",
        _ => "дней",
    };
    format!("{days} {word}")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn session() -> Session {
        Session::new("token", &json!({ "id": "7", "username": "ann" })).unwrap()
    }

    #[test]
    fn pictures() {
        let origin = API.strip_suffix("/api/v1").unwrap();
        for good in [
            "/api/v1/account/avatars/a_B-1",
            "/api/v1/account/avatars/a?v=1.2",
        ] {
            assert_eq!(picture_path(good), Some(good));
            assert_eq!(picture_path(&format!("{origin}{good}")), Some(good));
        }
        for bad in [
            "",
            "https://example.org/api/v1/account/avatars/a",
            "/api/v1/account/avatars/",
            "/api/v1/account/avatars/../me",
            "/api/v1/account/avatars/a?v=",
            "/api/v1/account/avatars/a?x=1",
            "//example.org/a",
        ] {
            assert_eq!(picture_path(bad), None, "{bad}");
        }
        assert_eq!(image_type(b"\xff\xd8\xff\xe0"), Some("image/jpeg"));
        assert_eq!(image_type(b"<svg"), None);
        assert!(set_picture(&session(), Some(b"GIF89a".to_vec())).is_err());
    }

    #[test]
    fn amounts() {
        for (value, text) in [
            (json!(0), "0\u{a0}₽"),
            (json!("1234.5"), "1\u{a0}234,50\u{a0}₽"),
            (json!(-1234567), "−1\u{a0}234\u{a0}567\u{a0}₽"),
            (json!(null), "-"),
            (json!("x"), "-"),
        ] {
            assert_eq!(money(&value), text);
        }
    }

    #[test]
    fn sessions() {
        assert_eq!(session().label, "ann");
        for (token, id) in [
            ("", "7"),
            ("two words", "7"),
            ("line\nbreak", "7"),
            ("token", ""),
            ("token", ".."),
        ] {
            assert!(
                Session::new(token, &json!({ "id": id })).is_err(),
                "{token:?} {id:?}"
            );
        }
        assert!(
            Session::completed(
                &json!({ "status": "pending", "token": "t", "user": { "id": "7" } })
            )
            .is_err()
        );
    }

    #[test]
    fn subscriptions() {
        let data = |link: &str| {
            json!({
                "subscription": { "active": true, "status": "ACTIVE", "subscriptionUrl": link, "usedTrafficBytes": 5, "trafficLimitBytes": 0 },
                "countries": [{ "code": "DE" }],
            })
        };
        let good = Subscription::new(&session(), &data("https://sub.example.org/x")).unwrap();
        assert_eq!(
            (good.host().as_str(), good.used, good.limit),
            ("sub.example.org:-1", Some(5), Some(0))
        );
        assert!(
            Subscription::new(&session(), &data("/sub/x"))
                .unwrap()
                .url
                .as_str()
                .starts_with("https://")
        );
        for link in [
            "http://example.org/x",
            "https://user:pass@example.org/x",
            "file:///etc/passwd",
            "javascript:1",
        ] {
            assert_eq!(
                Subscription::new(&session(), &data(link))
                    .err()
                    .unwrap()
                    .status(),
                404,
                "{link}"
            );
        }
        let ended = json!({ "subscription": { "active": false, "status": "EXPIRED" } });
        assert_eq!(
            Subscription::new(&session(), &ended)
                .err()
                .unwrap()
                .status(),
            410
        );
        assert_eq!(
            Subscription::new(&session(), &json!({}))
                .err()
                .unwrap()
                .status(),
            404
        );
    }

    #[test]
    fn updates() {
        let answer = |available: bool, latest: Value| {
            Release::new(
                &json!({ "updateAvailable": available, "required": true, "latest": latest }),
            )
        };
        let latest = |version: &str, url: &str| json!({ "platform": "windows", "version": version, "url": url, "notes": " Новое ", "sha256": null });
        let good = answer(true, latest("1.0.2", "https://example.org/a.exe"))
            .unwrap()
            .unwrap();
        assert!(good.version == "1.0.2" && good.notes == "Новое" && good.required);
        assert_eq!(good.url.unwrap().as_str(), "https://example.org/a.exe");

        assert!(
            answer(false, latest("1.0.1", "https://example.org/"))
                .unwrap()
                .is_none()
        );
        assert!(answer(false, Value::Null).unwrap().is_none());
        // The link goes to the system to be opened: nothing but a web page may get there.
        for link in [
            "",
            "http://example.org/",
            "file:///C:/a.exe",
            "ms-settings:",
            "https://a@example.org/",
            "a.exe",
        ] {
            let release = answer(true, latest("1.0.2", link)).unwrap().unwrap();
            assert!(release.url.is_none(), "{link}");
        }
        for version in ["", "1.0 beta", "<b>1</b>", &"1".repeat(33)] {
            assert!(answer(true, latest(version, "")).is_err(), "{version}");
        }
    }

    /// The phone app has had releases, so an old version of it must get one.
    #[test]
    #[ignore = "asks the real server"]
    fn real_updates() {
        update(std::env::consts::OS, crate::VERSION).unwrap();
        let release = update("android", "1.0.0").unwrap().unwrap();
        assert!(!release.version.is_empty() && release.url.is_some());
    }

    #[test]
    fn factors() {
        let challenge =
            Challenge::new(&json!({ "challenge": "c", "expiresIn": 60, "methods": ["totp"] }))
                .unwrap();
        assert!(challenge.totp && !challenge.backup && !challenge.is_expired());
        for code in ["", "12345", "abcdef"] {
            assert_eq!(
                verify_factor(&challenge, code).err().unwrap().code(),
                "INVALID_CODE"
            );
        }
        assert!(
            Challenge::new(&json!({ "challenge": "c", "expiresIn": 60, "methods": ["sms"] }))
                .is_err()
        );
    }

    #[test]
    fn days_left() {
        let now = time::OffsetDateTime::UNIX_EPOCH;
        for (end, expected) in [
            ("1970-01-01T01:00:00Z", "1 день"),
            ("1970-01-04T00:00:00.000Z", "3 дня"),
            ("1970-01-12T00:00:00Z", "11 дней"),
            ("1969-12-31T00:00:00Z", "Истекла"),
            ("soon", "-"),
        ] {
            assert_eq!(remaining(end, now), expected);
        }
    }
}
