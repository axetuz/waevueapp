#if DEBUG
import Darwin
import QuartzCore
import SwiftUI

/// Debug only: `-bench YES` at launch switches tabs and pushes pages the way a user does and prints
/// what each step costs the main thread, so a change to the interface can be compared before and after.
@MainActor
final class FrameBench: NSObject {
    static let shared = FrameBench()
    private var link: CADisplayLink?
    private var last: CFTimeInterval = 0
    private var gaps: [Double] = []
    /// Length of one frame of this screen in ms: 8.3 at 120 Hz.
    private var frame = 16.7

    private static func mainThreadTime() -> Double {
        var info = thread_basic_info()
        var count = mach_msg_type_number_t(MemoryLayout<thread_basic_info>.size / MemoryLayout<integer_t>.size)
        let port = pthread_mach_thread_np(pthread_self())
        _ = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                thread_info(port, thread_flavor_t(THREAD_BASIC_INFO), $0, &count)
            }
        }
        return Double(info.user_time.seconds + info.system_time.seconds) * 1000
            + Double(info.user_time.microseconds + info.system_time.microseconds) / 1000
    }

    @objc private func tick(_ link: CADisplayLink) {
        if last > 0 { gaps.append((link.timestamp - last) * 1000) }
        frame = link.duration * 1000
        last = link.timestamp
    }

    private static func find<T: UIView>(_ type: T.Type, in view: UIView?) -> T? {
        guard let view else { return nil }
        if let found = view as? T { return found }
        for child in view.subviews { if let found = find(type, in: child) { return found } }
        return nil
    }

    private static func pages(_ parent: UIViewController?) -> TabPagesController? {
        if let found = parent as? TabPagesController { return found }
        for child in parent?.children ?? [] { if let found = pages(child) { return found } }
        return nil
    }

    /// A finger crossing half of the screen in 0.2 s.
    private func pull(_ pages: TabPagesController, _ way: CGFloat, _ x: CGFloat = 0) {
        guard x < 200 else { return pages.settle(speed: 900 * way) }
        pages.drag(x * way)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.008) { self.pull(pages, way, x + 8) }
    }

    func run(_ router: Router, _ model: AppModel) async {
        let vpn = model.vpn, servers = model.servers
        try? await Task.sleep(nanoseconds: 5_000_000_000)
        link = CADisplayLink(target: self, selector: #selector(tick))
        link?.add(to: .main, forMode: .common)
        await measure("idle", steps: 1, pause: 4) { _ in }
        await measure("tabs", steps: 24, pause: 0.4) { router.tab = [Tab.servers, .home, .profile, .home][$0 % 4] }
        router.tab = .home
        if let pages = Self.pages(UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first?.rootViewController) {
            // Home, profile, home, servers, home.
            for name in ["swipe-tabs", "swipe-tabs-again"] {
                await measure(name, steps: 4, pause: 0.5) { pages.grab(); self.pull(pages, [-1, 1, 1, -1][$0]) }
            }
        }
        if let strip = Self.find(FlagStripView.self, in: UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first) {
            // As many swipes back as forth, so the selection ends where it was.
            var seen = [strip.shownFlag]
            for step in 0..<8 {
                let way: CGFloat = step < 4 ? -1 : 1
                strip.grab()
                for x in stride(from: CGFloat(8), through: 80, by: 8) {
                    strip.drag(x * way)
                    try? await Task.sleep(nanoseconds: 12_000_000)
                }
                strip.release(80 * way)
                try? await Task.sleep(nanoseconds: 550_000_000)
                seen.append(strip.shownFlag)
            }
            FileHandle.standardError.write(Data("BENCH swipes: \(seen.joined(separator: " ")), servers \(servers.count), row \(servers.position)\n".utf8))
        }
        await measure("push", steps: 12, pause: 0.65) { if $0 % 2 == 0 { router.push(.settings) } else { router.pop() } }
        await measure("push-small", steps: 8, pause: 0.65) { if $0 % 2 == 0 { router.push(.logout) } else { router.pop() } }
        if vpn.state == .off { await vpn.start() }
        try? await Task.sleep(nanoseconds: 2_500_000_000)
        await measure("idle-connected", steps: 1, pause: 6) { _ in }
        await measure("tabs-connected", steps: 24, pause: 0.4) { router.tab = [Tab.servers, .home, .profile, .home][$0 % 4] }
        vpn.stop()
        link?.invalidate()
        FileHandle.standardError.write(Data("BENCH done memory=\(Metrics.memory() / 1024 / 1024)MB\n".utf8))
    }

    private func measure(_ name: String, steps: Int, pause: Double, _ step: (Int) -> Void) async {
        gaps = []
        last = 0
        let start = Self.mainThreadTime()
        var worst: [Int] = []
        for i in 0..<steps {
            let from = gaps.count
            step(i)
            try? await Task.sleep(nanoseconds: UInt64(pause * 1_000_000_000))
            worst.append(Int(gaps[from...].max() ?? 0))
        }
        let spent = Self.mainThreadTime() - start
        let late = gaps.filter { $0 > frame * 1.5 }.count
        let fps = Double(gaps.count) / max(0.001, gaps.reduce(0, +) / 1000)
        let line = String(format: "BENCH %@: %.0f fps, main %.1f ms/step, worst gap %.0f ms, late frames %d of %d, by step %@\n",
                          name, fps, spent / Double(steps), gaps.max() ?? 0, late, gaps.count,
                          worst.map(String.init).joined(separator: " "))
        FileHandle.standardError.write(Data(line.utf8))
    }
}
#endif
