package kit

import "net"

// Carrier returns the name of the interface that the internet goes through when that is a tunnel, such as
// the one of another VPN, and "" when it is a network card. It has to be asked before the own tunnel starts.
func Carrier() string {
	// Only chooses the way: nothing is sent.
	conn, err := net.Dial("udp4", "1.1.1.1:53")
	if err != nil {
		return ""
	}
	defer conn.Close()
	interfaces, err := net.Interfaces()
	if err != nil {
		return ""
	}
	own := conn.LocalAddr().(*net.UDPAddr).IP
	for _, i := range interfaces {
		// A network card, also a virtual one of Hyper-V or VMware, can reach all its neighbours at once.
		if i.Flags&(net.FlagBroadcast|net.FlagLoopback) != 0 {
			continue
		}
		addresses, _ := i.Addrs()
		for _, address := range addresses {
			if network, ok := address.(*net.IPNet); ok && network.IP.Equal(own) {
				return i.Name
			}
		}
	}
	return ""
}
