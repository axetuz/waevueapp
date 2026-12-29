import Foundation

/// Parses a subscription into rows {code, name, config}.
enum Subscription {
    struct Invalid: Error {}

    private static let flagPattern = "[\\x{1F1E6}-\\x{1F1FF}]{2}"
    private static let ru = Locale(identifier: "ru")
    private static let en = Locale(identifier: "en")
    static let codes: Set<String> = Set(Locale.isoRegionCodes.filter { $0.count == 2 })

    static func country(_ code: String, _ locale: Locale = Locale(identifier: "ru")) -> String {
        guard !code.isEmpty else { return "" }
        return locale.localizedString(forRegionCode: code) ?? ""
    }

    static func flag(_ code: String) -> String {
        let letters = Array(code.unicodeScalars)
        guard letters.count == 2, letters.allSatisfy({ $0.value >= 65 && $0.value <= 90 }) else { return "🌐" }
        var flag = ""
        for letter in letters { flag.unicodeScalars.append(Unicode.Scalar(0x1F1E6 + letter.value - 65)!) }
        return flag
    }

    /// Two regional indicator symbols to their ISO code.
    private static func code(ofFlag flag: String) -> String {
        let scalars = Array(flag.unicodeScalars)
        guard scalars.count >= 2 else { return "" }
        return String(scalars[0...1].map { Character(Unicode.Scalar(65 + $0.value - 0x1F1E6)!) })
    }

    private static func firstFlag(in text: String) -> String? {
        guard let re = try? NSRegularExpression(pattern: flagPattern),
              let match = re.firstMatch(in: text, range: text.whole) else { return nil }
        return text.ns.substring(with: match.range)
    }

    // MARK: Parse

    static func parse(_ input: String) throws -> JArray {
        var text = input.replacingOccurrences(of: "\u{feff}", with: "").trimmed
        if !text.hasPrefix("{") && !text.hasPrefix("[") && !text.contains("://") {
            text = decodeBase64(text) ?? text
        }
        let result = JArray()
        if text.hasPrefix("{") || text.hasPrefix("[") {
            try unpack(Json.parse(text), result, 0)
        } else {
            for line in text.components(separatedBy: .newlines) {
                if result.count >= 128 { break }
                try? link(line.trimmed, result)
            }
        }
        return result
    }

    private static func decodeBase64(_ text: String) -> String? {
        var clean = text.components(separatedBy: .whitespacesAndNewlines).joined()
        clean = clean.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while clean.count % 4 != 0 { clean += "=" }
        guard let data = Data(base64Encoded: clean), let decoded = String(data: data, encoding: .utf8) else { return nil }
        return decoded.trimmed
    }

    private static func unpack(_ data: Any, _ result: JArray, _ depth: Int) throws {
        if depth > 4 || result.count >= 128 { return }
        if let array = data as? NSArray {
            for item in array {
                if result.count >= 128 { break }
                try? unpack(item, result, depth + 1)
            }
        } else if let string = data as? String {
            let text = string.trimmed
            if text.hasPrefix("{") || text.hasPrefix("[") { try unpack(Json.parse(text), result, depth + 1) }
            else { try link(text, result) }
        } else if let item = data as? JObject {
            for key in ["servers", "data", "response", "profiles", "configs", "subscription"] {
                if item.has(key) && !item.has("outbounds") && !item.has("config") {
                    try unpack(item[key]!, result, depth + 1)
                    return
                }
            }
            var value: Any? = item["config"]
            if value == nil || value is NSNull { value = item["xray"] }
            if value == nil || value is NSNull { value = item["link"] }
            if let string = value as? String, string.contains("://"), !string.trimmed.hasPrefix("{") {
                try add(item, fromUri(string), result)
                return
            }
            let config: JObject
            if let string = value as? String {
                guard let parsed = try Json.parse(string) as? JObject else { throw Invalid() }
                config = parsed
            } else if let object = value as? JObject {
                config = object
            } else {
                config = item
            }
            if config.has("outbounds") { try add(item, config, result) }
        }
    }

    static func leadingFlag(_ config: NSDictionary?) -> String {
        guard let config else { return "" }
        let remarks = config.first("remarks").regexReplaceFirst("^[\\p{Z}\\p{Cf}\\s]+", with: "")
        guard let re = try? NSRegularExpression(pattern: flagPattern),
              let match = re.firstMatch(in: remarks, options: [.anchored], range: remarks.whole) else { return "" }
        return code(ofFlag: remarks.ns.substring(with: match.range))
    }

    static func placeholder(_ config: NSDictionary) -> Bool {
        guard let proxy = config.arr("outbounds")?.obj(0),
              let peer = proxy.obj("settings")?.arr("vnext")?.obj(0),
              let address = peer.str("address") else { return false }
        let security = proxy.obj("streamSettings")?.text("security") ?? ""
        return security == "none" && (address.hasPrefix("127.") || address == "0.0.0.0" || address == "::1" || (peer.num("port") ?? 0) == 0)
    }

    /// Routing belongs to the app: keep only the main proxy exit and drop the subscription's
    /// dns, rules, balancers and extra exits.
    static func mobileProfile(_ config: JObject) throws {
        for key in ["meta", "burstObservatory", "observatory", "dns", "stats", "policy", "routing"] {
            config.removeObject(forKey: key)
        }
        guard let outs = config.arr("outbounds"), let out = outs.obj(0) else { throw Invalid() }
        while outs.count > 1 { outs.removeLastObject() }
        let proto = out.text("protocol")
        if let mux = out.obj("mux"), let enabled = mux["enabled"] as? NSNumber, Json.isBool(enabled), !enabled.boolValue {
            out.removeObject(forKey: "mux")
        }
        guard let stream = out.obj("streamSettings") else { return }
        if proto == "hysteria", let mask = stream.obj("finalmask"), mask.count == 1, mask.has("quicParams") {
            stream.removeObject(forKey: "finalmask")
        }
        if let tcp = stream.obj("tcpSettings"),
           tcp.count == 0 || (tcp.count == 1 && tcp.obj("header")?.text("type") == "none") {
            stream.removeObject(forKey: "tcpSettings")
        }
        stream.obj("realitySettings")?.removeObject(forKey: "show")
    }

    // MARK: City

    private static let tech = "(?i).*\\b(vless|vmess|trojan|reality|xhttp|grpc|ws|tcp|udp|tls|hysteria2?|hy2|xtls|vision|cdn|premium|free|test|gbps|mbps|ipv[46])\\b.*|.*\\d.*"

    /// Only the city: drop the country in any language, its code, and technical details.
    static func city(_ label: String, _ code: String) -> String {
        var text = label
        if !code.isEmpty {
            for name in [country(code, ru), country(code, en), code] where !name.isEmpty {
                let pattern = "(^|[\\s,|·•\\-\\u2013\\u2014/(\\[])" + NSRegularExpression.escapedPattern(for: name) + "(?=$|[\\s,|·•\\-\\u2013\\u2014/)\\]])"
                text = text.regexReplace(pattern, with: "$1", options: [.caseInsensitive])
            }
        }
        for part in text.regexSplit("[|·•,/()\\[\\]]|\\s[-\\u2013\\u2014]\\s") {
            let candidate = part.regexReplace("^[\\s\\-\\u2013\\u2014:]+|[\\s\\-\\u2013\\u2014:]+$", with: "").regexReplace("\\s+", with: " ")
            let length = candidate.count
            if length >= 2 && length <= 40 && !candidate.fullMatch(tech) && candidate.fullMatch("[\\p{L} .'’-]+") {
                return candidate
            }
        }
        return ""
    }

    private static func add(_ item: JObject, _ config: JObject, _ result: JArray) throws {
        var label = item.first("name", "remarks", "title")
        if label.isEmpty { label = config.first("remarks") }
        var code = item.first("countryCode", "country_code", "country", "iso").uppercased()
        let leading = leadingFlag(config)
        if !leading.isEmpty { code = leading }
        if !codes.contains(code), let found = firstFlag(in: label) { code = self.code(ofFlag: found) }
        label = label.regexReplace(flagPattern, with: "").regexReplace("[\\p{Cc}\\p{Cf}]", with: "").trimmed
        if !codes.contains(code) {
            let prefix = (label.regexSplit("[^a-zA-Z]+", limit: 2).first ?? "").uppercased()
            if codes.contains(prefix) {
                code = prefix
            } else {
                let lowerRu = label.lowercased(with: ru), lowerEn = label.lowercased()
                for iso in codes.sorted() {
                    let nameRu = country(iso, ru), nameEn = country(iso, en)
                    if (!nameRu.isEmpty && (nameRu.caseInsensitiveCompare(code) == .orderedSame || lowerRu.hasPrefix(nameRu.lowercased(with: ru))))
                        || (!nameEn.isEmpty && (nameEn.caseInsensitiveCompare(code) == .orderedSame || lowerEn.hasPrefix(nameEn.lowercased()))) {
                        code = iso
                        break
                    }
                }
            }
        }
        if !codes.contains(code) { code = "" }
        let cityField = item.first("city")
        let countryName = country(code, ru)
        label = cityField.isEmpty ? city(label, code) : city(cityField, code)
        if !countryName.isEmpty { label = countryName + (label.isEmpty ? "" : ", " + label) }
        if label.isEmpty { label = "Сервер \(result.count + 1)" }
        if label.count > 80 { label = String(label.prefix(80)) }
        if config === item {
            for key in ["id", "country", "country_code", "countryCode", "name", "city", "title", "iso"] {
                config.removeObject(forKey: key)
            }
        }
        let row = JObject()
        row["code"] = code
        row["name"] = label
        row["config"] = config
        result.add(row)
    }

    private static func link(_ line: String, _ result: JArray) throws {
        try add(JObject(), fromUri(line), result)
    }

    private static func fromUri(_ text: String) throws -> JObject {
        guard let uri = URLComponents(string: text.trimmed), let scheme = uri.scheme?.lowercased() else { throw Invalid() }
        let vless = scheme == "vless"
        guard vless || scheme == "trojan" else { throw Invalid() }
        var query: [String: String] = [:]
        for item in uri.queryItems ?? [] where query[item.name] == nil { query[item.name] = item.value }
        func param(_ key: String, _ fallback: String) -> String {
            let value = query[key] ?? ""
            return value.isEmpty ? fallback : value
        }
        guard var host = uri.host, !host.isEmpty, let user = uri.user, !user.isEmpty,
              param("allowInsecure", "0") == "0", param("insecure", "0") == "0" else { throw Invalid() }
        host = host.replacingOccurrences(of: "[", with: "").replacingOccurrences(of: "]", with: "")
        let security = param("security", vless ? "" : "tls")
        let network = param("type", "tcp")
        let stream = JObject()
        stream["security"] = security
        stream["network"] = network
        let tls = JObject()
        tls["serverName"] = param("sni", host)
        if let fp = query["fp"] { tls["fingerprint"] = fp }
        if security == "reality" {
            if let pbk = query["pbk"] { tls["publicKey"] = pbk }
            tls["shortId"] = param("sid", "")
            if let spx = query["spx"] { tls["spiderX"] = spx }
            stream["realitySettings"] = tls
        } else if security == "tls" {
            if let alpn = query["alpn"] { tls["alpn"] = JArray(array: alpn.components(separatedBy: ",")) }
            stream["tlsSettings"] = tls
        } else {
            throw Invalid()
        }
        if network == "ws" {
            let ws = JObject()
            if let h = query["host"] { ws["host"] = h }
            ws["path"] = param("path", "/")
            stream["wsSettings"] = ws
        }
        if network == "grpc" {
            let grpc = JObject()
            grpc["serviceName"] = param("serviceName", "")
            if let authority = query["authority"] { grpc["authority"] = authority }
            stream["grpcSettings"] = grpc
        }
        let peer = JObject()
        peer["address"] = host
        peer["port"] = uri.port ?? -1
        if vless {
            let account = JObject()
            account["id"] = user
            account["encryption"] = param("encryption", "none")
            if let flow = query["flow"] { account["flow"] = flow }
            peer["users"] = JArray(object: account)
        } else {
            peer["password"] = user
        }
        let settings = JObject()
        settings[vless ? "vnext" : "servers"] = JArray(object: peer)
        let outbound = JObject()
        outbound["protocol"] = scheme
        outbound["streamSettings"] = stream
        outbound["settings"] = settings
        let config = JObject()
        if let fragment = uri.fragment { config["remarks"] = fragment }
        config["outbounds"] = JArray(object: outbound)
        return config
    }
}
