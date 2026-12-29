import Foundation
import NetworkExtension

/// Requests from the app, see TunnelRequest.
extension PacketTunnelProvider {
    func handle(_ messageData: Data, _ completionHandler: ((Data?) -> Void)?) {
        guard let request = try? JSONDecoder().decode(TunnelRequest.self, from: messageData) else {
            completionHandler?(nil)
            return
        }
        switch request.command {
        case .status:
            var s = status
            s.memory = Metrics.memory()
            s.cpu = metrics.cpu()
            s.threads = Metrics.threads()
            if startedCore {
                s.down = base.down + Core.traffic(0)
                s.up = base.up + Core.traffic(1)
            } else {
                s.down = base.down
                s.up = base.up
            }
            completionHandler?(try? JSONEncoder().encode(s))
        case .logs:
            let chunk = Core.logs(after: request.after ?? 0)
            completionHandler?(try? JSONEncoder().encode(LogChunk(seq: chunk.seq, lines: chunk.lines)))
        case .clearLogs:
            Core.clearLogs()
            completionHandler?(nil)
        case .logLevel:
            Core.applyLogSettings()
            completionHandler?(nil)
        case .reconnect:
            let s = status
            if s.state == .running || s.state == .blocked || s.switching {
                queue.async { self.reconnect() }
                completionHandler?(Data("1".utf8))
            } else {
                completionHandler?(Data("0".utf8))
            }
        case .measure:
            // Probes from the extension bypass the tunnel, so they measure the servers themselves.
            guard !status.measuring else { completionHandler?(nil); return }
            update { $0.measuring = true }
            prober.async { [weak self] in
                AutoSelect.measureAll(Servers.rows(), mode: AutoSelect.mode) {}
                Core.trim()
                self?.update { $0.measuring = false }
            }
            completionHandler?(nil)
        case .netcheck:
            // The voluntary check runs here while connected: these sockets use the user's own network.
            let targets = request.targets ?? []
            prober.async {
                var results: [[String: Any]] = []
                for target in targets.prefix(NetProbe.limit) {
                    results.append(NetProbe.check(target))
                    Thread.sleep(forTimeInterval: 0.3)
                }
                completionHandler?(try? JSONSerialization.data(withJSONObject: results))
            }
        }
    }
}
