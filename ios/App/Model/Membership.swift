import Foundation

/// What the signed-in account has: profile, plan, traffic and the device registered for its subscription.
@MainActor
final class Membership: ObservableObject {
    @Published private(set) var dashboard: Dashboard?
    @Published private(set) var usage: String?
    @Published private(set) var usedBytes: Int64 = -1
    @Published private(set) var limitBytes: Int64 = -1
    @Published var device: SubscriptionDevice?
    /// The subscription refused to answer without a device id.
    @Published var registrationRequired = false

    /// Session traffic already included in `usedBytes`.
    private var usageBase: Int64 = 0
    private let vpn: Vpn

    init(vpn: Vpn) { self.vpn = vpn }

    // MARK: Traffic

    /// Spent subscription traffic, including what this session added since the last update.
    var spent: Int64 {
        guard usedBytes >= 0 else { return -1 }
        let traffic = vpn.traffic
        return usedBytes + max(0, traffic.down + traffic.up - usageBase)
    }

    func setUsage(used: Int64, limit: Int64) {
        let traffic = vpn.traffic
        usageBase = traffic.down + traffic.up
        usedBytes = used
        limitBytes = limit
        usage = used < 0 ? nil : "Трафик: " + Bytes.format(used)
            + (limit > 0 ? " из " + Bytes.format(limit) : limit == 0 ? " · Безлимит" : "")
    }

    func clearUsage() {
        usage = nil
        usedBytes = -1
        limitBytes = -1
    }

    /// Signed out.
    func reset() {
        dashboard = nil
        device = nil
        registrationRequired = false
        clearUsage()
        Prefs.set(nil, SubscriptionDevice.key)
        Prefs.set(nil, TrafficHistory.ownerKey)
    }

    // MARK: Dashboard

    func reloadDashboard() {
        Backend.queue.async {
            guard let session = try? WaevueApi.read(), let data = try? Backend.api.appData(session) else { return }
            self.loadDashboard(session, data: data)
        }
    }

    /// Shows the profile at once, then fills in the avatar, the balance and the plan name as they arrive.
    nonisolated func loadDashboard(_ session: WaevueApi.Session, data: NSDictionary) {
        guard let next = try? Dashboard(data) else { return }
        Prefs.set(next.history, TrafficHistory.ownerKey)
        DispatchQueue.main.async {
            if let previous = self.dashboard, previous.history == next.history, previous.picture == next.picture {
                next.avatar = previous.avatar
            }
            self.dashboard = next
            DispatchQueue.global(qos: .utility).async { self.complete(next, session) }
        }
    }

    nonisolated private func complete(_ dashboard: Dashboard, _ session: WaevueApi.Session) {
        func apply(_ change: @escaping () -> Void) {
            DispatchQueue.main.async {
                self.objectWillChange.send()
                change()
            }
        }
        if dashboard.avatar == nil && !dashboard.picture.isEmpty,
           let data = try? WaevueApi.picture(dashboard.picture), let image = try? Avatar.crop(data) {
            apply { dashboard.avatar = image }
        }
        if dashboard.balance == "-", let balance = try? Backend.api.balance(session) {
            apply { dashboard.balance = balance }
        }
        if !dashboard.key.isEmpty, let plan = try? Backend.api.planName(session, key: dashboard.key) {
            apply { dashboard.plan = plan }
        }
    }
}
