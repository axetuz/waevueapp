import SwiftUI

/// Samples the load of the app for the diagnostics and the monitor: CPU every tick, storage rarely.
@MainActor
final class DevStats: ObservableObject {
    static let shared = DevStats()
    struct Sample {
        var cpu: Double = 0, memory: Int64 = -1, threads = -1
        var storage: Int64 = -1, free: Int64 = -1
    }
    @Published private(set) var app = Sample()
    @Published private(set) var peakMemory: Int64 = 0
    private let metrics = Metrics()
    private var timer: Timer?
    private var users = 0
    private var lastStorage = Date.distantPast
    private let queue = DispatchQueue(label: "app.waevue.devstats", qos: .utility)

    /// Views that show the numbers call start on appear and stop on disappear; sampling runs only while one is visible.
    func start() {
        users += 1
        guard timer == nil else { return }
        sample()
        timer = Timer.scheduledTimer(withTimeInterval: 1.5, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.sample() }
        }
    }

    func stop() {
        users = max(0, users - 1)
        if users == 0 { timer?.invalidate(); timer = nil }
    }

    private func sample() {
        let storage = Date().timeIntervalSince(lastStorage) > 20
        if storage { lastStorage = Date() }
        let metrics = self.metrics
        queue.async {
            var next = Sample(cpu: metrics.cpu(), memory: Metrics.memory(), threads: Metrics.threads())
            if storage { next.storage = Metrics.storage(); next.free = Metrics.freeSpace() }
            DispatchQueue.main.async {
                if !storage { next.storage = self.app.storage; next.free = self.app.free }
                self.app = next
                self.peakMemory = max(self.peakMemory, next.memory)
            }
        }
    }

    static func percent(_ value: Double) -> String { String(format: "%.0f %%", value) }
}
