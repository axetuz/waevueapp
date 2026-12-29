import ActivityKit
import Foundation

/// Talks to ActivityKit away from the main thread: listing and starting activities are calls to
/// another process that took up to 65 ms, a visible stutter in the connection animation.
/// Commands run one by one, and only the latest waiting one matters.
@available(iOS 16.1, *)
final class ActivityPresenter {
    typealias Content = ConnectionActivityAttributes.ContentState

    enum Command {
        case show(Content), end
    }

    private let commands: AsyncStream<Command>.Continuation

    init() {
        var continuation: AsyncStream<Command>.Continuation!
        let stream = AsyncStream(Command.self, bufferingPolicy: .bufferingNewest(1)) { continuation = $0 }
        commands = continuation
        Task.detached(priority: .utility) {
            for await command in stream {
                switch command {
                case .show(let content): await Self.show(content)
                case .end: await Self.end()
                }
            }
        }
    }

    deinit { commands.finish() }

    func send(_ command: Command) { commands.yield(command) }

    private static func show(_ content: Content) async {
        let stale = Date().addingTimeInterval(15 * 60)
        if let current = Activity<ConnectionActivityAttributes>.activities.first {
            if #available(iOS 16.2, *) {
                await current.update(ActivityContent(state: content, staleDate: stale))
            } else {
                await current.update(using: content)
            }
            return
        }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        do {
            if #available(iOS 16.2, *) {
                _ = try Activity.request(attributes: ConnectionActivityAttributes(),
                                         content: ActivityContent(state: content, staleDate: stale))
            } else {
                _ = try Activity.request(attributes: ConnectionActivityAttributes(), contentState: content)
            }
        } catch {
            Core.log("Live-активность не запущена: \(error.localizedDescription)")
        }
    }

    private static func end() async {
        for activity in Activity<ConnectionActivityAttributes>.activities {
            if #available(iOS 16.2, *) {
                await activity.end(nil, dismissalPolicy: .immediate)
            } else {
                await activity.end(dismissalPolicy: .immediate)
            }
        }
    }
}
