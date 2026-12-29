import Foundation

/// The VPN of a build without the tunnel extension (`scripts/ios.sh device --no-vpn`, for a free Apple ID).
/// Nothing is connected: it goes through the same states with the selected server, a made-up exit
/// address and growing traffic, so every screen, the Live Activity and the server switch can be checked.
@MainActor
final class DemoVpn: Vpn {
    private var ticker: Timer?
    private var pending: DispatchWorkItem?
    private var value = TunnelStatus()

    override func load() async { readProtection() }

    override func start() async {
        error = nil
        value = TunnelStatus(state: .starting)
        present(.starting, value)
        later(1.2) { [weak self] in self?.connected() }
    }

    override func stop() {
        ticker?.invalidate()
        ticker = nil
        value.state = .stopping
        present(.stopping, value)
        later(0.6) { [weak self] in self?.present(.off, TunnelStatus()) }
    }

    override func reconnect(_ done: @escaping (Bool) -> Void) {
        guard state != .off else { done(false); return }
        value.switching = true
        present(.starting, value)
        done(true)
        later(1.0) { [weak self] in
            guard let self else { return }
            self.pickServer()
            self.value.switching = false
            self.present(.running, self.value)
        }
    }

    override func send(_ request: TunnelRequest, reply: ((Data?) -> Void)? = nil) {
        reply?(request.command == .status && state != .off ? try? JSONEncoder().encode(value) : nil)
    }

    // MARK: Imitation

    private func connected() {
        pickServer()
        value.state = .running
        value.error = "Demo"
        present(.running, value)
        ticker?.invalidate()
        ticker = Timer.scheduledTimer(withTimeInterval: 1.5, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.tick() }
        }
    }

    private func tick() {
        guard value.state == .running, !value.switching else { return }
        value.down += Int64.random(in: 20_000...900_000)
        value.up += Int64.random(in: 4_000...120_000)
        value.ping = max(20, value.ping + Int.random(in: -6...6))
        present(.running, value)
    }

    /// The server the extension would take: the fastest one in automatic mode, else the selected one.
    private func pickServer() {
        let rows = Servers.rows()
        guard rows.count > 0 else {
            value.current = "Demo"
            value.currentCode = nil
            return
        }
        var index = Servers.selected(rows)
        if Prefs.bool("cascadeEnabled", false), let exit = Servers.chain.last,
           let i = (0..<rows.count).first(where: { rows.obj($0)?.text("name") == exit }) {
            index = i
        } else if Prefs.automatic {
            let pings = Pings.all()
            let times = (0..<rows.count).map { i -> Int in
                let ms = pings[rows.obj(i)?.text("name") ?? ""] ?? 0
                return ms > 0 ? ms : Int.max
            }
            index = times.indices.min { times[$0] < times[$1] } ?? 0
        }
        let row = rows.obj(index)
        let code = row?.text("code") ?? ""
        value.current = row?.text("name")
        value.currentCode = code.count == 2 ? code.uppercased() : nil
        value.exitCountry = value.currentCode
        value.exitIp = "203.0.113.\(Int.random(in: 2...254))"
        value.ping = Int.random(in: 28...140)
    }

    /// One pending step at a time: a new command replaces the previous one.
    private func later(_ seconds: Double, _ work: @escaping () -> Void) {
        pending?.cancel()
        let item = DispatchWorkItem(block: work)
        pending = item
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds, execute: item)
    }
}
