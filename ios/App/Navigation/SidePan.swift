import UIKit
import UIKit.UIGestureRecognizerSubclass

/// A sideways pan that also understands a swipe delivered in one piece. While the main thread is busy
/// the touches of a quick swipe pile up and arrive together: UIKit then reports neither the speed nor
/// the way covered before the recognition. This keeps both from the touches themselves.
final class SidePan: UIPanGestureRecognizer {
    /// The first few points go to telling a swipe from a tap.
    private static let slop: CGFloat = 10
    private weak var finger: UITouch?
    private var down = (point: CGPoint.zero, time: TimeInterval(0))
    private var last = (point: CGPoint.zero, time: TimeInterval(0))

    /// Where the movement goes: right and down are positive.
    var heading: CGPoint {
        let way = CGPoint(x: last.point.x - down.point.x, y: last.point.y - down.point.y)
        return way == .zero ? velocity(in: view) : way
    }

    /// The way of the finger to the side, without the slop.
    var distance: CGFloat {
        let way = last.point.x - down.point.x
        return way > 0 ? max(0, way - Self.slop) : min(0, way + Self.slop)
    }

    /// Points per second to the side; the average of the whole touch when UIKit has nothing to measure by.
    var speed: CGFloat {
        let measured = velocity(in: view).x, lasted = last.time - down.time
        guard measured == 0, lasted > 0, lasted < 0.3 else { return measured }
        return (last.point.x - down.point.x) / CGFloat(lasted)
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        if finger == nil, let touch = touches.first {
            finger = touch
            down = (touch.location(in: view), touch.timestamp)
            last = down
        }
        super.touchesBegan(touches, with: event)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) {
        note(touches)
        super.touchesMoved(touches, with: event)
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) {
        note(touches)
        super.touchesEnded(touches, with: event)
    }

    override func reset() {
        super.reset()
        finger = nil
    }

    private func note(_ touches: Set<UITouch>) {
        if let finger, touches.contains(finger) { last = (finger.location(in: view), finger.timestamp) }
    }
}
