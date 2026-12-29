import CoreTelephony
import Foundation
import Network

/// Voluntary availability checks on the user's own connection, outside
/// the tunnel: each target gets a DNS lookup and a TCP connect or a TLS handshake closed at once.
/// While the VPN is connected the extension runs them, because its sockets bypass the tunnel.
enum NetCheck {
    static let enabledKey = "netCheck"
    /// Version of the agreement the user accepted. Raise it when the published document changes.
    static let termsKey = "netCheckTerms"
    static let termsVersion = 1
    private static let lastKey = "netCheckLast", intervalKey = "netCheckLastInterval"
    private static let interval: TimeInterval = 6 * 3600, minimum: TimeInterval = 3600, maximum: TimeInterval = 7 * 24 * 3600
    private static var running = false

    static let agreement = """
    Если вы согласны, Waevue иногда, не чаще раза в 6 часов, получает с сервера Waevue короткий список адресов и проверяет их напрямую через ваше подключение к интернету, в обход VPN.

    Что происходит при проверке:
    • IP-адрес сайта определяется через DNS вашей сети;
    • открывается TCP-соединение или выполняется TLS-рукопожатие, как при curl или TCP-пинге;
    • соединение сразу закрывается. Запросы не отправляются, файлы не скачиваются и не запускаются, поэтому получить вирус таким способом нельзя.

    Ограничения: не больше \(NetProbe.limit) адресов за раз, только публичные адреса и порты 80, 443, 853, 8080 и 8443. Устройства вашей локальной сети не проверяются. Одна проверка расходует несколько килобайт. Проверки идут, только пока приложение открыто и VPN выключен или подключён, и не во время смены сервера.

    Что отправляется: для каждого адреса - доступен ли он, время ответа, тип ошибки и полученный IP-адрес, а также тип сети (Wi-Fi или мобильная) и код мобильного оператора. Отчёт анонимный: без аккаунта, контактов и списка приложений. Сервер видит IP-адрес, с которого пришёл отчёт.

    Зачем: чтобы видеть, где и какие сервисы ограничены, и для аналитики свободы интернета.

    Участие добровольное, его можно выключить в любой момент в настройках. Полный текст соглашения будет опубликован отдельно.
    """

    static var enabled: Bool { Prefs.bool(enabledKey, false) && Prefs.int(termsKey, 0) >= termsVersion }

    static func accept() {
        Prefs.set(true, enabledKey)
        Prefs.set(termsVersion, termsKey)
    }

    static func disable() {
        Prefs.set(false, enabledKey)
        Prefs.set(nil, lastKey)
    }

    /// Called every minute while the app is open. Runs at most once per interval.
    @MainActor
    static func maybeRun(vpn: Vpn) {
        let state = vpn.state
        guard enabled, !running, !vpn.switching, state == .off || state == .running else { return }
        let now = Date().timeIntervalSince1970
        var last = Prefs.d.double(forKey: lastKey)
        if last > now { last = 0 }
        let wait = Prefs.d.object(forKey: intervalKey) == nil ? interval : Prefs.d.double(forKey: intervalKey)
        guard now - last >= wait else { return }
        running = true
        // Mark the attempt first: a failing server is not asked again before the interval.
        Prefs.set(now, lastKey)
        let tunnel = state == .running
        DispatchQueue.global(qos: .utility).async {
            let finish = { DispatchQueue.main.async { running = false } }
            guard let tasks = try? WaevueApi().netcheckTasks() else { finish(); return }
            if let seconds = tasks.num("interval"), seconds > 0 {
                Prefs.set(max(minimum, min(maximum, TimeInterval(seconds))), intervalKey)
            }
            let targets = (tasks.arr("targets") ?? JArray()).compactMap { NetProbe.valid($0 as? NSDictionary) }
            guard !targets.isEmpty else { finish(); return }
            let picked = Array(targets.prefix(NetProbe.limit))
            if tunnel {
                DispatchQueue.main.async {
                    vpn.send(TunnelRequest(command: .netcheck, targets: picked)) { data in
                        guard let data, let results = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]] else {
                            running = false
                            return
                        }
                        DispatchQueue.global(qos: .utility).async {
                            report(results)
                            finish()
                        }
                    }
                }
            } else {
                var results: [[String: Any]] = []
                for target in picked {
                    guard enabled else { finish(); return } // turned off: drop the report
                    results.append(NetProbe.check(target))
                    Thread.sleep(forTimeInterval: 0.3)
                }
                report(results)
                finish()
            }
        }
    }

    private static func report(_ results: [[String: Any]]) {
        guard enabled, !results.isEmpty else { return }
        let (network, cellular) = currentNetwork()
        var body: [String: Any] = ["terms": termsVersion, "app": Shared.version, "network": network, "results": results]
        if cellular, let code = operatorCode() { body["operator"] = code }
        do {
            try WaevueApi().netcheckResults(body)
            Core.log("проверка сети: отправлено результатов \(results.count)")
        } catch {
            Core.log("проверка сети не выполнена")
        }
    }

    /// Wi-Fi, cellular, ethernet or other, from the current path.
    private static func currentNetwork() -> (String, Bool) {
        let monitor = NWPathMonitor()
        let done = DispatchSemaphore(value: 0)
        var kind = "other"
        monitor.pathUpdateHandler = { path in
            if path.usesInterfaceType(.wifi) { kind = "wifi" }
            else if path.usesInterfaceType(.cellular) { kind = "cellular" }
            else if path.usesInterfaceType(.wiredEthernet) { kind = "ethernet" }
            done.signal()
        }
        monitor.start(queue: DispatchQueue(label: "app.waevue.path"))
        _ = done.wait(timeout: .now() + 2)
        monitor.cancel()
        return (kind, kind == "cellular")
    }

    /// MCC-MNC of the mobile network (country and operator), when iOS still reports it.
    private static func operatorCode() -> String? {
        let carriers = CTTelephonyNetworkInfo().serviceSubscriberCellularProviders ?? [:]
        for carrier in carriers.values {
            if let mcc = carrier.mobileCountryCode, let mnc = carrier.mobileNetworkCode {
                let code = mcc + mnc
                if code.fullMatch("[0-9]{5,6}") { return code }
            }
        }
        return nil
    }
}
