import Foundation
import NetworkExtension

/// Exit address, ping, the IPv6 check and the traffic history of the running session.
extension PacketTunnelProvider {
    func startTimers() {
        historyTimer?.cancel()
        let history = DispatchSource.makeTimerSource(queue: queue)
        history.schedule(deadline: .now() + 60, repeating: 60)
        history.setEventHandler { [weak self] in
            guard let self, self.startedCore else { return }
            self.recorder?.save(self.total())
        }
        history.resume()
        historyTimer = history
    }

    func refreshInfo(full: Bool) {
        infoTimer?.cancel()
        let s = status
        guard !closing, s.state == .running, !s.switching else { return }
        let details = full || s.exitIp == nil
        prober.async { [weak self] in
            guard let self else { return }
            let info = Core.info(full: details)
            var ping = -1
            self.update { st in
                guard st.state == .running, !st.switching else { return }
                st.ping = info?.ms ?? -1
                ping = st.ping
                if let info, !info.ip.isEmpty {
                    st.exitIp = info.ip
                    st.exitCountry = info.loc
                }
            }
            let timer = DispatchSource.makeTimerSource(queue: self.queue)
            timer.schedule(deadline: .now() + (ping < 0 ? 10 : 30))
            timer.setEventHandler { [weak self] in self?.refreshInfo(full: false) }
            timer.resume()
            self.queue.async { self.infoTimer = timer }
            if ping > 0 { self.queue.async { self.checkIpv6() } }
        }
    }

    /// In automatic mode, verify once per core that IPv6 works through the exit. If IPv4 works
    /// and IPv6 does not, remember the server and restart the core without IPv6.
    private func checkIpv6() {
        guard !v6Checked, tunV6, Ipv6.mode == 0 else { return }
        v6Checked = true
        let server = status.current
        prober.async { [weak self] in
            let result = Core.ipv6()
            if result == 1 { Core.log("IPv6 через сервер работает") }
            guard result == 0, let self else { return }
            self.queue.async {
                let s = self.status
                guard !self.closing, s.state == .running, !s.switching, let server, server == s.current else { return }
                Core.error("IPv6 через сервер не работает, туннель пересобирается без IPv6")
                Ipv6.markBroken(server)
                self.reconnect()
            }
        }
    }
}
