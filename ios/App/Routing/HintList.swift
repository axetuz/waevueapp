import SwiftUI

/// The hints under the rule field.
struct HintList: View {
    let result: Completion
    let typed: String
    let choose: (String) -> Void

    var body: some View {
        if !result.hints.isEmpty {
            Panel {
                ForEach(result.hints.indices, id: \.self) { i in
                    if i > 0 { Rule(inset: 16) }
                    row(result.hints[i])
                }
                if result.more > 0 {
                    Rule(inset: 16)
                    Text("Ещё \(result.more) · продолжайте ввод").font(.system(size: 13)).foregroundStyle(Palette.muted)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 16).padding(.vertical, 10)
                }
            }
        }
    }

    private func row(_ hint: Completion.Hint) -> some View {
        Button { choose(hint.text) } label: {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(marked(hint.text)).font(.system(size: 16))
                    Text(hint.detail).font(.system(size: 13)).foregroundStyle(Palette.muted)
                }
                .lineLimit(1)
                .frame(maxWidth: .infinity, alignment: .leading)
                Text(hint.flag).font(.system(size: 20))
            }
            .foregroundStyle(.white)
            .padding(.horizontal, 16).padding(.vertical, 8)
            .frame(minHeight: 52)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityIdentifier("hint")
        .accessibilityLabel(hint.text + ". " + hint.detail)
    }

    /// The letters that matched are green.
    private func marked(_ text: String) -> AttributedString {
        var name = AttributedString(text)
        var part = typed.trimmed.lowercased().components(separatedBy: ":").last ?? ""
        if part.hasPrefix("!") && text.hasPrefix("geoip:!") { part.removeFirst() }
        let start = text.hasSuffix(":") ? text.startIndex : text.firstIndex(of: ":") ?? text.startIndex
        if !part.isEmpty, let found = text.range(of: part, range: start..<text.endIndex), let range = Range(found, in: name) {
            name[range].foregroundColor = Palette.green
        }
        return name
    }
}
