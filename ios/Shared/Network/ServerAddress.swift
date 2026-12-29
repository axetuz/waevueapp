import Foundation

/// Names in profiles become IP addresses before the core starts.
final class ServerAddress {
    struct Unknown: Error {}
    private var resolved: [String: String?] = [:]

    private func lookup(_ host: String) throws -> String {
        if resolved[host] == nil {
            var choice: String?
            for ip in Address.resolve(host) where !Address.local(ip) {
                choice = ip
                if !ip.contains(":") { break }
            }
            resolved[host] = .some(choice)
        }
        guard let address = resolved[host] ?? nil else { throw Unknown() }
        return address
    }

    /// Only the validation copy uses TEST-NET. The cached document keeps its original server name.
    func prepare(_ config: JObject, validation: Bool) throws {
        guard let outs = config.arr("outbounds") else { throw Unknown() }
        for case let out as JObject in outs {
            if out.text("protocol") == "blackhole" { continue }
            guard var peer = out.obj("settings") else { throw Unknown() }
            if let next = peer.arr("vnext")?.obj(0) { peer = next }
            else if let next = peer.arr("servers")?.obj(0) { peer = next }
            guard let raw = peer.str("address") else { throw Unknown() }
            if Address.isLiteral(raw) { continue }
            guard let host = Address.asciiHost(raw) else { throw Unknown() }
            guard let stream = out.obj("streamSettings"),
                  let tls = stream.obj(stream.text("security") + "Settings") else { throw Unknown() }
            if tls.text("serverName").isEmpty { tls["serverName"] = host }
            peer["address"] = try (validation ? "192.0.2.1" : lookup(host))
        }
    }
}
