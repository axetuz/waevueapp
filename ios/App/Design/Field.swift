import SwiftUI

/// A text field of a form. A secure one has an eye that shows what was typed, one with hints has a Tab button.
struct Field: View {
    let hint: String
    @Binding var text: String
    var secure = false
    var content: UITextContentType?
    var keyboard: UIKeyboardType = .default
    /// Tells the page whether the field has the keyboard.
    var typing: Binding<Bool>?
    /// Completes the text: the button in the field and the Tab key of a connected keyboard.
    var tab: (() -> Void)?
    @State private var revealed = false
    @FocusState private var focused: Bool

    var body: some View {
        SwiftUI.Group {
            if secure && !revealed { SecureField(hint, text: $text) } else { TextField(hint, text: $text) }
        }
        .focused($focused)
        .onChange(of: focused) { typing?.wrappedValue = $0 }
        .onTab(tab)
        .submitLabel(tab == nil ? .return : .done)
        .textContentType(content)
        .keyboardType(keyboard)
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .font(.system(size: 16))
        // The same space on both sides keeps centred text in the middle.
        .padding(.leading, secure ? 48 : 14)
        .padding(.trailing, secure || tab != nil ? 48 : 14)
        .frame(minHeight: 52)
        .overlay(alignment: .trailing) {
            if secure { eye } else if let tab { complete(tab) }
        }
        .glass(RoundedRectangle(cornerRadius: 16, style: .continuous), interactive: false)
        .padding(.top, 10)
    }

    private func complete(_ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: "arrow.right.to.line")
                .font(.system(size: 17)).foregroundStyle(Palette.muted)
                .frame(width: 48, height: 52).contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel("Дополнить")
    }

    private var eye: some View {
        Button {
            // The two kinds of field are different views: the keyboard stays only if the new one is focused.
            let active = focused
            revealed.toggle()
            if active { DispatchQueue.main.async { focused = true } }
        } label: {
            Image(systemName: revealed ? "eye.slash" : "eye")
                .font(.system(size: 17)).foregroundStyle(Palette.muted)
                .frame(width: 48, height: 52).contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(revealed ? "Скрыть пароль" : "Показать пароль")
    }
}

private extension View {
    /// The Tab key of a connected keyboard. Before iOS 17 there is only the button.
    @ViewBuilder func onTab(_ action: (() -> Void)?) -> some View {
        if #available(iOS 17.0, *), let action {
            onKeyPress(.tab) {
                action()
                return .handled
            }
        } else {
            self
        }
    }
}
