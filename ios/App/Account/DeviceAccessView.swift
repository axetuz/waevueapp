import SwiftUI

/// MainActivity.deviceAccess: consent before the subscription receives a device id.
struct DeviceAccessView: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var membership: Membership
    @EnvironmentObject private var servers: ServerList
    @Environment(\.router) private var router

    var body: some View {
        let device = membership.device
        let enable = !(device?.allowed ?? false)
        Page(title: enable ? "Регистрация устройства" : "Отключить HWID?") {
            if let device {
                Note(enable ? "Для подписки на \(device.host) нужен идентификатор устройства. При обновлении отправим HWID для этого аккаунта и название ОС. Устройство может занять место в лимите подписки."
                     : "Отправка HWID прекратится. Запись об устройстве останется в личном кабинете.")
                WideButton(title: enable ? "Зарегистрировать" : "Отключить", enabled: !servers.loading) {
                    guard membership.device == device else { return }
                    model.permitDevice(enable)
                    router.pop()
                }
            } else {
                Note("Подписка не запрашивает идентификатор устройства.")
            }
        }
    }
}
