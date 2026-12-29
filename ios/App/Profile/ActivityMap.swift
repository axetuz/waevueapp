import SwiftUI

/// 18 weeks by 7 days, brighter for more traffic.
struct ActivityMap: View {
    let days: [Int64]
    private static let colors: [UInt32] = [0x1a212b, 0x0f3561, 0x1057a8, 0x1372dc, 0x3087f5, 0x74bfff]
    private static let palette: [Color] = colors.map { rgb in
        let red = Double((rgb >> 16) & 255) / 255
        let green = Double((rgb >> 8) & 255) / 255
        let blue = Double(rgb & 255) / 255
        return Color(red: red, green: green, blue: blue)
    }

    var body: some View {
        let peak = max(1, days.max() ?? 1)
        Canvas { context, size in
            let step = size.width / 18, side = step * 0.84
            for (i, value) in days.enumerated() {
                let rect = CGRect(x: CGFloat(i / 7) * step, y: CGFloat(i % 7) * step, width: side, height: side)
                let level = value == 0 ? 0 : min(5, 1 + Int(4 * (Double(value) / Double(peak)).squareRoot()))
                context.fill(Path(roundedRect: rect, cornerRadius: step * 0.12), with: .color(Self.palette[level]))
            }
        }
        .aspectRatio(18.0 / 7.0, contentMode: .fit)
        .accessibilityLabel("Трафик VPN по дням")
    }
}
