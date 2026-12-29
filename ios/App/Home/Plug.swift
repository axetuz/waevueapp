import SwiftUI

/// Two plug halves at 45°. progress 1 joins them.
struct Plug: Shape {
    var progress: Double
    var animatableData: Double {
        get { progress }
        set { progress = newValue }
    }

    func path(in rect: CGRect) -> Path {
        var path = Path()
        let gap = 3.9 * (1 - progress)
        for half in 0..<2 {
            var part = Path()
            part.move(to: CGPoint(x: -17 + gap, y: 0))
            part.addLine(to: CGPoint(x: -9, y: 0))
            part.move(to: CGPoint(x: 0, y: -5))
            part.addLine(to: CGPoint(x: -4, y: -5))
            part.addCurve(to: CGPoint(x: -4, y: 5), control1: CGPoint(x: -11, y: -5), control2: CGPoint(x: -11, y: 5))
            part.addLine(to: CGPoint(x: 0, y: 5))
            part.closeSubpath()
            if half == 0 && gap > 0.4 {
                let pin = min(3.6, gap * 2)
                part.move(to: CGPoint(x: 0, y: -2))
                part.addLine(to: CGPoint(x: pin, y: -2))
                part.move(to: CGPoint(x: 0, y: 2))
                part.addLine(to: CGPoint(x: pin, y: 2))
            }
            let turn = CGAffineTransform(translationX: -gap, y: 0)
                .concatenating(CGAffineTransform(rotationAngle: half == 0 ? 0 : .pi))
            path.addPath(part, transform: turn)
        }
        let place = CGAffineTransform(rotationAngle: -.pi / 4)
            .concatenating(CGAffineTransform(scaleX: rect.width / 32, y: rect.height / 32))
            .concatenating(CGAffineTransform(translationX: rect.midX, y: rect.midY))
        return path.applying(place)
    }
}
