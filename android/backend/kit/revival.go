package kit

import (
	"net"
	"net/netip"
	"time"
)

// Revival brings the tunnel back after the computer has slept or has changed the network. Nobody tells a core
// that its connections to the server are dead: it goes on waiting for answers on them.
type Revival struct {
	// Alive tells whether the server answers through the tunnel. It gives up after some seconds.
	Alive func() bool
	// Renew drops all connections to the server. New ones come as they are needed.
	Renew func()
	// GiveUp ends the core, and the service starts another one with the same tunnel.
	GiveUp func()
	Log    func(string)

	// How long a network may take to work once it has an address, 15 seconds if it is not set.
	patience time.Duration
}

// A longer pause is sleep, or a clock that was set, which does no harm.
const asleep = 10 * time.Second

// Watch returns when stop closes.
func (r *Revival) Watch(stop <-chan struct{}) {
	if r.patience == 0 {
		r.patience = 15 * time.Second
	}
	clock := &clock{stop: stop, last: time.Now()}
	before := homeAddresses()
	for tick := 0; ; tick++ {
		slept, over := clock.second()
		if over {
			return
		}
		if !slept && tick%3 != 0 {
			continue
		}
		now := homeAddresses()
		if slept {
			r.Log("компьютер проснулся, проверяем соединение")
		} else if lost(before, now) {
			r.Log("сеть изменилась, проверяем соединение")
		} else {
			before = now
			continue
		}
		if !r.revive(clock, slept) {
			return
		}
		before = homeAddresses()
	}
}

// revive returns false when there is nothing left to watch.
func (r *Revival) revive(clock *clock, slept bool) bool {
	renew, since, tries := slept, time.Now(), 0
	for {
		if len(homeAddresses()) == 0 {
			// Without a network nothing can be said about the tunnel.
			renew, since, tries = true, time.Now(), 0
		} else {
			if renew {
				r.Renew()
				renew = false
			}
			if r.Alive() {
				r.Log("соединение восстановлено")
				return true
			}
			if tries++; tries > 2 && time.Since(since) > r.patience {
				r.Log("соединение не восстановилось, ядро запускается заново")
				r.GiveUp()
				return false
			}
			renew = tries == 1
		}
		again, over := clock.second()
		if over {
			return false
		}
		if again {
			renew, since, tries = true, time.Now(), 0
		}
	}
}

// clock notices that the computer was asleep: the time of the world goes on meanwhile.
type clock struct {
	stop <-chan struct{}
	last time.Time
}

// second waits for one. slept tells whether the computer was asleep since the last call.
func (c *clock) second() (slept, over bool) {
	before := time.Now()
	select {
	case <-c.stop:
		return false, true
	case <-time.After(time.Second):
	}
	now := time.Now()
	// The monotonic clock stops with the computer, but not on Windows: there only this second can tell.
	world := func(since time.Time) time.Duration { return now.Round(0).Sub(since.Round(0)) }
	slept = world(before) > asleep || world(c.last)-now.Sub(c.last) > asleep
	c.last = now
	return slept, false
}

// homeAddresses are those that the networks have given this computer, of IPv6 only the network.
func homeAddresses() map[netip.Prefix]bool {
	list, _ := net.InterfaceAddrs()
	found := map[netip.Prefix]bool{}
	for _, address := range list {
		network, ok := address.(*net.IPNet)
		if !ok {
			continue
		}
		ip, _ := netip.AddrFromSlice(network.IP)
		if ip = ip.Unmap(); !ip.IsGlobalUnicast() || own(ip) {
			continue
		}
		bits := 32
		if ip.Is6() {
			// The rest changes by itself, for privacy.
			bits = 64
		}
		if prefix, err := ip.Prefix(bits); err == nil {
			found[prefix] = true
		}
	}
	return found
}

var tunnels = []netip.Prefix{netip.MustParsePrefix("10.177.77.0/24"), netip.MustParsePrefix("fd77:77::/32")}

// own tells whether an address is one of the tunnel, see desktop.go.
func own(ip netip.Addr) bool {
	return tunnels[0].Contains(ip) || tunnels[1].Contains(ip)
}

// lost tells whether an address is gone. One that has come does no harm to the connections there are.
func lost(before, now map[netip.Prefix]bool) bool {
	for address := range before {
		if !now[address] {
			return true
		}
	}
	return false
}
