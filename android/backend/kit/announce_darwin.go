package kit

import (
	"fmt"
	"net"
	"net/netip"
	"os/exec"
	"strings"
)

// The entry of the tunnel among the network services of macOS. The service removes it as well, for a core that
// was killed, see dns.rs.
const sixEntry = "State:/Network/Service/waevue/IPv6"

// AnnounceIPv6 tells macOS whether there is IPv6. The routes into the tunnel are not enough: the system asks for
// the addresses of a name only when a network service has IPv6, and browsers want an interface with an address
// that is not link-local, while Xray gives its one no other.
func AnnounceIPv6(works bool) error {
	if !works {
		return scutil("remove " + sixEntry)
	}
	name, six := ownInterface()
	if name == "" {
		return fmt.Errorf("интерфейс туннеля не найден")
	}
	if !six {
		if text, err := exec.Command("/sbin/ifconfig", name, "inet6", "fd77:77::1", "prefixlen", "126", "alias").CombinedOutput(); err != nil {
			return fmt.Errorf("ifconfig: %w %s", err, strings.TrimSpace(string(text)))
		}
	}
	return scutil("d.init", "d.add Addresses * fd77:77::1", "d.add PrefixLength * 126", "d.add InterfaceName "+name, "d.add Router fd77:77::2", "set "+sixEntry)
}

// ownInterface finds the one of the tunnel and tells whether it has an address of IPv6.
func ownInterface() (name string, six bool) {
	list, _ := net.Interfaces()
	for _, one := range list {
		addresses, _ := one.Addrs()
		for _, address := range addresses {
			network, ok := address.(*net.IPNet)
			if !ok {
				continue
			}
			if ip, _ := netip.AddrFromSlice(network.IP); own(ip.Unmap()) {
				name, six = one.Name, six || !ip.Unmap().Is4()
			}
		}
	}
	return name, six
}

func scutil(lines ...string) error {
	command := exec.Command("/usr/sbin/scutil")
	command.Stdin = strings.NewReader(strings.Join(lines, "\n") + "\nquit\n")
	if text, err := command.CombinedOutput(); err != nil {
		return fmt.Errorf("scutil: %w %s", err, strings.TrimSpace(string(text)))
	}
	return nil
}
