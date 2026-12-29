import Foundation

/// Per-app routing is omitted because iOS
/// gives only to managed devices.
enum Routes {
    static let keys = ["block", "vpn", "direct"]
    static let presets = ["Весь трафик через VPN", "Локальная сеть напрямую",
                          "Россия напрямую · GeoIP, GeoSite и .ru, .рф, .su", "Блокировать локальную сеть"]

    static var mask: Int {
        Prefs.int("routeMask", 1 << max(0, min(3, Prefs.int("routePreset", 0))))
    }

    static var summary: String {
        presets.indices.filter { mask & (1 << $0) != 0 }.map { presets[$0] }.joined(separator: ", ")
    }

    /// The local routing document passed to RunCore.
    /// ipv6 false: the tunnel still takes ::/0 (iOS would otherwise send IPv6 around it) and the core
    /// closes IPv6 connections at once.
    static func encode(ipv6: Bool) throws -> Data {
        let routes = JObject()
        routes["mask"] = mask
        if !ipv6 { routes["ipv6"] = false }
        for key in keys {
            let group = try Rules.parse(Prefs.string("routes." + key))
            let rules = JObject()
            rules["domains"] = JArray(array: group.domains)
            rules["ips"] = JArray(array: group.ips)
            routes[key] = rules
        }
        return try Json.data(routes)
    }
}
