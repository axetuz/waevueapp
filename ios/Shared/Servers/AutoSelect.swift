import Foundation

enum AutoSelect {
    static let modes = ["Напрямую · TCP / UDP", "Через прокси", "Через прокси поочерёдно"]
    static let notes = [
        "Время TCP-соединения с сервером, для Hysteria2 - ответ на пакет QUIC по UDP. Быстро, но не проверяет, пропускает ли сервер трафик.",
        "TLS-рукопожатие с 1.1.1.1 через временное ядро Xray, по три сервера одновременно. Учитывает весь путь до выхода.",
        "То же через прокси, но серверы подключаются по одному. Медленнее, зато замеры не мешают друг другу."]

    static var mode: Int { max(0, min(2, Prefs.int(Prefs.ping, 1))) }

    static func method(_ config: NSDictionary?) -> String {
        guard let proxy = config?.arr("outbounds")?.obj(0), let stream = proxy.obj("streamSettings") else { return "" }
        return "\(proxy.text("protocol")) · \(stream.text("network", "tcp")) · \(stream.text("security"))".uppercased()
    }

    /// Servers with a measured ping first, fastest on top. The rest keep the previous order:
    /// one of each protocol, transport and security combination before the repeats.
    static func candidates(_ rows: NSArray, preferred: Int, pings: [String: Int]) -> [Int] {
        var known: [Int] = [], first: [Int] = [], rest: [Int] = []
        var methods = Set<String>()
        let total = rows.count
        guard total > 0 else { return [] }
        for i in 0..<total {
            let id = (preferred + i) % total
            guard let row = rows.obj(id) else { continue }
            let name = row.text("name")
            if let ms = pings[name] {
                if ms > 0 { known.append(id) } else { rest.append(id) }
                continue
            }
            if methods.insert(method(row.obj("config"))).inserted { first.append(id) } else { rest.append(id) }
        }
        known.sort { (pings[rows.obj($0)?.text("name") ?? ""] ?? 0) < (pings[rows.obj($1)?.text("name") ?? ""] ?? 0) }
        let order = known + first + rest
        return Array(order.prefix(6))
    }

    static func choose(_ order: [Int], latency: (Int) -> Int) -> Int {
        var best = Int.max, choice = -1, good = 0
        for id in order {
            let time = latency(id)
            if time < 0 { continue }
            if time < best { best = time; choice = id }
            good += 1
            if good == 3 { break }
        }
        return choice
    }

    /// Server address after ServerAddress.prepare, which replaces names with IP addresses.
    static func direct(_ row: NSDictionary) -> Int {
        guard let out = row.obj("config")?.arr("outbounds")?.obj(0), var peer = out.obj("settings") else { return -1 }
        if let next = peer.arr("vnext")?.obj(0) { peer = next } else if let next = peer.arr("servers")?.obj(0) { peer = next }
        let address = peer.text("address")
        guard Address.isLiteral(address), let port = peer.num("port") else { return -1 }
        let udp = out.text("protocol") == "hysteria" || out.obj("streamSettings")?.text("network") == "kcp"
        return Core.directPing(ip: address, port: port, udp: udp)
    }

    static func probe(_ row: JObject) -> Int {
        guard let raw = try? Servers.profile(row) else { return -1 }
        return Core.probe(raw)
    }

    static func ping(_ row: JObject, mode: Int) -> Int {
        mode == 0 ? direct(row) : probe(row)
    }

    static func measure(_ rows: JArray, preferred: Int, mode: Int, cancelled: () -> Bool) -> Int {
        let deadline = Date().addingTimeInterval(9)
        var times: [Int: Int] = [:]
        let choice = choose(candidates(rows, preferred: preferred, pings: Pings.all())) { index in
            guard let row = rows.obj(index), !row.flag("unavailable"), !cancelled(), Date() < deadline else { return -1 }
            var ms = ping(row, mode: mode)
            // A direct reply only shows the server is up: make sure it also passes traffic.
            if mode == 0 && ms > 0 && probe(row) <= 0 { ms = -1 }
            times[index] = ms
            Pings.put(row.text("name"), ms)
            return ms
        }
        if choice >= 0 { Core.log("автовыбор: \(rows.obj(choice)?.text("name") ?? "") · \(times[choice] ?? -1) мс") }
        else { Core.error("автовыбор: ни один сервер не ответил") }
        return choice
    }

    /// Every server, for the «Измерить пинг» button. Direct pings are light; proxy probes
    /// start a core each, sequential mode one at a time.
    static func measureAll(_ rows: JArray, mode: Int, progress: @escaping () -> Void) {
        let resolver = ServerAddress()
        var ready: [JObject] = []
        for case let row as JObject in rows {
            guard let config = row.obj("config") else { continue }
            do { try resolver.prepare(config, validation: false); ready.append(row) }
            catch { Pings.put(row.text("name"), -1) }
        }
        let width = mode == 0 ? 6 : mode == 1 ? 3 : 1
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = width
        for row in ready {
            queue.addOperation {
                Pings.put(row.text("name"), ping(row, mode: mode))
                progress()
            }
        }
        queue.waitUntilAllOperationsAreFinished()
    }
}
