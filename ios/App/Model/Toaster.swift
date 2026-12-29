import Foundation

/// Short messages at the bottom of the screen.
@MainActor
final class Toaster: ObservableObject {
    struct Message: Equatable {
        let id = UUID()
        let text: String
        /// The page that a tap opens.
        let route: Route?
    }

    @Published private(set) var message: Message?

    func show(_ text: String, opens route: Route? = nil) {
        let next = Message(text: text, route: route)
        message = next
        DispatchQueue.main.asyncAfter(deadline: .now() + (route == nil ? 3 : 6)) { [weak self] in
            if self?.message == next { self?.message = nil }
        }
    }

    func hide() { message = nil }
}
