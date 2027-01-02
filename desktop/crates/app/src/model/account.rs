//! Signing in and out, the profile, and the forms around them.

use super::{App, Outcome, SERVERS, Servers, blocking};
use crate::words;
use base64::{Engine, prelude::BASE64_STANDARD};
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use tauri::async_runtime::spawn;
use waevue_core::{
    api::{self, Error, Session},
    history::History,
};
use zeroize::Zeroizing;

/// What the profile page shows.
#[derive(Serialize)]
pub struct Profile {
    name: String,
    username: String,
    email: String,
    verified: bool,
    /// A data URL.
    picture: Option<String>,
}

/// The form of the profile page.
#[derive(Deserialize)]
pub struct Changes {
    name: String,
    username: String,
    /// A new picture, a JPEG in Base64. An empty one removes the picture.
    picture: Option<String>,
}

#[derive(Deserialize)]
pub struct NewAccount {
    email: String,
    code: String,
    username: String,
    password: Zeroizing<String>,
    invite: String,
}

impl App {
    fn begin(&self) -> Outcome {
        if self.is_connected() {
            return Err("Сначала отключите VPN".into());
        }
        let mut model = self.model();
        if model.loading {
            return Err("Список серверов обновляется. Повторите через несколько секунд.".into());
        }
        model.loading = true;
        model.error = None;
        Ok(())
    }

    fn finish(&self) {
        self.model().loading = false;
    }

    /// Runs a request that ends with a session.
    async fn enter(
        self: &Arc<Self>,
        work: impl FnOnce() -> Result<Session, Error> + Send + 'static,
    ) -> Outcome<Result<(), Error>> {
        self.begin()?;
        let result = blocking(work).await;
        self.finish();
        match result? {
            Ok(session) => {
                self.forget_account();
                let stored = session.store(&self.vault);
                let history = self.load_history(&session);
                let mut model = self.model();
                model.history = history;
                model.session = Some(session);
                model.confirmed = true;
                drop(model);
                spawn(self.clone().refresh());
                stored.map_err(|_| "Вход выполнен, но сессия не сохранена на диске")?;
                Ok(Ok(()))
            }
            Err(error) => Ok(Err(error)),
        }
    }

    pub async fn sign_in(self: &Arc<Self>, login: String, password: Zeroizing<String>) -> Outcome {
        let login = login.trim().to_owned();
        if login.is_empty() || password.is_empty() {
            return Err("Введите логин и пароль".into());
        }
        match self.enter(move || api::sign_in(&login, &password)).await? {
            Err(Error::Factor(challenge)) => {
                self.model().challenge = Some(challenge);
                Ok(())
            }
            result => result.map_err(|error| words::sign_in(&error)),
        }
    }

    pub async fn verify_factor(self: &Arc<Self>, code: String) -> Outcome {
        let challenge = self
            .model()
            .challenge
            .clone()
            .ok_or("Подтверждение истекло. Войдите снова.")?;
        let code = code.trim().to_owned();
        self.enter(move || api::verify_factor(&challenge, &code))
            .await?
            .map_err(|error| {
                let (text, over) = words::factor(&error);
                if over {
                    self.cancel_factor();
                }
                text
            })
    }

    pub fn cancel_factor(&self) {
        self.model().challenge = None;
    }

    pub async fn confirm_sign_up(self: &Arc<Self>, form: NewAccount) -> Outcome {
        let code = digits(&form.code)?;
        check_password(&form.password)?;
        if form.username.trim().is_empty() {
            return Err("Введите никнейм".into());
        }
        let result = self.enter(move || {
            api::confirm_sign_up(
                form.email.trim(),
                &code,
                form.username.trim(),
                &form.password,
                form.invite.trim(),
            )
        });
        result.await?.map_err(|error| words::code(&error))
    }

    // --- The profile

    fn signed_in(&self) -> Outcome<Session> {
        let session = self.model().session.clone();
        session.ok_or_else(|| "Сначала войдите в аккаунт".into())
    }

    pub async fn profile(&self) -> Outcome<Profile> {
        let session = self.signed_in()?;
        let load = move || {
            let profile = api::profile(&session)?;
            // A profile without its picture is still one.
            let picture = profile
                .image
                .as_deref()
                .and_then(|image| api::picture(image).ok())
                .map(|(kind, content)| data_url(kind, &content));
            Ok(Profile {
                name: profile.name,
                username: profile.username,
                email: profile.email,
                verified: profile.verified,
                picture,
            })
        };
        blocking(load)
            .await?
            .map_err(|error: Error| words::profile(&error))
    }

    /// Sends what is new in the form.
    pub async fn save_profile(self: &Arc<Self>, form: Changes) -> Outcome {
        let session = self.signed_in()?;
        let (name, username) = (
            form.name.trim().to_owned(),
            form.username.trim().trim_start_matches('@').to_owned(),
        );
        if name.is_empty() {
            return Err("Введите имя".into());
        }
        if username.is_empty() {
            return Err("Введите никнейм".into());
        }
        let picture = match form.picture.as_deref() {
            None => None,
            Some("") => Some(None),
            Some(text) => Some(Some(
                BASE64_STANDARD
                    .decode(text)
                    .map_err(|_| "Не удалось прочитать изображение")?,
            )),
        };
        let save = move || {
            let old = api::profile(&session).map_err(|error| words::profile(&error))?;
            let name = Some(name.as_str()).filter(|name| *name != old.name);
            let username = Some(username.as_str()).filter(|name| *name != old.username);
            let renamed = name.is_some() || username.is_some();
            if renamed {
                api::update_profile(&session, name, username)
                    .map_err(|error| words::profile(&error))?;
            }
            if let Some(picture) = picture {
                api::set_picture(&session, picture).map_err(|error| {
                    if renamed {
                        "Имя сохранено. Аватар обновить не удалось.".into()
                    } else {
                        words::profile(&error)
                    }
                })?;
            }
            Ok(())
        };
        let result = blocking(save).await?;
        // The name in the window comes with the session.
        self.model().confirmed = false;
        spawn(self.clone().refresh());
        result
    }

    pub async fn sign_out(self: &Arc<Self>) -> Outcome {
        self.begin()?;
        let session = self.model().session.clone();
        let revoked = match session {
            Some(session) => blocking(move || api::sign_out(&session)).await,
            None => Ok(Ok(())),
        };
        self.forget_account();
        self.finish();
        spawn(self.clone().refresh());
        match revoked? {
            Err(error) if error.status() != 401 => Err(
                "Вы вышли на этом компьютере, но сервер не подтвердил завершение сессии.".into(),
            ),
            _ => Ok(()),
        }
    }

    /// Removes what belongs to the account from the memory and the disk. The traffic by days stays: it is
    /// about this computer and says nothing but how many bytes there were.
    pub(super) fn forget_account(&self) {
        self.save_history();
        Session::forget(&self.vault);
        self.vault.remove(SERVERS);
        let mut model = self.model();
        model.session = None;
        model.confirmed = false;
        model.challenge = None;
        model.account = None;
        model.servers = Servers::default();
        model.history = History::default();
        model.pings.clear();
        drop(model);
        let _ = self.edit(|settings| {
            settings.server = None;
            settings.chain.clear();
            settings.chained = false;
            Ok(())
        });
    }
}

pub fn data_url(kind: &str, content: &[u8]) -> String {
    format!("data:{kind};base64,{}", BASE64_STANDARD.encode(content))
}

// --- Forms that need no state

pub fn check_email(email: &str) -> Outcome<String> {
    let email = email.trim();
    let good = email.split_once('@').is_some_and(|(name, host)| {
        let plain = |text: &str, more: &str| {
            text.chars()
                .all(|c| c.is_ascii_alphanumeric() || more.contains(c))
        };
        !name.is_empty()
            && plain(name, "._%+-")
            && plain(host, ".-")
            && host
                .rsplit_once('.')
                .is_some_and(|(name, zone)| !name.is_empty() && zone.len() >= 2)
    });
    if good {
        Ok(email.into())
    } else {
        Err("Введите адрес почты, например name@example.com".into())
    }
}

fn digits(code: &str) -> Outcome<String> {
    let code: String = code
        .chars()
        .filter(|c| !c.is_whitespace() && *c != '-')
        .collect();
    if code.len() == 6 && code.bytes().all(|b| b.is_ascii_digit()) {
        Ok(code)
    } else {
        Err("Введите 6 цифр из письма".into())
    }
}

fn check_password(password: &str) -> Outcome {
    if (8..=128).contains(&password.chars().count()) {
        Ok(())
    } else {
        Err("Пароль должен быть от 8 до 128 символов".into())
    }
}

/// Mails a code. Returns the seconds until another one may be asked for.
pub async fn request_code(email: String, reset: bool) -> Outcome<u64> {
    let email = check_email(&email)?;
    let request = move || {
        if reset {
            api::request_password_reset(&email)
        } else {
            api::request_sign_up(&email)
        }
    };
    match blocking(request).await? {
        Ok(seconds) => Ok(seconds),
        Err(error) => Err(words::mail(&error)),
    }
}

pub async fn confirm_reset(email: String, code: String, password: Zeroizing<String>) -> Outcome {
    let (email, code) = (check_email(&email)?, digits(&code)?);
    check_password(&password)?;
    blocking(move || api::confirm_password_reset(&email, &code, &password))
        .await?
        .map_err(|error| words::code(&error))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn forms() {
        assert_eq!(check_email(" ann@example.org ").unwrap(), "ann@example.org");
        for bad in [
            "",
            "ann",
            "@example.org",
            "ann@org",
            "ann@example.o",
            "ann@exa mple.org",
            "a@b@c.org",
        ] {
            assert!(check_email(bad).is_err(), "{bad}");
        }
        assert_eq!(digits("123-4 56").unwrap(), "123456");
        assert!(digits("12345").is_err() && digits("12345a").is_err());
        assert!(check_password("1234567").is_err() && check_password("пароль78").is_ok());
    }
}
