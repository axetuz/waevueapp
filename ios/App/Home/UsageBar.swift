import SwiftUI

/// Dashed outline with the remaining share filled from the right, as in the first design.
struct UsageBar: View {
    let caption: String
    let fill: Double

    var body: some View {
        GeometryReader { geo in
            ZStack {
                RoundedRectangle(cornerRadius: 21)
                    .inset(by: 1.5)
                    .stroke(Palette.paper, style: StrokeStyle(lineWidth: 3, dash: [20, 8]))
                Text(caption).foregroundStyle(.white)
                ZStack {
                    RoundedRectangle(cornerRadius: 21).fill(Palette.paper)
                    Text(caption).foregroundStyle(Color(white: 0.15))
                }
                .mask(alignment: .trailing) {
                    Rectangle().frame(width: geo.size.width * max(0, min(1, fill)))
                }
            }
            .font(.system(size: 15, weight: .bold))
            .lineLimit(1)
            .minimumScaleFactor(0.8)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(caption)
    }
}
