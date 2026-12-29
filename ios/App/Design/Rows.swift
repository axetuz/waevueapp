import SwiftUI

/// One row of a group: icon, title, detail and something at the end.
struct RowLabel<End: View>: View {
    let icon: String?
    let title: String
    var detail: String?
    @ViewBuilder var end: End
    var body: some View {
        HStack(spacing: 14) {
            if let icon {
                Image(systemName: icon).font(.system(size: IconSize.row, weight: .regular))
                    .symbolRenderingMode(.hierarchical).frame(width: 32)
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.system(size: 16, weight: .medium))
                if let detail, !detail.isEmpty {
                    Text(detail).font(.system(size: 13)).foregroundStyle(Palette.muted)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            end
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .frame(minHeight: 58)
        .contentShape(Rectangle())
    }
}

/// A row that opens a page.
struct LinkRow<Destination: Hashable>: View {
    let icon: String?
    let title: String
    var detail: String?
    let value: Destination
    var body: some View {
        NavigationLink(value: value) {
            RowLabel(icon: icon, title: title, detail: detail) {
                Image(systemName: "chevron.right").foregroundStyle(Palette.muted)
            }
        }
        .buttonStyle(PressStyle())
    }
}

struct ActionRow: View {
    let icon: String?
    let title: String
    var detail: String?
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            RowLabel(icon: icon, title: title, detail: detail) {
                Image(systemName: "chevron.right").foregroundStyle(Palette.muted)
            }
        }
        .buttonStyle(PressStyle())
    }
}

struct ToggleRow: View {
    let icon: String?
    let title: String
    var detail: String?
    @Binding var isOn: Bool
    var body: some View {
        RowLabel(icon: icon, title: title, detail: detail) {
            Toggle("", isOn: $isOn).labelsHidden().tint(Color(red: 0.286, green: 0.682, blue: 0.475))
        }
        .accessibilityElement(children: .combine)
    }
}

/// Radio choices, as Submenu.choices.
struct Choices: View {
    let options: [String]
    let selected: Int
    let pick: (Int) -> Void
    var body: some View {
        Panel {
            ForEach(options.indices, id: \.self) { i in
                if i > 0 { Rule(inset: 16) }
                Button { pick(i) } label: {
                    RowLabel(icon: nil, title: options[i]) {
                        if i == selected { Image(systemName: "checkmark").foregroundStyle(.white) }
                    }
                }
                .buttonStyle(PressStyle())
                .accessibilityAddTraits(i == selected ? .isSelected : [])
            }
        }
    }
}
