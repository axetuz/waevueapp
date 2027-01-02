package kit

import (
	"fmt"
	"net"
	"net/netip"
	"os/exec"
	"strings"
)

// The tunnel among the network services of macOS. The service removes it as well, for a core that was killed,
// see dns.rs.
const networkService = "State:/Network/Service/waevue/"

// AnnounceIPv6 tells macOS whether there is IPv6. The routes into the tunnel are not enough: the system asks for
// the addresses of a name only when a network service has IPv6, and browsers want an interface with an address
// that is not link-local, while Xray gives its one no other.
//
// macOS puts a service with IPv6 aside when another one is the first for IPv4. It does not when the service has
// both and holds them for differently important. So IPv6 comes first here, and IPv4 after all others: the
// network of the computer stays the first one, with its DNS servers. See elect_ip and
// ElectionResultsCandidateNeedsDemotion in ip_plugin.c of Apple's configd.
func AnnounceIPv6(works bool) error {
	if !works {
		return scutil("remove "+networkService+"IPv6", "remove "+networkService+"IPv4")
	}
	name, four, six := ownInterface()
	if !four.IsValid() {
		return fmt.Errorf("интерфейс туннеля не найден")
	}
	if !six {
		if text, err := exec.Command("/sbin/ifconfig", name, "inet6", "fd77:77::1", "prefixlen", "126", "alias").CombinedOutput(); err != nil {
			return fmt.Errorf("ifconfig: %w %s", err, strings.TrimSpace(string(text)))
		}
	}
	return scutil(
		"d.init", "d.add InterfaceName "+name,
		"d.add Addresses * "+four.String(), "d.add SubnetMasks * 255.255.255.252", "d.add Router "+four.String(),
		"set "+networkService+"IPv4",
		"d.init", "d.add InterfaceName "+name,
		"d.add Addresses * fd77:77::1", "d.add PrefixLength * 126", "d.add Router fd77:77::2", "d.add OverridePrimary # 1",
		"set "+networkService+"IPv6",
	)
}

// ownInterface finds the one of the tunnel, its address of IPv4 and whether it has one of IPv6.
func ownInterface() (name string, four netip.Addr, six bool) {
	list, _ := net.Interfaces()
	for _, one := range list {
		addresses, _ := one.Addrs()
		for _, address := range addresses {
			network, ok := address.(*net.IPNet)
			if !ok {
				continue
			}
			ip, _ := netip.AddrFromSlice(network.IP)
			if ip = ip.Unmap(); !own(ip) {
				continue
			}
			if ip.Is4() {
				name, four = one.Name, ip
			} else {
				six = true
			}
		}
	}
	return name, four, six
}

func scutil(lines ...string) error {
	command := exec.Command("/usr/sbin/scutil")
	command.Stdin = strings.NewReader(strings.Join(lines, "\n") + "\nquit\n")
	if text, err := command.CombinedOutput(); err != nil {
		return fmt.Errorf("scutil: %w %s", err, strings.TrimSpace(string(text)))
	}
	return nil
}
