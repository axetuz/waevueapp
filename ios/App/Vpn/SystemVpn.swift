import Foundation
import NetworkExtension

/// The real VPN: the system profile and the packet tunnel extension behind it.
@MainActor
final class SystemVpn: Vpn {
    private var manager: NETunnelProviderManager?
    private var observer: NSObjectProtocol?
    private var poll: Timer?
    /// The app asked for another server and the extension has not reported the switch yet: it replies
    /// before it marks itself switching, so without this the old server would show for up to a poll.
    private var requested = false {
        willSet { if newValue != requested { objectWillChange.send() } }
    }
    private var requestTimeout: DispatchWorkItem?

    private var session: NETunnelProviderSession? { manager?.connection as? NETunnelProviderSession }

    override init() {
        super.init()
        observer = NotificationCenter.default.addObserver(forName: .NEVPNStatusDidChange, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.systemChanged() }
        }
        Task { await load() }
    }

    override var switching: Bool {
        requested || status.switching || manager?.connection.status == .reasserting
    }

    // MARK: Profile

    override func load() async {
        let managers = (try? await NETunnelProviderManager.loadAllFromPreferences()) ?? []
        manager = managers.first { ($0.protocolConfiguration as? NETunnelProviderProtocol)?.providerBundleIdentifier == Shared.tunnelBundle }
        readProtection()
        systemChanged()
    }

    /// Creates or updates the profile. The first save shows the system permission prompt.
    private func prepared() async throws -> NETunnelProviderManager {
        let target = manager ?? NETunnelProviderManager()
        let proto = (target.protocolConfiguration as? NETunnelProviderProtocol) ?? NETunnelProviderProtocol()
        proto.providerBundleIdentifier = Shared.tunnelBundle
        proto.serverAddress = "Waevue"
        proto.includeAllNetworks = lockdown
        proto.excludeLocalNetworks = true
        target.protocolConfiguration = proto
        target.localizedDescription = "Waevue"
        target.isEnabled = true
        target.onDemandRules = rules.system
        target.isOnDemandEnabled = onDemand
        try await target.saveToPreferences()
        try await target.loadFromPreferences()
        manager = target
        return target
    }

    override func applyProtection() async {
        guard let manager else { return }
        // Keep on-demand paused while disconnected: turning it on would start the tunnel right away.
        let running = manager.connection.status != .disconnected && manager.connection.status != .invalid
        if running { _ = try? await prepared() } else {
            (manager.protocolConfiguration as? NETunnelProviderProtocol)?.includeAllNetworks = lockdown
            manager.onDemandRules = rules.system
            // A rule may have turned the VPN off and still wait for another network.
            if !onDemand { manager.isOnDemandEnabled = false }
            try? await manager.saveToPreferences()
        }
    }

    // MARK: Connection

    override func start() async {
        error = nil
        do {
            let target = try await prepared()
            try target.connection.startVPNTunnel()
        } catch {
            self.error = (error as NSError).domain == NEVPNErrorDomain && (error as NSError).code == NEVPNError.configurationReadWriteFailed.rawValue
                ? "iOS не разрешил добавить VPN" : "Не удалось создать VPN. Проверьте доступ и профиль."
        }
        systemChanged()
    }

    override func stop() {
        // With on-demand the system would start the tunnel again at once.
        if let manager, manager.isOnDemandEnabled {
            manager.isOnDemandEnabled = false
            manager.saveToPreferences { _ in }
        }
        manager?.connection.stopVPNTunnel()
    }

    override func reconnect(_ done: @escaping (Bool) -> Void) {
        guard state != .off else { done(false); return }
        requested = true
        requestTimeout?.cancel()
        let timeout = DispatchWorkItem { [weak self] in self?.clearRequest() }
        requestTimeout = timeout
        DispatchQueue.main.asyncAfter(deadline: .now() + 5, execute: timeout)
        send(TunnelRequest(command: .reconnect)) { [weak self] data in
            let switched = data.map { String(decoding: $0, as: UTF8.self) == "1" } ?? false
            if switched { self?.refresh() } else { self?.clearRequest() }
            done(switched)
        }
    }

    private func clearRequest() {
        requested = false
        requestTimeout?.cancel()
        requestTimeout = nil
    }

    // MARK: Status

    private func systemChanged() {
        let previous = state
        let next: TunnelState
        switch manager?.connection.status ?? .invalid {
        case .connecting, .reasserting: next = .starting
        case .connected: next = status.state == .blocked ? .blocked : .running
        case .disconnecting: next = .stopping
        default: next = .off
        }
        if next == .off {
            clearRequest()
            poll?.invalidate()
            poll = nil
            present(.off, TunnelStatus())
            if previous != .off { readDisconnectError() }
            return
        }
        var current = status
        (current.down, current.up) = (meter.reading.down, meter.reading.up)
        present(next, current)
        if poll == nil {
            poll = Timer.scheduledTimer(withTimeInterval: 1.5, repeats: true) { [weak self] _ in
                Task { @MainActor in self?.refresh() }
            }
            refresh()
        }
    }

    private func readDisconnectError() {
        manager?.connection.fetchLastDisconnectError { [weak self] failure in
            guard let failure else { return }
            Task { @MainActor in
                let text = (failure as NSError).localizedDescription
                self?.error = text.isEmpty ? "VPN отключён" : text
            }
        }
    }

    /// Traffic, exit details and the switching state from the extension.
    private func refresh() {
        send(TunnelRequest(command: .status)) { [weak self] data in
            guard let self, let data, let next = try? JSONDecoder().decode(TunnelStatus.self, from: data) else { return }
            if next.switching { self.clearRequest() }
            var state = self.state
            // A late reply must not bring a finished session back.
            guard state != .off else { return }
            if self.manager?.connection.status == .connected {
                state = next.switching ? .starting : next.state == .blocked ? .blocked : .running
            }
            self.present(state, next)
        }
    }

    override func send(_ request: TunnelRequest, reply: ((Data?) -> Void)? = nil) {
        guard let session, session.status != .invalid, session.status != .disconnected,
              let data = try? JSONEncoder().encode(request) else {
            reply?(nil)
            return
        }
        do {
            try session.sendProviderMessage(data) { response in
                Task { @MainActor in reply?(response) }
            }
        } catch {
            reply?(nil)
        }
    }
}
