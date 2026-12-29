import SwiftUI

/// One country of the list. Equatable, so a new ping or selection redraws only the rows it changed.
struct ServerRow: View, Equatable {
    let flag: String, name: String
    /// Milliseconds, -1 when the server did not answer, nil when it was not measured.
    let ping: Int?
    let selected: Bool
    let action: () -> Void

    static func == (a: ServerRow, b: ServerRow) -> Bool {
        a.flag == b.flag && a.name == b.name && a.ping == b.ping && a.selected == b.selected
    }

    private static let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)

    var body: some View {
        Button(action: action) {
            HStack {
                Text(flag + "   " + name).font(.system(size: 17, weight: .medium))
                    .foregroundStyle(selected ? Palette.dark : .white)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if let ping {
                    Text(ping > 0 ? "\(ping) мс" : "нет ответа").font(.system(size: 13, weight: .medium))
                        .foregroundStyle(selected ? Palette.dark : Self.color(ping))
                        .padding(.leading, 8)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .frame(minHeight: 58)
            .contentShape(Self.shape)
            .glass(Self.shape, tint: selected ? Palette.paper : nil)
        }
        .buttonStyle(PressStyle())
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private static func color(_ ping: Int) -> Color {
        switch ping {
        case ...0: return Color(red: 1, green: 0.604, blue: 0.592)
        case ..<150: return Color(red: 0.447, green: 0.89, blue: 0.635)
        case ..<400: return Color(red: 0.902, green: 0.816, blue: 0.416)
        default: return Color(red: 1, green: 0.69, blue: 0.439)
        }
    }
}
