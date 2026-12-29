import Foundation

/// Downloads the servers: the subscription of the account, or the public country list without one.
/// Only the backend queue sees the subscription URL and full profiles.
@MainActor
final class ServerRefresher {
    static let intervals = ["Только вручную", "Каждые 15 минут", "Каждый час", "Каждые 6 часов"]
    private static let periods: [TimeInterval] = [0, 900, 3600, 21600]
    /// The chosen row of `intervals`.
    nonisolated static var interval: Int { max(0, min(3, Prefs.int(Prefs.update, 1))) }

    private let vpn: Vpn, servers: ServerList, signIn: SignIn, membership: Membership
    private var lastFetch: Date?

    init(vpn: Vpn, servers: ServerList, signIn: SignIn, membership: Membership) {
        self.vpn = vpn
        self.servers = servers
        self.signIn = signIn
        self.membership = membership
    }

    /// While connected the download goes through the tunnel; the new list applies to the next
    /// connection or server switch.
    func refresh(force: Bool) {
        guard !servers.loading, signIn.challenge == nil, vpn.settled, force || isDue else { return }
        servers.loading = true
        servers.error = nil
        membership.registrationRequired = false
        Backend.queue.async {
            if WaevueApi.exists() { self.loadAccount(nil) } else { self.loadCountries() }
        }
    }

    private var isDue: Bool {
        guard let lastFetch else { return true }
        let period = Self.periods[Self.interval]
        return period > 0 && Date().timeIntervalSince(lastFetch) >= period
    }

    private func finish(_ error: String?) {
        servers.error = error
        servers.loading = false
    }

    // MARK: Without an account

    nonisolated private func loadCountries() {
        let list = (try? Backend.api.countries()).map { Servers.entries($0) }
        DispatchQueue.main.async {
            guard let list else { return self.finish("Не удалось обновить серверы") }
            self.servers.entries = list
            self.servers.preview = true
            self.lastFetch = Date()
            self.finish(nil)
        }
    }

    // MARK: With an account

    /// Loads the subscription. `signedIn` is a session just received from the server; nil means the
    /// stored one, which the server confirms first. Runs on the backend queue.
    nonisolated func loadAccount(_ signedIn: WaevueApi.Session?) {
        var device: SubscriptionDevice?
        do {
            let session = try signedIn ?? confirmStoredSession()
            let data = try Backend.api.appData(session)
            membership.loadDashboard(session, data: data)
            let profile = try Backend.api.subscription(session, data: data)
            let current = try SubscriptionDevice(source: profile.url, account: session.id)
            device = current
            let cache = SubscriptionCache(source: profile.url)
            showCached(cache.entries(permitted: profile.countries), profile, current)

            if profile.countries.count == 0 { throw WaevueApi.Failure(status: 409, code: "NO_COUNTRIES") }
            let text = try WaevueApi.download(profile.url, hwid: current.header())
            let rows = try cache.update(text, permitted: profile.countries)
            let entries = Servers.entries(rows)
            DispatchQueue.main.async {
                self.servers.entries = entries
                self.lastFetch = Date()
                self.finish(nil)
            }
        } catch {
            failed(error, device)
        }
    }

    nonisolated private func confirmStoredSession() throws -> WaevueApi.Session {
        DispatchQueue.main.async { self.signIn.pending() }
        guard let saved = try WaevueApi.read() else { throw WaevueApi.Failure(status: 401) }
        let session = try Backend.api.verify(saved)
        DispatchQueue.main.async { self.signIn.confirmed(session.label) }
        return session
    }

    /// The servers checked last time are shown while the subscription downloads.
    nonisolated private func showCached(_ entries: [ServerEntry], _ profile: WaevueApi.Profile, _ device: SubscriptionDevice) {
        DispatchQueue.main.async {
            self.membership.device = device
            self.membership.setUsage(used: profile.used, limit: profile.limit)
            self.lastFetch = nil
            self.servers.entries = entries
        }
    }

    // MARK: Failures

    nonisolated private func failed(_ error: Error, _ device: SubscriptionDevice?) {
        switch error {
        case let refused as SubscriptionDevice.Refused:
            deviceRefused(refused, allowed: device?.allowed ?? false)
        case let failure as WaevueApi.Failure where failure.status == 401:
            signIn.end(reason: "Сессия истекла. Войдите снова.")
        case let failure as WaevueApi.Failure:
            accountFailed(failure)
        case is Http.Challenge:
            // Keep the servers checked last time: the subscription itself has not changed.
            DispatchQueue.main.async { self.finish(RefreshFailure.challenge) }
        case let failure as Http.StatusError:
            let revoked = [401, 403, 404, 410].contains(failure.status)
            if revoked { dropServers() }
            DispatchQueue.main.async { self.finish(RefreshFailure.message(status: failure.status)) }
        default:
            let message = RefreshFailure.message(error)
            DispatchQueue.main.async { self.finish(message) }
        }
    }

    nonisolated private func deviceRefused(_ refused: SubscriptionDevice.Refused, allowed: Bool) {
        dropServers()
        let needs = refused.missing && !allowed
        DispatchQueue.main.async {
            self.membership.registrationRequired = needs
            self.finish(needs ? "Подписке нужен идентификатор устройства"
                        : refused.missing ? "Идентификатор устройства не принят" : "Достигнут лимит устройств")
        }
    }

    nonisolated private func accountFailed(_ failure: WaevueApi.Failure) {
        let denied = [403, 404, 409, 410, 422, 424].contains(failure.status)
        if denied { dropServers() }
        DispatchQueue.main.async {
            self.lastFetch = nil
            if denied && failure.status != 409 { self.membership.clearUsage() }
            self.finish(RefreshFailure.message(failure))
        }
    }

    /// The account may no longer use these servers: remove them from the device and the list.
    nonisolated private func dropServers() {
        Vault.remove(Vault.account)
        DispatchQueue.main.async {
            self.servers.entries = []
            self.lastFetch = nil
        }
    }

    func forgetLastFetch() { lastFetch = nil }
}
