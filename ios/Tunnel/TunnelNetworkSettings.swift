import Foundation
import NetworkExtension

extension NEPacketTunnelNetworkSettings {
    /// The tunnel always takes ::/0: without it iOS sends IPv6 past the VPN. With IPv6 off the core
    /// closes those connections instead, see Routes.encode.
    static func waevue(v6: Bool, mtu: Int) -> NEPacketTunnelNetworkSettings {
        let settings = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "127.0.0.1")
        let v4 = NEIPv4Settings(addresses: ["10.77.0.1"], subnetMasks: ["255.255.255.255"])
        v4.includedRoutes = [NEIPv4Route.default()]
        settings.ipv4Settings = v4
        let v6Settings = NEIPv6Settings(addresses: ["fd77:77::1"], networkPrefixLengths: [128])
        v6Settings.includedRoutes = [NEIPv6Route.default()]
        settings.ipv6Settings = v6Settings
        var servers = Dns.current().filter { v6 || !$0.contains(":") }
        if servers.isEmpty { servers = Dns.fallback }
        let dns = NEDNSSettings(servers: servers)
        dns.matchDomains = [""]
        settings.dnsSettings = dns
        settings.mtu = NSNumber(value: mtu)
        return settings
    }
}
