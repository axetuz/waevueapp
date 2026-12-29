import SwiftUI

/// Developer mode, the iOS counterpart of the Android dev build's «Диагностика» (DevPanel.java).
/// Always on in Debug builds. In Release it is unlocked by tapping the version line seven times.
enum DevMode {
    static let key = "devMode", monitorKey = "devMonitor"

    static var debugBuild: Bool {
        #if DEBUG
        return true
        #else
        return false
        #endif
    }

    static var enabled: Bool { debugBuild || Prefs.bool(key, false) }
    static var monitor: Bool { enabled && Prefs.bool(monitorKey, false) }
}
