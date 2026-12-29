import Foundation

/// The local check uses interface addresses: iOS gives an extension no route table.
enum Ipv6 {
    static let modeKey = "ipv6Mode"
    static let modes = ["Автоматически", "Включён", "Выключен"]
    private static let brokenKey = "ipv6Broken"
    private static let retry: TimeInterval = 24 * 3600

    static var mode: Int { max(0, min(2, Prefs.int(modeKey, 0))) }

    static func enabled(server: String?) -> Bool {
        switch mode {
        case 1: return true
        case 2: return false
        default: return network() && !broken(server)
        }
    }

    /// A global IPv6 address on a physical interface (Wi-Fi, cellular or wired), not our own tunnel.
    static func network() -> Bool {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let first = list else { return false }
        defer { freeifaddrs(first) }
        var cursor: UnsafeMutablePointer<ifaddrs>? = first
        while let entry = cursor {
            defer { cursor = entry.pointee.ifa_next }
            let flags = Int32(entry.pointee.ifa_flags)
            guard let addr = entry.pointee.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET6),
                  flags & IFF_UP != 0, flags & IFF_RUNNING != 0, flags & IFF_LOOPBACK == 0 else { continue }
            let name = String(cString: entry.pointee.ifa_name)
            guard name.hasPrefix("en") || name.hasPrefix("pdp_ip") else { continue }
            var buffer = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(addr, socklen_t(MemoryLayout<sockaddr_in6>.size), &buffer, socklen_t(buffer.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let text = String(cString: buffer).components(separatedBy: "%")[0]
            if !Address.local(text) && !text.lowercased().hasPrefix("64:ff9b") { return true }
        }
        return false
    }

    private static func entries() -> [String] { Prefs.d.stringArray(forKey: brokenKey) ?? [] }

    static func broken(_ server: String?) -> Bool {
        guard let server else { return false }
        let now = Date().timeIntervalSince1970
        return entries().contains { entry in
            let parts = entry.components(separatedBy: "|")
            guard parts.count >= 2, let time = Double(parts[0]) else { return false }
            return parts.dropFirst().joined(separator: "|") == server && now - time < retry
        }
    }

    static func markBroken(_ server: String?) {
        guard let server else { return }
        let now = Date().timeIntervalSince1970
        var kept = entries().filter { entry in
            let parts = entry.components(separatedBy: "|")
            guard parts.count >= 2, let time = Double(parts[0]) else { return false }
            return parts.dropFirst().joined(separator: "|") != server && now - time < retry
        }
        kept.append("\(Int(now))|\(server)")
        Prefs.set(kept, brokenKey)
    }

    static func forget() { Prefs.set(nil, brokenKey) }
}
