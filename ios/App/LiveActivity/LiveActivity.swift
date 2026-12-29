import ActivityKit
import Foundation

/// Keeps the Live Activity in step with the VPN session.
/// iOS lets only the app change it: while the app is in the background the timer keeps
/// running on its own, and traffic catches up when the app is opened again.
@MainActor
final class LiveActivity {
    static let shared = LiveActivity()
    private static let sinceKey = "connectedSince"
    private var lastPush = Date.distantPast
    private var lastPhase: String?
    private var ended = false
    /// ActivityPresenter; typed AnyObject because it needs iOS 16.1.
    private var presenter: AnyObject?

    static var enabled: Bool { Prefs.bool(ActivityPrefs.enabled, true) }

    /// Whether iOS allows Live Activities for the app at all (Settings → Waevue → Live Activities).
    static var allowed: Bool {
        guard #available(iOS 16.1, *) else { return false }
        return ActivityAuthorizationInfo().areActivitiesEnabled
    }

    func sync(_ vpn: Vpn, force: Bool = false) {
        guard #available(iOS 16.1, *) else { return }
        let active = vpn.state != .off && vpn.state != .stopping
        if !active { Prefs.set(nil, Self.sinceKey) }
        guard active, Self.enabled else {
            // Once is enough; force looks again for one left by a previous launch.
            if !ended || force { service().send(.end) }
            ended = true
            lastPhase = nil
            return
        }
        ended = false
        let phase = Self.phase(vpn)
        // Phase changes go out at once, counters at most every 5 seconds.
        guard force || lastPhase != phase.rawValue || Date().timeIntervalSince(lastPush) >= 5 else { return }
        lastPush = Date()
        lastPhase = phase.rawValue
        service().send(.show(content(vpn, phase)))
    }

    @available(iOS 16.1, *)
    private func service() -> ActivityPresenter {
        if let ready = presenter as? ActivityPresenter { return ready }
        let created = ActivityPresenter()
        presenter = created
        return created
    }

    @available(iOS 16.1, *)
    private static func phase(_ vpn: Vpn) -> ConnectionActivityAttributes.ContentState.Phase {
        if vpn.switching { return .switching }
        switch vpn.state {
        case .blocked: return .blocked
        case .running: return .connected
        default: return .connecting
        }
    }

    @available(iOS 16.1, *)
    private func content(_ vpn: Vpn, _ phase: ConnectionActivityAttributes.ContentState.Phase) -> ConnectionActivityAttributes.ContentState {
        var since = Prefs.d.object(forKey: Self.sinceKey) as? Date
        if phase == .connected && since == nil {
            since = Date()
            Prefs.set(since, Self.sinceKey)
        }
        let status = vpn.status, traffic = vpn.traffic
        let code = status.currentCode ?? ""
        return .init(phase: phase,
                     server: status.current ?? "Waevue",
                     flag: code.count == 2 ? Subscription.flag(code) : "🌐",
                     since: since ?? Date(),
                     down: traffic.down, up: traffic.up, ping: status.ping,
                     showServer: Prefs.bool(ActivityPrefs.server, true),
                     showTraffic: Prefs.bool(ActivityPrefs.traffic, true),
                     showTimer: Prefs.bool(ActivityPrefs.timer, true),
                     showPing: Prefs.bool(ActivityPrefs.ping, false))
    }
}
