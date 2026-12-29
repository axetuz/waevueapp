import Foundation

/// Last measured ping by server name, -1 when the server did not answer. Shared with the extension.
enum Pings {
    private static let key = "pings"
    private static let lock = NSLock()

    static func all() -> [String: Int] {
        (Prefs.d.dictionary(forKey: key) as? [String: Int]) ?? [:]
    }
    static func get(_ name: String) -> Int? { all()[name] }
    static func put(_ name: String, _ ms: Int) {
        lock.lock()
        defer { lock.unlock() }
        var map = all()
        map[name] = ms
        Prefs.set(map, key)
    }
    static func clear() { Prefs.set(nil, key) }
}
