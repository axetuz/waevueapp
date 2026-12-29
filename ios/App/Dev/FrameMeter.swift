import QuartzCore

/// Counts the frames the app really shows, for the statistics monitor. Runs only while it is open.
@MainActor
final class FrameMeter: NSObject, ObservableObject {
    /// Frames per second and the longest wait for a frame over the last second.
    @Published private(set) var fps = 0
    @Published private(set) var worst = 0

    private var link: CADisplayLink?
    private var last: CFTimeInterval = 0, since: CFTimeInterval = 0, longest: CFTimeInterval = 0
    private var frames = 0

    func start() {
        guard link == nil else { return }
        let link = CADisplayLink(target: self, selector: #selector(tick))
        // Ask for the full rate of ProMotion screens, otherwise the counter itself is limited to 60.
        link.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
        link.add(to: .main, forMode: .common)
        self.link = link
    }

    func stop() {
        link?.invalidate()
        link = nil
        (last, since, longest, frames) = (0, 0, 0, 0)
    }

    @objc private func tick(_ link: CADisplayLink) {
        let now = link.timestamp
        if last == 0 { last = now; since = now; return }
        frames += 1
        longest = max(longest, now - last)
        last = now
        guard now - since >= 1 else { return }
        fps = Int((Double(frames) / (now - since)).rounded())
        worst = Int((longest * 1000).rounded())
        (since, longest, frames) = (now, 0, 0)
    }
}
