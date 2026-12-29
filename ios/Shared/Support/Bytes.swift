import Foundation

enum Bytes {
    static func format(_ bytes: Int64) -> String {
        if bytes < 1024 { return "\(bytes) Б" }
        if bytes < 1_048_576 { return "\(bytes / 1024) КБ" }
        if bytes < 1_073_741_824 { return String(format: "%.1f МБ", Double(bytes) / 1_048_576) }
        return String(format: "%.2f ГБ", Double(bytes) / 1_073_741_824)
    }
}
