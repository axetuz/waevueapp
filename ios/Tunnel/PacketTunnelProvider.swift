import Foundation
import NetworkExtension

/// Xray reads the utun descriptor directly, as it reads the
/// Android TUN. Switching servers keeps the interface: between the cores packets are dropped
/// and Go refuses every outgoing socket, so nothing leaves outside the tunnel.
final class PacketTunnelProvider: NEPacketTunnelProvider {
    let queue = DispatchQueue(label: "app.waevue.tunnel")
    let prober = DispatchQueue(label: "app.waevue.prober")
    private let lock = NSLock()
    private var _status = TunnelStatus()
    var status: TunnelStatus {
        get { lock.lock(); defer { lock.unlock() }; return _status }
        set { lock.lock(); _status = newValue; lock.unlock() }
    }
    func update(_ change: (inout TunnelStatus) -> Void) {
        lock.lock(); change(&_status); lock.unlock()
    }

    var startedCore = false
    var tunV6 = true
    var v6Checked = false
    private var mtu = 1400
    private var fd: Int32 = -1
    var base: (down: Int64, up: Int64) = (0, 0)
    private var again = false
    var closing = false
    var recorder: TrafficHistory.Recorder?
    var infoTimer: DispatchSourceTimer?
    var historyTimer: DispatchSourceTimer?
    let metrics = Metrics()

    private struct Failure: LocalizedError {
        let message: String
        var errorDescription: String? { message }
    }

    // MARK: Start and stop

    override func startTunnel(options: [String: NSObject]?, completionHandler: @escaping (Error?) -> Void) {
        queue.async { [self] in
            Core.applyLogSettings()
            closing = false
            base = (0, 0)
            status = TunnelStatus(state: .starting)
            do {
                let rows = Servers.rows()
                guard rows.count > 0 else { throw Failure(message: "Нет серверов. Откройте Waevue и войдите в аккаунт.") }
                try Servers.prepare(rows) { [unowned self] in self.closing }
                mtu = Prefs.mtu
                // The server is chosen first: whether the core passes IPv6 depends on its exit.
                let index = Servers.choose(rows) { [unowned self] in self.closing }
                guard !closing else { throw Failure(message: "Подключение отменено") }
                guard index >= 0, let row = rows.obj(index) else { throw Failure(message: "Ни один сервер не ответил") }
                let v6 = Ipv6.enabled(server: row.text("name"))
                try apply(v6: v6)
                fd = waevue_tunnel_fd()
                guard fd >= 0 else { throw Failure(message: "Не удалось открыть интерфейс туннеля") }
                tunV6 = v6
                v6Checked = false
                recorder = TrafficHistory.Recorder()
                startedCore = launch(rows, index)
                if startedCore {
                    update { $0.state = .running }
                    startTimers()
                    refreshInfo(full: true)
                    // Name resolution and the automatic pick built temporary cores: give their heap back.
                    Core.trim()
                } else {
                    // Hold the tunnel instead of silently returning to the physical network.
                    Core.error("ядро не запущено, трафик заблокирован")
                    update { $0.state = .blocked }
                }
                completionHandler(nil)
            } catch {
                Core.error("туннель не создан: \(error.localizedDescription)")
                status = TunnelStatus()
                completionHandler(error)
            }
        }
    }

    override func stopTunnel(with reason: NEProviderStopReason, completionHandler: @escaping () -> Void) {
        closing = true
        queue.async { [self] in
            infoTimer?.cancel()
            historyTimer?.cancel()
            if startedCore {
                recorder?.save(total())
                Core.stop()
                startedCore = false
            }
            status = TunnelStatus()
            completionHandler()
        }
    }

    // MARK: Network settings

    private func apply(v6: Bool) throws {
        let done = DispatchSemaphore(value: 0)
        var failure: Error?
        setTunnelNetworkSettings(NEPacketTunnelNetworkSettings.waevue(v6: v6, mtu: mtu)) { error in
            failure = error
            done.signal()
        }
        done.wait()
        if let failure { throw failure }
        Core.log(v6 ? "туннель с IPv6" : "туннель без IPv6")
    }

    // MARK: Core

    private func launch(_ rows: JArray, _ index: Int) -> Bool {
        guard let row = rows.obj(index), var raw = try? Servers.profile(row) else { return false }
        defer { raw.resetBytes(in: 0..<raw.count) }
        let routes: Data
        do { routes = try Routes.encode(ipv6: tunV6) } catch {
            Core.error("правила маршрутизации отклонены")
            return false
        }
        let started = Core.run(fd: fd, config: raw, mtu: mtu, ads: Prefs.bool(Prefs.ads, false), routes: routes)
        let name = row.text("name")
        if started {
            update {
                $0.current = name
                $0.currentCode = row.text("code")
                $0.exitIp = nil
                $0.exitCountry = nil
                $0.ping = -1
                $0.error = nil
                $0.ipv6 = tunV6
            }
            // In automatic mode this becomes the first candidate next time.
            if row.obj("cascadeConfig") == nil && Prefs.automatic { Prefs.set(name, Prefs.selected) }
            Core.log("подключено: \(name) · \(AutoSelect.method(row.obj("config")))")
        } else {
            Core.error("Xray не запустил профиль \(name)")
        }
        return started
    }

    func total() -> Int64 {
        base.down + base.up + (startedCore ? Core.traffic(0) + Core.traffic(1) : 0)
    }

    // MARK: Switching

    func reconnect() {
        if status.switching { again = true; return }
        update {
            $0.switching = true
            $0.error = nil
            $0.exitIp = nil
            $0.exitCountry = nil
            $0.ping = -1
            $0.state = .starting
        }
        reasserting = true
        queue.async { [self] in switchCore() }
    }

    private func switchCore() {
        var kept = startedCore
        do {
            repeat {
                again = false
                let rows = Servers.rows()
                try Servers.prepare(rows) { [unowned self] in self.closing }
                if closing { return }
                let index = Servers.choose(rows) { [unowned self] in self.closing }
                if closing { return }
                guard index >= 0, let row = rows.obj(index) else { throw Failure(message: "нет сервера") }
                if again { continue }
                Core.log("переключение: \(row.text("name"))")
                if startedCore {
                    let down = Core.traffic(0), up = Core.traffic(1)
                    startedCore = false
                    kept = false
                    Core.stop()
                    base.down += down
                    base.up += up
                }
                let v6 = Ipv6.enabled(server: row.text("name"))
                if v6 != tunV6 {
                    try apply(v6: v6)
                    tunV6 = v6
                }
                v6Checked = false
                startedCore = launch(rows, index)
                if !startedCore { throw Failure(message: "ядро не запущено") }
            } while again && !closing
        } catch {
            Core.error(kept ? "не удалось переключиться, остаётся прежний сервер" : "ошибка переключения, трафик заблокирован")
        }
        reasserting = false
        Core.trim()
        let keptOld = kept
        update {
            $0.switching = false
            if startedCore {
                $0.state = .running
                if keptOld { $0.error = "Не удалось переключить сервер" }
            } else {
                $0.state = .blocked
            }
        }
        if startedCore {
            if recorder == nil { recorder = TrafficHistory.Recorder() }
            startTimers()
            refreshInfo(full: true)
        }
    }

    // MARK: System callbacks

    override func handleAppMessage(_ messageData: Data, completionHandler: ((Data?) -> Void)?) {
        handle(messageData, completionHandler)
    }

    override func sleep(completionHandler: @escaping () -> Void) { completionHandler() }
    override func wake() {}
}
