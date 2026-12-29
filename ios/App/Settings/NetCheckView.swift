import SwiftUI

struct NetCheckView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.router) private var router

    var body: some View {
        Page(title: "Проверка доступности сети") {
            Note(NetCheck.agreement)
            WideButton(title: "Согласен, участвовать") {
                NetCheck.accept()
                router.pop()
                model.runNetCheck()
            }
        }
    }
}
