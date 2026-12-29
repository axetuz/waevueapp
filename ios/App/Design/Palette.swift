import SwiftUI

/// Colors and controls of the Android design (Ui.java, Submenu.java).
enum Palette {
    static let paper = Color(white: 0.851)          // 0xffd9d9d9
    static let dark = Color(white: 0.047)           // 0xff0c0c0c
    static let panel = Color(red: 0.118, green: 0.118, blue: 0.125)
    static let row = Color(white: 0.133)            // 0xff222222
    /// A plain button or list row before iOS 26.
    static let control = Color(red: 0.22, green: 0.22, blue: 0.227)
    static let muted = Color(white: 0.6)
    static let red = Color(red: 1, green: 0.42, blue: 0.4)
    static let green = Color(red: 0.678, green: 0.949, blue: 0.749) // 0xffadf2bf
}

/// Icon sizes of the iOS version, larger than the Android ones.
enum IconSize {
    static let row: CGFloat = 23
    static let tab: CGFloat = 26
    static let small: CGFloat = 17
}
