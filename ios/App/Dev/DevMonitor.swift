import SwiftUI

/// The floating statistics monitor: core state, live speed, traffic, ping, memory and the last request.
struct DevMonitor: View {
    @EnvironmentObject private var vpn: Vpn
    @EnvironmentObject private var meter: TrafficMeter
    @StateObject private var frames = FrameMeter()
    @ObservedObject private var log = HttpLog.shared
    @AppStorage(DevMode.monitorKey, store: Shared.defaults) private var shown = false
    @State private var offset = CGSize(width: 0, height: 0)
    @State private var dragged = CGSize.zero
    @State private var last: (total: Int64, down: Int64, up: Int64, at: Date)?
    @State private var speed: (down: Int64, up: Int64) = (0, 0)
    @ObservedObject private var stats = DevStats.shared
    private let timer = Timer.publish(every: 1.5, on: .main, in: .common).autoconnect()

    var body: some View {
        let labels = ["OFF", "START", "ON", "BLOCK", "STOP"]
        let (down, up) = vpn.traffic
        let status = vpn.status, load = meter.reading
        HStack(alignment: .top, spacing: 4) {
            VStack(alignment: .leading, spacing: 2) {
                Text("DEV · XRAY \(labels[vpn.state.rawValue])\(vpn.switching ? " ⇄" : "")")
                Text("FPS \(frames.fps) · худший кадр \(frames.worst) мс")
                Text("↓ \(Bytes.format(speed.down))/с  ↑ \(Bytes.format(speed.up))/с")
                Text("Σ \(Bytes.format(down + up)) · \(status.ping > 0 ? "\(status.ping) мс" : "-")")
                Text("CPU \(DevStats.percent(stats.app.cpu)) · ОЗУ \(Bytes.format(stats.app.memory))")
                if vpn.state != .off {
                    Text("VPN CPU \(DevStats.percent(load.cpu)) · ОЗУ \(load.memory >= 0 ? Bytes.format(load.memory) : "-")")
                        .foregroundStyle(load.memory > 40 << 20 ? Palette.red : Color(red: 0.62, green: 0.95, blue: 0.8))
                }
                Text("ПЗУ \(stats.app.storage >= 0 ? Bytes.format(stats.app.storage) : "…") · своб. \(stats.app.free >= 0 ? Bytes.format(stats.app.free) : "…")")
                Text("HTTP \(log.paused ? "пауза" : log.latest?.summary ?? "-")").lineLimit(1)
            }
            .font(.system(size: 11, weight: .medium, design: .monospaced))
            .foregroundStyle(Color(red: 0.62, green: 0.95, blue: 0.8))
            .frame(width: 215, alignment: .leading)
            Button { shown = false } label: {
                Image(systemName: "xmark").font(.system(size: 13, weight: .bold)).foregroundStyle(.white)
                    .frame(width: 30, height: 30)
            }
            .accessibilityLabel("Закрыть монитор")
        }
        .padding(.leading, 12).padding(.vertical, 9).padding(.trailing, 4)
        .glass(RoundedRectangle(cornerRadius: 16, style: .continuous), tint: Color.black.opacity(0.55), interactive: false)
        .offset(x: offset.width + dragged.width, y: offset.height + dragged.height)
        .gesture(DragGesture()
            .onChanged { dragged = $0.translation }
            .onEnded { value in
                offset.width += value.translation.width
                offset.height += value.translation.height
                dragged = .zero
            })
        .onReceive(timer) { _ in sample() }
        .onAppear { sample(); stats.start(); frames.start() }
        .onDisappear { stats.stop(); frames.stop() }
        .accessibilityElement(children: .combine)
    }

    private func sample() {
        let (down, up) = vpn.traffic
        let now = Date()
        if let last, now > last.at, down >= last.down, up >= last.up {
            let seconds = now.timeIntervalSince(last.at)
            speed = (Int64(Double(down - last.down) / seconds), Int64(Double(up - last.up) / seconds))
        } else {
            speed = (0, 0)
        }
        last = (down + up, down, up, now)
    }
}
