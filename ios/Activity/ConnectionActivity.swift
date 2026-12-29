import ActivityKit
import Foundation

/// The Live Activity of a VPN session, shared by the app (which starts and updates it) and the widget extension (which draws it).
/// The options live in the content state, so a change in settings shows up at the next update.
@available(iOS 16.1, *)
struct ConnectionActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        enum Phase: String, Codable { case connecting, connected, switching, blocked }
        var phase: Phase
        var server: String
        var flag: String
        var since: Date
        var down: Int64
        var up: Int64
        var ping: Int
        var showServer: Bool
        var showTraffic: Bool
        var showTimer: Bool
        var showPing: Bool
    }
}

/// Settings of the Live Activity, kept with the app's other settings.
enum ActivityPrefs {
    static let enabled = "activityEnabled", server = "activityServer", traffic = "activityTraffic"
    static let timer = "activityTimer", ping = "activityPing"
    static let options: [(key: String, title: String, fallback: Bool)] = [
        (server, "Страна и сервер", true),
        (timer, "Время подключения", true),
        (traffic, "Трафик за сеанс", true),
        (ping, "Пинг", false),
    ]
}

enum ActivityFormat {
    static func bytes(_ value: Int64) -> String {
        ByteCountFormatter.string(fromByteCount: max(0, value), countStyle: .binary)
    }
}
