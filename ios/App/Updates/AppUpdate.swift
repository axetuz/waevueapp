import SwiftUI

/// Asks the API whether a newer version is published (GET /app/updates). The app only shows it and
/// opens its link; it never downloads code itself.
@MainActor
final class AppUpdate: ObservableObject {
    static let shared = AppUpdate()
    private static let autoKey = "updateAuto"
    private static let period: TimeInterval = 6 * 3600

    struct Release: Equatable {
        let version: String
        let url: URL?
        let notes: String
        /// Bytes, 0 when the server does not tell.
        let size: Int64
        /// A mandatory release came out after the installed version.
        let required: Bool
    }

    @Published private(set) var available: Release?
    @Published private(set) var checking = false
    @Published private(set) var message: String?
    /// The last answer of the server since the launch.
    private var checked: Date?

    static var automatic: Bool { Prefs.bool(autoKey, true) }
    static var build: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "" }

    static var summary: String {
        if let release = shared.available { return "Доступна \(release.version)" }
        return "Версия \(Shared.version)" + (shared.checked == nil ? "" : " · актуальная")
    }

    /// From the foreground: once after the launch and then at most every six hours.
    func checkIfDue(_ toaster: Toaster) {
        guard Self.automatic, checked.map({ Date().timeIntervalSince($0) >= Self.period }) ?? true else { return }
        check { [weak toaster] release in
            if let release, !release.required { toaster?.show("Доступна новая версия Waevue \(release.version)", opens: .appUpdate) }
        }
    }

    func check(_ done: ((Release?) -> Void)? = nil) {
        guard !checking else { return }
        checking = true
        message = nil
        DispatchQueue.global(qos: .utility).async {
            let result = Result { Self.release(try WaevueApi().appUpdate(version: Shared.version)) }
            DispatchQueue.main.async {
                self.checking = false
                switch result {
                case .success(let release):
                    self.checked = Date()
                    self.available = release
                    self.message = release == nil ? "Установлена последняя версия \(Shared.version)." : nil
                    done?(release)
                case .failure:
                    self.message = "Не удалось проверить обновления. Повторите позже."
                    done?(nil)
                }
            }
        }
    }

    /// The server compares the versions; `latest` also comes when it is already installed.
    nonisolated static func release(_ data: NSDictionary) -> Release? {
        guard data.flag("updateAvailable"), let latest = data.obj("latest") else { return nil }
        let link = URL(string: latest.text("url").trimmed)
        return Release(version: latest.text("version").trimmed, url: link?.scheme == "https" ? link : nil,
                       notes: String(latest.text("notes").trimmed.prefix(10_000)),
                       size: latest.int64("size") ?? 0, required: data.flag("required"))
    }

    static func setAutomatic(_ value: Bool) { Prefs.set(value, autoKey) }
}
