import Foundation

/// Address checks and name resolution shared by the app and the extension.
enum Address {
    static func isLiteral(_ host: String) -> Bool {
        host.contains(":") || host.fullMatch("[0-9.]+")
    }

    static func valid(_ text: String) -> Bool {
        var v4 = in_addr(), v6 = in6_addr()
        return text.contains(":") ? inet_pton(AF_INET6, text, &v6) == 1 : inet_pton(AF_INET, text, &v4) == 1
    }

    /// Loopback, link-local, private (site-local), multicast and unspecified addresses.
    static func local(_ text: String) -> Bool {
        if text.contains(":") {
            var a = in6_addr()
            guard inet_pton(AF_INET6, text, &a) == 1 else { return true }
            let b = withUnsafeBytes(of: &a) { Array($0) }
            if b.allSatisfy({ $0 == 0 }) { return true }                       // ::
            if b[0..<15].allSatisfy({ $0 == 0 }) && b[15] == 1 { return true }  // ::1
            if b[0] == 0xff { return true }                                     // multicast
            if b[0] == 0xfe && (b[1] & 0xc0) == 0x80 { return true }            // fe80::/10
            if b[0] == 0xfe && (b[1] & 0xc0) == 0xc0 { return true }            // fec0::/10
            if b[0] & 0xfe == 0xfc { return true }                              // fc00::/7
            if b[0..<10].allSatisfy({ $0 == 0 }) && b[10] == 0xff && b[11] == 0xff {
                return local("\(b[12]).\(b[13]).\(b[14]).\(b[15])")            // IPv4-mapped
            }
            return false
        }
        let parts = text.split(separator: ".").compactMap { Int($0) }
        guard parts.count == 4, parts.allSatisfy({ (0...255).contains($0) }) else { return true }
        let (a, b) = (parts[0], parts[1])
        return a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && (16...31).contains(b))
            || (a == 192 && b == 168) || (a == 100 && (64...127).contains(b)) || a >= 224
    }

    /// System resolver. The extension's own lookups use the physical network.
    static func resolve(_ host: String) -> [String] {
        var hints = addrinfo()
        hints.ai_family = AF_UNSPEC
        hints.ai_socktype = SOCK_STREAM
        var list: UnsafeMutablePointer<addrinfo>?
        guard getaddrinfo(host, nil, &hints, &list) == 0, let first = list else { return [] }
        defer { freeaddrinfo(first) }
        var result: [String] = []
        var cursor: UnsafeMutablePointer<addrinfo>? = first
        while let entry = cursor {
            var buffer = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            if getnameinfo(entry.pointee.ai_addr, entry.pointee.ai_addrlen, &buffer, socklen_t(buffer.count), nil, 0, NI_NUMERICHOST) == 0 {
                let text = String(cString: buffer).components(separatedBy: "%")[0]
                if !result.contains(text) { result.append(text) }
            }
            cursor = entry.pointee.ai_next
        }
        return result
    }

    /// A host name as Xray expects it: ASCII letters, digits, dots and hyphens.
    static func asciiHost(_ host: String) -> String? {
        let lower = host.lowercased()
        guard lower.count <= 253, lower.contains("."), !lower.hasSuffix("."),
              lower.fullMatch("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+") else { return nil }
        return lower
    }
}
