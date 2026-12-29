import SwiftUI

/// Received, total and sent bytes of the session. They rise into place one after another once the
/// connection is up, and fade out together with it.
struct SessionStats: View {
    let down: Int64
    let up: Int64
    @Environment(\.motion) private var motion
    @State private var shown = false

    var body: some View {
        HStack(spacing: 0) {
            metric(0, "arrow.down.to.line", "Получено", down)
            metric(1, "sum", "Всего", down + up)
            metric(2, "arrow.up.to.line", "Отправлено", up)
        }
        .frame(width: 320)
        .onAppear { shown = true }
    }

    private func metric(_ index: Int, _ symbol: String, _ label: String, _ value: Int64) -> some View {
        HStack(spacing: 4) {
            Image(systemName: symbol).font(.system(size: IconSize.small + 2, weight: .semibold))
            Text(Bytes.format(value)).font(.system(size: 16, weight: .bold)).lineLimit(1).minimumScaleFactor(0.7)
        }
        .foregroundStyle(Palette.paper)
        .frame(maxWidth: .infinity, minHeight: 38)
        .opacity(shown ? 1 : 0)
        .offset(y: shown ? 0 : 12)
        .animation(motion ? .easeOut(duration: 0.45).delay(0.15 + 0.08 * Double(index)) : nil, value: shown)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(label) \(Bytes.format(value))")
    }
}
