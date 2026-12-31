import Foundation

/// The account session: password, second factor, a new account and sign-out.
@MainActor
final class SignIn: ObservableObject {
    /// Name of the signed-in account, nil without one.
    @Published private(set) var account: String?
    /// The server asks for the second factor.
    @Published private(set) var challenge: WaevueApi.Challenge?
    /// A sign-in or sign-out request is running.
    @Published private(set) var authenticating = false
    @Published private(set) var message: String?

    /// Called on the backend queue with a session that has just been stored.
    var onSignedIn: (WaevueApi.Session) -> Void = { _ in }
    /// Called when the session has ended and its data is gone.
    var onSignedOut: () -> Void = {}

    private let vpn: Vpn, servers: ServerList, membership: Membership
    private var expiry: Timer?

    init(vpn: Vpn, servers: ServerList, membership: Membership) {
        self.vpn = vpn
        self.servers = servers
        self.membership = membership
        if WaevueApi.exists() { account = Self.unverified }
    }

    private static let unverified = "Сессия не подтверждена"

    // MARK: Account name

    func renamed(_ label: String) {
        if account != nil { account = label }
    }

    /// A stored session exists but the server has not confirmed it yet.
    func pending() {
        if account == nil { account = Self.unverified }
    }

    /// The server confirmed the stored session.
    func confirmed(_ label: String) { account = label }

    // MARK: Sign-in

    func login(_ login: String, password: String) {
        authenticate({ try Backend.api.signIn(login: login, password: password) }) { error in
            if let error { self.message = Self.passwordFailure(error) }
        }
    }

    func confirm(method: String, code: String) {
        guard challenge != nil else { return }
        authenticate({ try Backend.api.verifyCode(method: method, code: code) }) { error in
            if let error { self.codeFailed(error) }
        }
    }

    /// Creates the account with the code from the mail and signs it in. Returns false when the app is busy
    /// and nothing was sent. Otherwise `done` is called on the main thread: with nil when the account exists,
    /// just before the screens learn about it, or with what went wrong.
    func register(email: String, code: String, username: String, password: String, referredBy: String,
                  done: @escaping (Error?) -> Void) -> Bool {
        authenticate({
            try Backend.api.confirmSignUp(email: email, code: code, username: username, password: password, referredBy: referredBy)
        }, done: done)
    }

    private struct StoreFailure: Error {}

    @discardableResult
    private func authenticate(_ request: @escaping () throws -> WaevueApi.Session, done: @escaping (Error?) -> Void) -> Bool {
        guard !servers.loading, vpn.state == .off, account == nil else { return false }
        begin()
        let onSignedIn = self.onSignedIn
        Backend.queue.async {
            do {
                let session = try request()
                // The server has accepted the code and spent the challenge: a failure from here on is local.
                do {
                    try Backend.clearAccountFiles()
                    try session.store()
                } catch {
                    throw StoreFailure()
                }
                DispatchQueue.main.async {
                    self.clearChallenge()
                    self.servers.reset()
                    self.membership.clearUsage()
                    done(nil)
                    self.account = session.label
                    self.authenticating = false
                }
                onSignedIn(session)
            } catch let next as WaevueApi.Challenge {
                DispatchQueue.main.async {
                    self.finish(nil)
                    self.challenge = next
                    self.expire(after: next.deadline.timeIntervalSinceNow)
                }
            } catch is StoreFailure {
                DispatchQueue.main.async {
                    self.clearChallenge()
                    self.finish(Self.storeFailure(Keychain.lastStatus))
                    done(nil)
                }
            } catch {
                DispatchQueue.main.async {
                    self.finish(nil)
                    done(error)
                }
            }
        }
        return true
    }

    private func begin() {
        servers.loading = true
        servers.error = nil
        authenticating = true
        message = nil
    }

    private func finish(_ text: String?) {
        servers.loading = false
        authenticating = false
        message = text
    }

    // MARK: Second factor

    func cancelFactor(_ text: String?) {
        guard challenge != nil, !authenticating else { return }
        clearChallenge()
        message = text
        Backend.queue.async { Backend.api.cancelChallenge() }
    }

    private func clearChallenge() {
        expiry?.invalidate()
        challenge = nil
    }

    private func expire(after seconds: TimeInterval) {
        expiry?.invalidate()
        expiry = Timer.scheduledTimer(withTimeInterval: max(0, seconds), repeats: false) { [weak self] _ in
            Task { @MainActor in self?.expireFactor() }
        }
    }

    private func expireFactor() {
        guard challenge != nil else { return }
        // A code is being checked: let the server answer first.
        if authenticating { expire(after: 1) } else { cancelFactor("Время подтверждения истекло. Войдите снова.") }
    }

    private func codeFailed(_ error: Error) {
        let failure = error as? WaevueApi.Failure
        let status = failure?.status ?? 0, code = failure?.code ?? ""
        if status == 429 {
            cancelFactor("Лимит попыток. Попробуйте через 15 минут.")
        } else if code == "TOO_MANY_ATTEMPTS" {
            cancelFactor("Попытки исчерпаны. Войдите снова.")
        } else if status == 403 {
            cancelFactor("Аккаунт заблокирован.")
        } else if code == "CHALLENGE_EXPIRED" || code == "USER_NOT_FOUND" || error is Json.Invalid {
            cancelFactor("Подтверждение истекло. Войдите снова.")
        } else {
            message = code == "INVALID_CODE" ? "Неверный код. Попробуйте ещё раз." : "Не удалось проверить код. Повторите попытку."
        }
    }

    // MARK: Messages

    private static func passwordFailure(_ error: Error) -> String {
        switch (error as? WaevueApi.Failure)?.status {
        case 400, 401: return "Проверьте логин и пароль"
        case 429: return "Слишком много попыток. Попробуйте позже"
        case 403: return "Аккаунт заблокирован"
        default: return "Войти не удалось. Проверьте соединение и повторите попытку"
        }
    }

    private static func storeFailure(_ status: OSStatus) -> String {
        status == errSecMissingEntitlement
            ? "Вход подтверждён, но у сборки нет доступа к связке ключей (\(status)): приложение собрано без подписи. Пересоберите его через scripts/ios.sh или Xcode."
            : "Вход подтверждён, но iOS не дал сохранить сессию в связке ключей (\(status)). Войдите снова."
    }

    // MARK: Sign-out

    func logout() {
        guard !servers.loading, vpn.state == .off else { return }
        begin()
        Backend.queue.async {
            var revoked = false
            do {
                if let session = try WaevueApi.read() { try Backend.api.signOut(session) }
                revoked = true
            } catch let e as WaevueApi.Failure {
                revoked = e.status == 401
            } catch {}
            self.end(reason: revoked ? nil : "Вы вышли на устройстве. Сервер не подтвердил завершение сессии.")
        }
    }

    /// Forgets the session on the device. Runs on the backend queue.
    nonisolated func end(reason: String?) {
        let cleared = (try? Backend.clearAccountFiles()) != nil
        DispatchQueue.main.async {
            guard cleared else {
                self.finish("Не удалось очистить данные сессии")
                return
            }
            self.account = nil
            self.servers.reset()
            self.membership.reset()
            self.finish(reason)
            self.onSignedOut()
        }
    }
}
