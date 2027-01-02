//! What went wrong, in words for the user.

use waevue_core::{Failure, api::Error, subscription::Problem};

/// While the servers were being refreshed.
pub fn refresh(error: &Error) -> String {
    let text = match error {
        Error::Challenge => {
            "Сервер подписки не пропускает клиент Waevue: его защита просит проверку браузера. На сервере нужно разрешить User-Agent «Waevue/»."
        }
        Error::Device { missing: true } => "Подписка не приняла идентификатор устройства",
        Error::Device { missing: false } => "Достигнут лимит устройств подписки",
        Error::Factor(_) => "Войдите снова",
        Error::Http(failure) => return network(failure),
        Error::Status { status, code } => match (*status, code.as_str()) {
            (401 | 403 | 404 | 410, "DOWNLOAD") => "Ссылка подписки недоступна",
            (429, "DOWNLOAD") => "Сервер подписки ограничил запросы. Повторите позже.",
            (status, "DOWNLOAD") => {
                return format!("Сервер подписки ответил ошибкой {status}. Повторите попытку.");
            }
            (401, _) => "Сессия истекла. Войдите снова.",
            (403, _) => "Доступ к подписке закрыт",
            (404, _) => "Активная подписка не найдена",
            (409, _) => "Нет доступных стран",
            (410, _) => "Подписка неактивна",
            (422, _) => "Ядро не приняло ни одного сервера подписки",
            _ => "Сервис Waevue недоступен",
        },
    };
    text.into()
}

fn network(failure: &Failure) -> String {
    match failure {
        Failure::Offline => "Нет подключения к интернету",
        Failure::NoHost => "Адрес сервера не найден (DNS)",
        Failure::Timeout => "Сервер не ответил вовремя. Повторите попытку.",
        Failure::Refused => "Сервер не принимает соединения",
        Failure::Tls => "Не удалось установить защищённое соединение с сервером",
        Failure::Invalid => "Сервер прислал неверный ответ",
        Failure::Other(text) => return format!("Ошибка сети: {text}"),
    }
    .into()
}

pub fn problem(problem: Problem) -> &'static str {
    match problem {
        Problem::Placeholder => "Подписка вернула заглушку. Проверьте серверы в кабинете.",
        Problem::NoProfiles => "В подписке нет профилей Xray",
        Problem::NoMatch => "Флаги серверов не совпадают с разрешёнными странами",
    }
}

pub fn profile(error: &Error) -> String {
    match error {
        Error::Http(failure) => network(failure),
        error => match error.status() {
            401 => "Сессия истекла. Войдите снова.",
            409 => "Никнейм занят",
            429 => "Слишком много попыток. Попробуйте позже.",
            400..500 => "Сервер не принял данные. Проверьте имя, никнейм и изображение.",
            _ => "Сервис Waevue недоступен. Повторите попытку позже.",
        }
        .into(),
    }
}

pub fn sign_in(error: &Error) -> String {
    match error.status() {
        400 | 401 => "Проверьте логин и пароль",
        403 => "Аккаунт заблокирован",
        429 => "Слишком много попыток. Попробуйте позже.",
        _ => "Войти не удалось. Проверьте соединение и повторите попытку.",
    }
    .into()
}

/// The text and whether the sign-in has to begin again.
pub fn factor(error: &Error) -> (String, bool) {
    let (text, over) = match (error.status(), error.code()) {
        (429, _) => ("Лимит попыток. Попробуйте через 15 минут.", true),
        (_, "TOO_MANY_ATTEMPTS") => ("Попытки исчерпаны. Войдите снова.", true),
        (403, _) => ("Аккаунт заблокирован", true),
        (_, "CHALLENGE_EXPIRED" | "USER_NOT_FOUND") => {
            ("Подтверждение истекло. Войдите снова.", true)
        }
        (_, "INVALID_CODE") => ("Неверный код. Попробуйте ещё раз.", false),
        _ => ("Не удалось проверить код. Повторите попытку.", false),
    };
    (text.into(), over)
}

/// A code could not be mailed.
pub fn mail(error: &Error) -> String {
    match (error.status(), error.code()) {
        (429, _) => "Код уже запрашивали недавно. Введите его или повторите позже: не чаще раза в минуту и 5 раз в час.",
        (_, "INVALID_EMAIL") => "Проверьте почту",
        (409, _) => TAKEN,
        (_, code) if code.starts_with("USER_ALREADY_EXISTS") => TAKEN,
        _ => "Не удалось отправить код. Проверьте соединение и повторите попытку.",
    }
    .into()
}

const TAKEN: &str = "Эта почта уже используется. Войдите или сбросьте пароль.";

/// The account could not be made, or its password could not be changed.
pub fn code(error: &Error) -> String {
    if let Error::Http(_) = error {
        return "Нет ответа от сервера. Проверьте соединение и повторите попытку.".into();
    }
    match (error.status(), error.code()) {
        (429, _) | (_, "TOO_MANY_ATTEMPTS") => "Слишком много попыток. Запросите новый код.",
        (_, "INVALID_CODE") => "Код неверный или устарел. Проверьте его или запросите новый.",
        (_, "PASSWORD_TOO_SHORT" | "PASSWORD_TOO_LONG") => {
            "Пароль должен быть от 8 до 128 символов"
        }
        (_, "INVALID_PASSWORD") => "Сервер не принял этот пароль. Придумайте другой.",
        (409, code) if code.contains("USERNAME") => "Этот никнейм занят",
        (_, code) if code.contains("USERNAME") => {
            "Сервер не принял этот никнейм. Придумайте другой."
        }
        (_, code) if code.contains("REFER") => {
            "Код приглашения не подходит. Проверьте его или оставьте поле пустым."
        }
        (_, code) if code.contains("EMAIL") || code.starts_with("USER_ALREADY_EXISTS") => TAKEN,
        (409, _) => "Почта или никнейм уже заняты",
        (400..500, _) => "Сервер не принял данные. Проверьте код и пароль.",
        _ => "Сервис Waevue недоступен. Повторите попытку позже.",
    }
    .into()
}
