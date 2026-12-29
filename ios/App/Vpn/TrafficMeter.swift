import Foundation

/// Numbers of the running session that change at every poll. They are published apart from Vpn, so
/// a tick redraws only the views that show them and not every screen that knows about the VPN.
@MainActor
final class TrafficMeter: ObservableObject {
    struct Reading: Equatable {
        var down: Int64 = 0, up: Int64 = 0
        /// Load of the extension process, for the developer diagnostics.
        var memory: Int64 = -1, cpu: Double = 0, threads = -1

        var total: Int64 { down + up }
    }

    @Published private(set) var reading = Reading()

    func show(_ next: Reading) {
        if next != reading { reading = next }
    }
}

extension TunnelStatus {
    var reading: TrafficMeter.Reading {
        .init(down: down, up: up, memory: memory, cpu: cpu, threads: threads)
    }

    /// The status without the numbers that TrafficMeter publishes.
    var settled: TunnelStatus {
        var copy = self
        copy.down = 0
        copy.up = 0
        copy.memory = -1
        copy.cpu = 0
        copy.threads = -1
        return copy
    }
}
