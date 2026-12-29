import Foundation

/// The API client and the queue its calls run on, one at a time, away from the main thread.
enum Backend {
    static let api = WaevueApi()
    static let queue = DispatchQueue(label: "app.waevue.worker")

    /// Removes the session and the cached servers from the device.
    static func clearAccountFiles() throws {
        guard Vault.remove(Vault.account) else { throw Http.Failure() }
        WaevueApi.clear()
    }
}
