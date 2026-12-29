import ActivityKit
import SwiftUI
import WidgetKit

@main
struct WaevueWidgets: WidgetBundle {
    var body: some Widget {
        if #available(iOS 16.1, *) {
            ConnectionActivityWidget()
        }
    }
}

@available(iOS 16.1, *)
struct ConnectionActivityWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: ConnectionActivityAttributes.self) { context in
            LockScreenView(state: context.state)
                .activityBackgroundTint(Color.black.opacity(0.78))
                .activitySystemActionForegroundColor(.white)
        } dynamicIsland: { context in
            let state = context.state
            return DynamicIsland {
                // The side regions are narrow: only the flag and the timer go there; the status, the server
                // and the traffic go below, aligned left.
                DynamicIslandExpandedRegion(.leading) {
                    Text(state.showServer ? state.flag : "🛡").font(.system(size: 30))
                        .frame(maxHeight: .infinity, alignment: .center)
                        .padding(.leading, 6)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    if state.showTimer && state.phase == .connected {
                        Text(timerInterval: state.since...Date.distantFuture, countsDown: false)
                            .font(.system(size: 15, weight: .semibold).monospacedDigit())
                            .multilineTextAlignment(.trailing)
                            .lineLimit(1).minimumScaleFactor(0.7)
                            .frame(maxWidth: 70, maxHeight: .infinity, alignment: .trailing)
                            .padding(.trailing, 6)
                    }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 3) {
                        PhaseLabel(phase: state.phase).font(.system(size: 14, weight: .semibold))
                            .lineLimit(1).minimumScaleFactor(0.75)
                        if state.showServer {
                            Text(state.server).font(.system(size: 15, weight: .semibold))
                                .lineLimit(1).minimumScaleFactor(0.8)
                        }
                        Details(state: state).font(.system(size: 13)).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 6)
                }
            } compactLeading: {
                Text(state.showServer ? state.flag : "🛡").font(.system(size: 15))
            } compactTrailing: {
                if state.showTimer && state.phase == .connected {
                    Text(timerInterval: state.since...Date.distantFuture, countsDown: false)
                        .font(.system(size: 14, weight: .medium).monospacedDigit())
                        .multilineTextAlignment(.trailing)
                        .lineLimit(1).minimumScaleFactor(0.7)
                        .frame(width: 46)
                } else {
                    Image(systemName: state.phase == .connected ? "lock.fill" : "arrow.triangle.2.circlepath")
                        .foregroundStyle(state.phase == .connected ? .green : .orange)
                }
            } minimal: {
                Image(systemName: "lock.fill").foregroundStyle(state.phase == .connected ? .green : .orange)
            }
        }
    }
}

@available(iOS 16.1, *)
private struct LockScreenView: View {
    let state: ConnectionActivityAttributes.ContentState

    var body: some View {
        HStack(spacing: 12) {
            Text(state.showServer ? state.flag : "🛡").font(.system(size: 34))
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(state.showServer ? state.server : "Waevue").font(.system(size: 17, weight: .semibold))
                        .lineLimit(1).minimumScaleFactor(0.8)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    if state.showTimer && state.phase == .connected {
                        Text(timerInterval: state.since...Date.distantFuture, countsDown: false)
                            .font(.system(size: 17, weight: .semibold).monospacedDigit())
                            .multilineTextAlignment(.trailing)
                            .lineLimit(1)
                            .frame(width: 76, alignment: .trailing)
                    }
                }
                PhaseLabel(phase: state.phase).font(.system(size: 13, weight: .medium))
                    .lineLimit(1).minimumScaleFactor(0.8)
                Details(state: state).font(.system(size: 13)).foregroundStyle(.white.opacity(0.7))
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
    }
}

@available(iOS 16.1, *)
private struct PhaseLabel: View {
    let phase: ConnectionActivityAttributes.ContentState.Phase
    var body: some View {
        switch phase {
        case .connected: Label("Подключено", systemImage: "lock.fill").foregroundStyle(.green)
        case .connecting: Label("Подключение…", systemImage: "arrow.triangle.2.circlepath").foregroundStyle(.orange)
        case .switching: Label("Смена сервера", systemImage: "arrow.left.arrow.right").foregroundStyle(.orange)
        case .blocked: Label("Трафик заблокирован", systemImage: "exclamationmark.shield").foregroundStyle(.red)
        }
    }
}

@available(iOS 16.1, *)
private struct Details: View {
    let state: ConnectionActivityAttributes.ContentState
    var body: some View {
        let parts = [
            state.showTraffic ? "↓ \(ActivityFormat.bytes(state.down))  ↑ \(ActivityFormat.bytes(state.up))" : nil,
            state.showPing && state.ping > 0 ? "\(state.ping) мс" : nil,
        ].compactMap { $0 }
        if !parts.isEmpty { Text(parts.joined(separator: " · ")).lineLimit(1).minimumScaleFactor(0.8) }
    }
}
