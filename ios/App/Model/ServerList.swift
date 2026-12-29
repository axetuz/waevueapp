import Foundation

/// The list of servers: rows, the selection, pings and the state of the last refresh.
/// Positions are rows as the user sees them, the automatic row included; indices are `entries`.
@MainActor
final class ServerList: ObservableObject {
    static let autoFlag = "⚡"

    @Published var entries: [ServerEntry]
    /// Only the public country list, shown without an account: nothing to connect to.
    @Published var preview = false
    /// Servers are being refreshed, or the account they belong to is changing.
    @Published var loading = false
    @Published var error: String?
    @Published private(set) var pings = Pings.all()
    @Published private(set) var pinging = false

    private let vpn: Vpn
    private let toaster: Toaster

    init(vpn: Vpn, toaster: Toaster) {
        self.vpn = vpn
        self.toaster = toaster
        entries = Servers.entries(Servers.rows())
    }

    private var hasAutoRow: Bool { Prefs.bool(Prefs.auto, true) && !entries.isEmpty && !preview }
    var hasChain: Bool { canConnect && Servers.chain.count >= 2 }
    var chainSelected: Bool { hasChain && Prefs.bool("cascadeEnabled", false) }
    private var offset: Int { (hasAutoRow ? 1 : 0) + (hasChain ? 1 : 0) }
    func isChain(_ position: Int) -> Bool { position == 0 && hasChain }

    func flag(for name: String) -> String {
        entries.first { $0.name == name }?.flag ?? "⚠️"
    }

    var diagram: String {
        let flags = Servers.chain.map { flag(for: $0) }
        if flags.count > 5 {
            return [flags[0], "+" + String(flags.count - 2), flags[flags.count - 1]].joined(separator: "  →  ")
        }
        return flags.joined(separator: "  →  ")
    }

    func deleteChain() {
        if chainSelected && vpn.state != .off { vpn.stop() }
        objectWillChange.send()
        Prefs.set(nil, "cascadeEnabled")
        Prefs.set(nil, "cascade")
    }
    var count: Int { entries.count + offset }
    var canConnect: Bool { !preview && !entries.isEmpty }

    /// The server of a row, or nil for the automatic row.
    func entry(at position: Int) -> ServerEntry? {
        let i = position - offset
        return entries.indices.contains(i) ? entries[i] : nil
    }

    private func isAutoRow(_ position: Int) -> Bool { hasAutoRow && position == offset - 1 }

    /// The selected row.
    var position: Int {
        if chainSelected { return 0 }
        if hasAutoRow && Prefs.automatic { return offset - 1 }
        let selected = Prefs.string(Prefs.selected)
        return (entries.firstIndex { $0.name == selected } ?? 0) + offset
    }

    func flag(at position: Int) -> String {
        if isChain(position) { return "🔗" }
        // While connected the title shows the server the tunnel runs (the automatic pick included),
        // so the selected flag must come from the same place.
        if let code = vpn.status.currentCode, code.count == 2, position == self.position, showsRunning {
            return Subscription.flag(code)
        }
        return isAutoRow(position) ? Self.autoFlag : entry(at: position)?.flag ?? "🌐"
    }

    func label(at position: Int) -> String {
        if isChain(position) { return "Мультикаскад" }
        if isAutoRow(position) { return "Автоподключение" }
        return entry(at: position)?.name ?? (loading ? "Загрузка серверов…" : "Нет серверов")
    }

    /// The tunnel runs the selected row: then the title and flag show the server it actually uses
    /// (for the automatic row, the one it picked). Otherwise they show the selection.
    var showsRunning: Bool {
        guard vpn.state == .running, !vpn.switching, let current = vpn.status.current else { return false }
        let position = self.position
        return isChain(position) || isAutoRow(position) || entry(at: position)?.name == current
    }

    // MARK: Selection

    func setAutomatic(_ enabled: Bool) {
        objectWillChange.send()
        Prefs.set(enabled, Prefs.auto)
        Prefs.set(enabled, Prefs.autoChosen)
    }

    /// Selects a row and switches a running tunnel to it. Returns whether the selection changed.
    @discardableResult
    func select(_ position: Int) -> Bool {
        let state = vpn.state
        if state == .stopping || (state == .starting && !vpn.switching) {
            toaster.show("Дождитесь подключения")
            return false
        }
        let auto = isAutoRow(position), server = entry(at: position)?.name
        let chain = isChain(position)
        guard chain || auto || server != nil else { return false }
        let running = !chainSelected && !chain && state == .running && !vpn.switching && isRunning(auto: auto, server: server)
        objectWillChange.send()
        Prefs.set(chain, "cascadeEnabled")
        Prefs.set(auto, Prefs.autoChosen)
        if let server, !auto { Prefs.set(server, Prefs.selected) }
        if state != .off && !running {
            vpn.reconnect { [toaster] switched in
                if !switched { toaster.show("Сервер изменится при следующем подключении") }
            }
        }
        return true
    }

    /// The tunnel already runs this choice: nothing to switch.
    private func isRunning(auto: Bool, server: String?) -> Bool {
        if auto { return Prefs.automatic }
        return !Prefs.automatic && server == Prefs.string(Prefs.selected) && server == vpn.status.current
    }

    /// Forgets everything that belongs to an account.
    func reset() {
        entries = []
        preview = false
        clearPings()
        Prefs.set(nil, Prefs.selected)
        Prefs.set(nil, "cascadeEnabled")
        Prefs.set(nil, "cascade")
    }

    // MARK: Ping

    func clearPings() {
        Pings.clear()
        pings = [:]
    }

    /// Measures every server. While connected the extension measures, as its sockets bypass the tunnel.
    func measureAll() {
        guard !pinging, canConnect, vpn.state == .off || vpn.state == .running else { return }
        pinging = true
        // The demo VPN has no extension: the app measures itself.
        if vpn.state == .running && !Vpn.isDemo {
            vpn.send(TunnelRequest(command: .measure))
            waitForMeasurement(polls: 0)
            return
        }
        let mode = AutoSelect.mode
        DispatchQueue.global(qos: .userInitiated).async {
            AutoSelect.measureAll(Servers.rows(), mode: mode) {
                DispatchQueue.main.async { self.pings = Pings.all() }
            }
            Core.trim()
            DispatchQueue.main.async {
                self.pings = Pings.all()
                self.pinging = false
            }
        }
    }

    private func waitForMeasurement(polls: Int) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
            self.pings = Pings.all()
            // During the first polls the status may not show the measurement yet.
            let more = polls < 2 || (self.vpn.status.measuring && polls < 60)
            if more && self.vpn.state == .running {
                self.waitForMeasurement(polls: polls + 1)
            } else {
                self.pinging = false
            }
        }
    }
}
