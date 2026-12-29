import SwiftUI

/// The dashed usage bar and the session counters. The only part of the
/// home screen that redraws at every traffic tick.
struct TrafficView: View {
    @EnvironmentObject private var membership: Membership
    @EnvironmentObject private var vpn: Vpn
    @EnvironmentObject private var meter: TrafficMeter

    var body: some View {
        let (down, up) = vpn.traffic
        let usage = caption(down: down, up: up, used: membership.spent, limit: membership.limitBytes)
        VStack(spacing: 8) {
            UsageBar(caption: usage.text, fill: usage.fill)
                .frame(width: 310, height: 42)
            if vpn.active {
                SessionStats(down: down, up: up).transition(.opacity)
            }
        }
    }

    private func caption(down: Int64, up: Int64, used: Int64, limit: Int64) -> (text: String, fill: Double) {
        if used >= 0 && limit > 0 {
            let left = max(0, limit - used)
            return ("осталось \(Bytes.format(left)) из \(Bytes.format(limit))", Double(left) / Double(limit))
        }
        if used >= 0 { return ("израсходовано \(Bytes.format(used))" + (limit == 0 ? " · безлимит" : ""), limit == 0 ? 1 : 0) }
        return ("за сеанс \(Bytes.format(down + up))", 0)
    }
}
