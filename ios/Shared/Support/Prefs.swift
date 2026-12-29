import Foundation

/// The same keys and defaults as the Android "settings" preferences.
enum Prefs {
    static var d: UserDefaults { Shared.defaults }

    static func bool(_ key: String, _ fallback: Bool) -> Bool {
        d.object(forKey: key) == nil ? fallback : d.bool(forKey: key)
    }
    static func int(_ key: String, _ fallback: Int) -> Int {
        d.object(forKey: key) == nil ? fallback : d.integer(forKey: key)
    }
    static func string(_ key: String, _ fallback: String = "") -> String {
        d.string(forKey: key) ?? fallback
    }
    static func set(_ value: Any?, _ key: String) {
        if let value { d.set(value, forKey: key) } else { d.removeObject(forKey: key) }
    }

    static let auto = "autoServer", autoChosen = "autoChosen", selected = "selectedServer"
    static let update = "autoUpdate", ping = "pingMode", ads = "ads", mtuKey = "mtu"

    static var mtu: Int {
        let value = int(mtuKey, 1400)
        return (1280...1500).contains(value) ? value : 1400
    }
    /// The automatic row is chosen and the feature is on.
    static var automatic: Bool { !bool("cascadeEnabled", false) && bool(auto, true) && bool(autoChosen, true) }
}
