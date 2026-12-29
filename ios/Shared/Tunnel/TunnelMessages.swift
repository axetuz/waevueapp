import CryptoKit
import Foundation

/// Messages between the app and the packet tunnel provider (sendProviderMessage).
struct TunnelRequest: Codable {
    enum Command: String, Codable { case status, logs, clearLogs, logLevel, reconnect, measure, netcheck }
    var command: Command
    var after: Int64? = nil
    var targets: [NetTarget]? = nil
}

/// The same states as TunnelService on Android.
enum TunnelState: Int, Codable { case off = 0, starting, running, blocked, stopping }

struct TunnelStatus: Codable, Equatable {
    var state: TunnelState = .off
    var switching = false
    var current: String?
    var currentCode: String?
    var exitIp: String?
    var exitCountry: String?
    var ping = -1
    var down: Int64 = 0
    var up: Int64 = 0
    var error: String?
    var ipv6: Bool?
    var measuring = false
    /// Load of the extension process, for the developer diagnostics.
    var memory: Int64 = -1
    var cpu: Double = 0
    var threads = -1
}

struct LogChunk: Codable {
    var seq: Int64
    var lines: [String]
}
