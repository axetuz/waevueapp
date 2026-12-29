import Foundation
import UIKit

/// How the app introduces itself: its own User-Agent with the system and the device model,
/// e.g. "Waevue/1.8.0 (iOS 26.2; iPhone17,1)". The subscription also gets the model in x-device-model.
enum DeviceInfo {
    static let system = UIDevice.current.userInterfaceIdiom == .pad ? "iPadOS" : "iOS"
    static let systemVersion = UIDevice.current.systemVersion

    /// The hardware model id ("iPhone17,1"): exact, unlike the marketing name, and not personal.
    static let model: String = {
        if let simulated = ProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"] { return simulated + " Simulator" }
        var info = utsname()
        uname(&info)
        let machine = withUnsafeBytes(of: &info.machine) { raw in
            String(decoding: raw.prefix { $0 != 0 }, as: UTF8.self)
        }
        return machine.isEmpty ? UIDevice.current.model : machine
    }()

    static let userAgent: String = {
        let text = "Waevue/\(Shared.version) (\(system) \(systemVersion); \(model))"
        // Header values must stay printable ASCII.
        return String(text.unicodeScalars.filter { $0.value >= 0x20 && $0.value < 0x7f }.map(Character.init))
    }()
}
