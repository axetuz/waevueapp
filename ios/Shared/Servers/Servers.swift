import Foundation

/// The cached servers of the account and how the tunnel picks one. Used by both targets.
enum Servers {
    struct Unavailable: Error {}

    static var chain: [String] { Prefs.d.stringArray(forKey: "cascade") ?? [] }

    static func cache() -> JObject {
        guard Vault.exists(Vault.account), let raw = try? Vault.read(Vault.account),
              let object = try? Json.object(raw) else { return JObject() }
        return object
    }

    static func rows() -> JArray { cache().arr("rows") ?? JArray() }

    static func entries(_ rows: NSArray) -> [ServerEntry] {
        rows.compactMap { item in
            guard let row = item as? NSDictionary, let name = row.str("name") else { return nil }
            return ServerEntry(name: name, code: row.text("code"))
        }
    }

    static func selected(_ rows: NSArray) -> Int {
        let previous = Prefs.string(Prefs.selected)
        for i in 0..<rows.count where (rows.obj(i)?.str("name") ?? "") == previous { return i }
        return 0
    }

    /// digest: of the downloaded text and the allowed countries, so an unchanged subscription is not checked again.
    static func write(source: String, rows: JArray, digest: String = "") throws {
        let document = JObject()
        document["source"] = source
        document["digest"] = digest
        document["rows"] = rows
        var raw = try Json.data(document)
        defer { raw.resetBytes(in: 0..<raw.count) }
        try Vault.write(Vault.account, raw)
    }

    /// Names in the profiles to resolve: the candidates in automatic mode, otherwise the selected one.
    static func prepare(_ rows: JArray, cancelled: () -> Bool = { false }) throws {
        guard rows.count > 0 else { throw Unavailable() }
        let index = selected(rows)
        let resolver = ServerAddress()
        if Prefs.bool("cascadeEnabled", false) {
            let names = chain
            guard (2...32).contains(names.count), Set(names).count == names.count else { throw Unavailable() }
            let hops = JArray()
            var exit: JObject?
            for name in names {
                let matches = (0..<rows.count).filter { rows.obj($0)?.str("name") == name }
                guard !cancelled(), matches.count == 1, let row = rows.obj(matches[0]),
                      let config = row.obj("config") else { throw Unavailable() }
                try Subscription.mobileProfile(config)
                try resolver.prepare(config, validation: false)
                guard let out = config.arr("outbounds")?.obj(0) else { throw Unavailable() }
                hops.add(out)
                exit = row
            }
            let profile = JObject()
            profile["chain"] = true
            profile["outbounds"] = hops
            exit?["cascadeConfig"] = profile
        } else if Prefs.automatic {
            for id in AutoSelect.candidates(rows, preferred: index, pings: Pings.all()) {
                if cancelled() { throw Unavailable() }
                guard let row = rows.obj(id), let config = row.obj("config") else { continue }
                do { try resolver.prepare(config, validation: false) } catch { row["unavailable"] = true }
            }
        } else if let config = rows.obj(index)?.obj("config") {
            try resolver.prepare(config, validation: false)
        }
    }

    /// The row to connect to: the selected one, or the fastest reply in automatic mode.
    static func choose(_ rows: JArray, cancelled: @escaping () -> Bool = { false }) -> Int {
        let index = selected(rows)
        for i in 0..<rows.count where rows.obj(i)?.obj("cascadeConfig") != nil { return i }
        guard Prefs.automatic else { return index }
        let choice = AutoSelect.measure(rows, preferred: index, mode: AutoSelect.mode, cancelled: cancelled)
        return cancelled() ? -1 : choice
    }

    /// The profile the core runs. Profiles cached by older versions may still carry routing.
    static func profile(_ row: JObject) throws -> Data {
        if let cascade = row.obj("cascadeConfig") { return try Json.data(cascade) }
        guard let config = row.obj("config") else { throw Unavailable() }
        try Subscription.mobileProfile(config)
        return try Json.data(config)
    }
}
