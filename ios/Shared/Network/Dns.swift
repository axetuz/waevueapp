import Foundation

/// Port of DnsSettings.java (logic only).
enum Dns {
    static let servers = [["1.1.1.1", "1.0.0.1"], ["9.9.9.9", "149.112.112.112"]]
    static let labels = ["Cloudflare · 1.1.1.1", "Quad9 · 9.9.9.9", "Свой DNS"]
    static let fallback = ["1.1.1.1", "1.0.0.1"]

    static var mode: Int { Prefs.int("dnsMode", Prefs.bool("quad9", false) ? 1 : 0) }

    static func current() -> [String] {
        let selected = mode
        if selected == 0 || selected == 1 { return servers[selected] }
        return (try? custom(Prefs.string("dnsPrimary"), Prefs.string("dnsSecondary"))) ?? fallback
    }

    struct Invalid: Error {}

    static func custom(_ first: String, _ second: String) throws -> [String] {
        let result = second.isEmpty || first == second ? [first] : [first, second]
        for address in result {
            guard Address.valid(address), !Address.local(address) || isPrivateResolver(address),
                  address != "255.255.255.255", !address.hasPrefix("0.") else { throw Invalid() }
        }
        return result
    }

    /// Android accepts private resolvers such as a home router; it only rejects loopback,
    /// link-local, multicast and unspecified addresses.
    private static func isPrivateResolver(_ address: String) -> Bool {
        if address.contains(":") { return address.lowercased().hasPrefix("fd") || address.lowercased().hasPrefix("fc") }
        return address.hasPrefix("10.") || address.hasPrefix("192.168.") || address.fullMatch("172\\.(1[6-9]|2[0-9]|3[01])\\..*")
            || address.fullMatch("100\\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\\..*")
    }
}
