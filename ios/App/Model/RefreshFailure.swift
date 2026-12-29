import Foundation

/// The cause of a failed refresh in words, so that "try again" is not all the user sees.
enum RefreshFailure {
    static func message(_ failure: WaevueApi.Failure) -> String {
        switch (failure.status, failure.code) {
        case (424, _): return "Подписка вернула заглушку. Проверьте серверы в кабинете."
        case (_, "NO_MATCH"): return "Флаги серверов не совпадают с разрешёнными странами"
        case (_, "NO_PROFILES"): return "В подписке нет профилей Xray"
        case (422, _): return "Страны совпали, но Xray отклонил конфигурации"
        case (409, _): return "Нет доступных стран"
        case (404, _): return "Подписка не найдена"
        case (410, _): return "Подписка неактивна"
        case (403, _): return "Доступ к подписке закрыт"
        default: return "Сервис Waevue недоступен"
        }
    }

    /// The subscription server answered with an error status.
    static func message(status: Int) -> String {
        switch status {
        case 401, 403, 404, 410: return "Ссылка подписки недоступна"
        case 429: return "Сервер подписки ограничил запросы (429). Повторите позже."
        default: return "Сервер подписки ответил ошибкой \(status). Повторите попытку."
        }
    }

    static let challenge = "Сервер подписки не пропускает клиент Waevue: его защита просит проверку браузера. На сервере нужно разрешить User-Agent «Waevue/»."

    static func message(_ error: Error) -> String {
        if let url = error as? URLError { return network(url) }
        if error is Vault.KeychainFailure {
            return "iOS не дал прочитать связку ключей (\(Keychain.lastStatus)). Разблокируйте телефон и повторите."
        }
        if error is Vault.Failure { return "Не удалось сохранить серверы на устройстве" }
        if error is Http.Failure { return "Сервер подписки прислал неверный ответ" }
        let ns = error as NSError
        return "Не удалось обновить подписку (\(ns.domain) \(ns.code)). Повторите попытку."
    }

    private static func network(_ error: URLError) -> String {
        switch error.code {
        case .notConnectedToInternet, .networkConnectionLost, .dataNotAllowed:
            return "Нет подключения к интернету"
        case .timedOut:
            return "Сервер подписки не ответил вовремя. Повторите попытку."
        case .cannotFindHost, .dnsLookupFailed:
            return "Адрес сервера подписки не найден (DNS)"
        case .cannotConnectToHost:
            return "Сервер подписки не принимает соединения"
        case .secureConnectionFailed, .serverCertificateUntrusted, .serverCertificateHasBadDate,
             .serverCertificateNotYetValid, .serverCertificateHasUnknownRoot, .clientCertificateRejected:
            return "Не удалось установить защищённое соединение с сервером подписки"
        default:
            return "Ошибка сети при загрузке подписки (\(error.code.rawValue))"
        }
    }
}
