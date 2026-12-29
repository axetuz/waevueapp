import CryptoKit
import Foundation

/// Validation of targets and one check each.
struct NetTarget: Codable {
    var id: String
    var kind: String
    var host: String
    var port: Int
    var sni: String
}

enum NetProbe {
    static let limit = 30
    static let ports: Set<Int> = [80, 443, 853, 8080, 8443]

    /// Only what the agreement allows: TCP or TLS, a public name or address, a web port.
    static func valid(_ raw: NSDictionary?) -> NetTarget? {
        guard let raw else { return nil }
        let id = raw.text("id"), kind = raw.text("kind", "tls")
        var host = raw.text("host").trimmed
        let port = raw.num("port") ?? 443
        guard id.fullMatch("[A-Za-z0-9._:-]{1,64}"), kind == "tcp" || kind == "tls", ports.contains(port) else { return nil }
        let literal = Address.isLiteral(host)
        if literal {
            guard Address.valid(host) else { return nil }
        } else {
            guard let ascii = Address.asciiHost(host), !ascii.hasSuffix(".local") else { return nil }
            host = ascii
        }
        let sni = raw.text("sni", literal ? "" : host)
        guard sni.isEmpty || sni.fullMatch("[a-z0-9.-]{1,253}") else { return nil }
        return NetTarget(id: id, kind: kind, host: host, port: port, sni: sni)
    }

    /// DNS lookup, then a TCP connect or TLS handshake closed at once.
    static func check(_ target: NetTarget) -> [String: Any] {
        var result: [String: Any] = ["id": target.id]
        let addresses = Address.isLiteral(target.host) ? [target.host] : Address.resolve(target.host)
        guard let first = addresses.first else {
            result["ok"] = false
            result["error"] = "dns"
            return result
        }
        let ip = addresses.first { !$0.contains(":") } ?? first
        result["ip"] = ip
        // A public name that resolves to a local address is a typical DNS block: report it, do not connect.
        if Address.local(ip) {
            result["ok"] = false
            result["error"] = "dns-local"
            return result
        }
        let (ms, kind) = Core.check(ip: ip, port: target.port, tls: target.kind == "tls", sni: target.sni)
        result["ok"] = ms > 0
        result["ms"] = ms
        if ms <= 0 { result["error"] = kind == "invalid" ? "dns-local" : kind }
        return result
    }
}
