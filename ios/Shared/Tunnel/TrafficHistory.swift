import CryptoKit
import Foundation

/// The extension adds traffic, the app draws it.
enum TrafficHistory {
    static let days = 18 * 7
    /// Set by the app for the signed-in account, nil without one.
    static let ownerKey = "historyOwner"

    static func file(user: String) -> String {
        "usage-" + Hash.sha256(user).prefix(32)
    }

    private static func today() -> Int { Int(floor(Date().timeIntervalSince1970 / 86400 + Double(TimeZone.current.secondsFromGMT()) / 86400)) }

    /// Daily totals, oldest first.
    static func read(owner: String?) -> [Int64] {
        guard let owner else { return Array(repeating: 0, count: days) }
        let store = Prefs.d.dictionary(forKey: owner) as? [String: Int64] ?? [:]
        let now = today()
        return (0..<days).map { store[String(now - days + 1 + $0)] ?? 0 }
    }

    /// Adds traffic since the previous call of this session.
    final class Recorder {
        private var previous: Int64 = 0
        private let owner: String?

        init() {
            owner = Prefs.d.string(forKey: TrafficHistory.ownerKey)
            guard let owner else { return }
            let oldest = TrafficHistory.today() - TrafficHistory.days + 1
            var store = Prefs.d.dictionary(forKey: owner) as? [String: Int64] ?? [:]
            store = store.filter { (Int($0.key) ?? 0) >= oldest }
            Prefs.set(store, owner)
        }

        func save(_ total: Int64) {
            guard let owner, total > previous else { return }
            let date = String(TrafficHistory.today())
            var store = Prefs.d.dictionary(forKey: owner) as? [String: Int64] ?? [:]
            store[date, default: 0] += total - previous
            previous = total
            Prefs.set(store, owner)
        }
    }
}
