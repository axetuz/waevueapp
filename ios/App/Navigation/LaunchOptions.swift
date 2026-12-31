import Foundation

/// Debug launch arguments (scripts/ios.sh --open and tests). They do nothing in Release:
///   -open <screen>       show a screen without tapping
///   -bench YES           measure the interface, see FrameBench
///   -demo YES            use DemoVpn (read in Vpn)
///   -connect YES         connect two seconds after the launch
///   -legacy YES          draw controls as before iOS 26 (read in Surface)
///   -keychainProbe YES   print the keychain state and the device id's hash
enum LaunchOptions {
    @MainActor static func apply(_ router: Router, _ model: AppModel) {
        #if DEBUG
        let options = UserDefaults.standard
        if options.bool(forKey: "keychainProbe") { probeKeychain() }
        if options.bool(forKey: "bench") { Task { await FrameBench.shared.run(router, model) } }
        if options.bool(forKey: "connect") {
            Task {
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                await model.vpn.start()
            }
        }
        if let name = options.string(forKey: "open") { open(name, router) }
        #endif
    }

    #if DEBUG
    private static func open(_ name: String, _ router: Router) {
        let pages: [String: [Route]] = [
            "settings": [.settings], "dev": [.settings, .dev], "http": [.settings, .dev, .http],
            "live": [.settings, .liveActivity], "update": [.settings, .appUpdate],
            "protection": [.settings, .protection],
            "ondemand": [.settings, .protection, .onDemand], "login": [.login], "forgot": [.login, .forgot],
            "register": [.login, .registration]]
        switch name {
        case "servers": router.tab = .servers
        case "profile": router.tab = .profile
        default: if let path = pages[name] { router.path = path }
        }
    }

    private static func probeKeychain() {
        let id = (try? SubscriptionDevice.deviceId()).map { String(Hash.sha256($0).prefix(12)) } ?? "error"
        let text = "KEYCHAIN_PROBE status=\(Keychain.probe()) shared=\(Keychain.sharedGroup)\n"
            + "DEVICE_PROBE id=\(id) ua=\(DeviceInfo.userAgent)\n"
        FileHandle.standardError.write(Data(text.utf8))
    }
    #endif
}
