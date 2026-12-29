import Foundation

/// A country row as the lists show it.
struct ServerEntry: Equatable {
    let name: String
    let code: String
    var flag: String { Subscription.flag(code) }
}
