import Foundation
import WaevueCore

/// Swift face of the Go library (android/backend). The same exports as the Android JNI bridge.
enum Core {
    /// The folder with geoip.dat, geosite.dat and geoip.parts. The tunnel has them, the app reads its copy:
    /// 25 MB are not worth having twice. A build without the tunnel keeps them in the app itself.
    static let geo: String = {
        let own = (Bundle.main.resourcePath ?? "") + "/geo"
        if FileManager.default.fileExists(atPath: own) { return own }
        return (Bundle.main.builtInPlugInsPath ?? "") + "/WaevueTunnel.appex/geo"
    }()

    private static func text(_ pointer: UnsafeMutablePointer<CChar>?) -> String? {
        guard let pointer else { return nil }
        defer { free(pointer) }
        return String(cString: pointer)
    }

    /// fd -1 only validates the profile. With routes the core also gets the app's routing.
    static func run(fd: Int32, config: Data, mtu: Int = 1400, ads: Bool = false, routes: Data = Data()) -> Bool {
        var profile = config, local = routes
        defer {
            profile.resetBytes(in: 0..<profile.count)
            local.resetBytes(in: 0..<local.count)
        }
        return geo.withCString { path in
            profile.withUnsafeMutableBytes { raw in
                local.withUnsafeMutableBytes { rules in
                    RunCore(Int32(fd), UnsafeMutablePointer(mutating: path), raw.baseAddress, Int32(raw.count),
                            Int32(mtu), ads ? 1 : 0, rules.baseAddress, Int32(rules.count)) != 0
                }
            }
        }
    }

    static func validate(_ config: Data) -> Bool { run(fd: -1, config: config) }

    /// TLS handshake time through a temporary core in ms, or -1.
    static func probe(_ config: Data) -> Int {
        var profile = config
        defer { profile.resetBytes(in: 0..<profile.count) }
        return geo.withCString { path in
            profile.withUnsafeMutableBytes { raw in
                Int(ProbeCore(UnsafeMutablePointer(mutating: path), raw.baseAddress, Int32(raw.count)))
            }
        }
    }

    struct Info { var ms: Int; var ip: String; var loc: String }

    /// Ping, exit IP and country through the running core, or nil without a session.
    static func info(full: Bool) -> Info? {
        guard let reply = text(InfoCore(full ? 1 : 0)) else { return nil }
        let parts = reply.components(separatedBy: "\n")
        return Info(ms: Int(parts[0]) ?? -1, ip: parts.count > 1 ? parts[1] : "", loc: parts.count > 2 ? parts[2] : "")
    }

    /// 1 when IPv6 works through the running core, 0 when not, -1 without a session.
    static func ipv6() -> Int { Int(Ipv6Core()) }

    static func directPing(ip: String, port: Int, udp: Bool) -> Int {
        ip.withCString { Int(DirectPing(UnsafeMutablePointer(mutating: $0), Int32(port), udp ? 1 : 0)) }
    }

    /// One availability check: (ms, error class).
    static func check(ip: String, port: Int, tls: Bool, sni: String) -> (Int, String) {
        let reply = ip.withCString { address in
            sni.withCString { name in
                text(CheckTarget(UnsafeMutablePointer(mutating: address), Int32(port), tls ? 1 : 0, UnsafeMutablePointer(mutating: name)))
            }
        } ?? "-1\ninvalid"
        let parts = reply.components(separatedBy: "\n")
        return (Int(parts[0]) ?? -1, parts.count > 1 ? parts[1] : "invalid")
    }

    /// Returns the Go heap freed by the last batch to the system at once (debug.FreeOSMemory).
    /// Profile checks and probes each build a whole Xray instance; without this the pages stayed
    /// in the footprint until the scavenger slowly released them.
    static func trim() { TrimMemory() }

    /// The categories of the geo files, a line each: "ip\tru\t23361", "site\tgoogle\t1068\tads,cn".
    static func geoIndex() -> String? { geo.withCString { text(GeoIndex(UnsafeMutablePointer(mutating: $0))) } }

    enum RuleKind: Int { case invalid, domain, address }

    /// Where a routing rule belongs. The core decides, so the app accepts exactly what will work.
    static func ruleKind(_ rule: String) -> RuleKind {
        let kind = rule.withCString { WaevueCore.RuleKind(UnsafeMutablePointer(mutating: $0)) }
        return RuleKind(rawValue: Int(kind)) ?? .invalid
    }

    static func traffic(_ index: Int) -> Int64 { Int64(Traffic(Int32(index))) }
    static func stop() { StopCore() }

    static func logLevel(_ level: Int, access: Bool) { SetLogLevel(Int32(level), access ? 1 : 0) }

    /// Lines after the given sequence number, and the new sequence number.
    static func logs(after: Int64) -> (seq: Int64, lines: [String]) {
        let chunk = text(ReadLogs(after)) ?? "0"
        var lines = chunk.components(separatedBy: "\n")
        let seq = Int64(lines.removeFirst()) ?? after
        return (seq, lines)
    }

    static func clearLogs() { ClearLogs() }

    static func note(_ severity: Int, _ line: String) {
        line.withCString { NoteLog(Int32(severity), UnsafeMutablePointer(mutating: $0)) }
    }
    static func log(_ line: String) { note(2, line) }
    static func error(_ line: String) { note(1, line) }

    /// Log level from the shared settings, as XrayLog.apply on Android.
    static func applyLogSettings() {
        logLevel(max(0, min(4, Prefs.int("logLevel", 2))), access: Prefs.bool("logAccess", false))
    }
}
