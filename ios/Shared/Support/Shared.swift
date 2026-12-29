import Foundation

/// Values shared by the app and the packet tunnel extension. They come from Info.plist,
/// which takes them from Config.xcconfig.
enum Shared {
    private static func info(_ key: String) -> String? {
        let value = Bundle.main.object(forInfoDictionaryKey: key) as? String
        return value?.isEmpty == false ? value : nil
    }

    static let appGroup = info("WaevueAppGroup") ?? "group.app.waevue"
    /// Full keychain access group, team prefix included.
    static let keychainGroup = info("WaevueKeychainGroup")
    static let tunnelBundle = info("WaevueTunnelBundle") ?? "app.waevue.ios.tunnel"
    static let version = info("CFBundleShortVersionString") ?? "1.8.0"
    /// API base without a trailing slash and with /api/v1, as the Android client builds it.
    static let api: String = {
        var base = info("WaevueAPIURL") ?? ""
        while base.hasSuffix("/") { base.removeLast() }
        if base.hasSuffix("/api/v1") { base.removeLast("/api/v1".count) }
        return base + "/api/v1"
    }()

    static let defaults = UserDefaults(suiteName: appGroup) ?? .standard

    static var container: URL {
        if let url = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroup) { return url }
        return fallback
    }

    /// Without the App Group (a build for a free Apple ID): the app's own Application Support,
    /// which iOS does not create until asked.
    private static let fallback: URL = {
        let url = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }()
}
