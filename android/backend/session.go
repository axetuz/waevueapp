//go:build android || ios || waevue_desktop

package main

import (
	"context"
	"net"
	"net/netip"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/xtls/xray-core/app/proxyman"
	"github.com/xtls/xray-core/app/proxyman/outbound"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/dns/localdns"
	features "github.com/xtls/xray-core/features/outbound"
	"github.com/xtls/xray-core/features/stats"
	"github.com/xtls/xray-core/transport/internet"
)

// The state of the running core and the rules for its sockets, shared by the phone library (engine.go)
// and the desktop program (desktop.go).

var (
	lock      sync.Mutex
	running   *core.Instance
	permitted atomic.Pointer[endpoints]
	counter   [2]atomic.Pointer[stats.Counter]

	// Probes may run next to the active core. Their endpoints are counted separately.
	probeMu  sync.Mutex
	probeSet = map[endpoint]int{}
)

// onDial sees every connection to a proxy server, when the platform wants to know them.
var onDial func(net.Conn)

func allowed(e endpoint) bool {
	if allow := permitted.Load(); allow != nil && (*allow)[e] {
		return true
	}
	probeMu.Lock()
	defer probeMu.Unlock()
	return probeSet[e] > 0
}

func holdProbe(targets endpoints, add int) {
	probeMu.Lock()
	defer probeMu.Unlock()
	for e := range targets {
		probeSet[e] += add
		if probeSet[e] <= 0 {
			delete(probeSet, e)
		}
	}
}

func init() {
	if err := internet.RegisterDialerController(func(network, address string, c syscall.RawConn) error {
		dest, err := netip.ParseAddrPort(address)
		udp := network == "udp" || network == "udp4" || network == "udp6"
		if err != nil || (!udp && network != "tcp4" && network != "tcp6" && network != "tcp") || !allowed(endpoint{dest, udp}) {
			return invalid
		}
		return coreControl(network, address, c)
	}); err != nil {
		panic("dial controller unavailable")
	}
	internet.UseAlternativeSystemDialer(&routeDialer{})
	restoreLog()
}

type routeDialer struct{ internet.DefaultSystemDialer }

func (d *routeDialer) Dial(ctx context.Context, src xnet.Address, dest xnet.Destination, opt *internet.SocketConfig) (xnet.Conn, error) {
	// Only the locally injected freedom handler may open non-proxy sockets.
	obs := session.OutboundsFromContext(ctx)
	if len(obs) > 0 && obs[len(obs)-1].Tag == directTag && obs[len(obs)-1].Name == "freedom" {
		if permitted.Load() == nil || !dest.Address.Family().IsIP() || (dest.Network != xnet.Network_TCP && dest.Network != xnet.Network_UDP) {
			return nil, invalid
		}
		dialer := net.Dialer{Timeout: 12 * time.Second, Control: protectControl}
		return dialer.DialContext(ctx, dest.Network.SystemString(), dest.NetAddr())
	}
	conn, err := d.DefaultSystemDialer.Dial(ctx, src, dest, opt)
	if err == nil && onDial != nil {
		onDial(conn)
	}
	return conn, err
}

// Xray has one list of exits for the whole process, that of the core which was made last, and a chain looks
// for the way to its entry there. So that a ping does not cut off the chain of the tunnel, the cores share
// this list of their hops instead.
var (
	sharedHops, _ = outbound.New(context.Background(), &proxyman.OutboundConfig{})
	making        sync.Mutex
)

// newCore makes a core that leaves the others alone.
func newCore(cfg *core.Config) (*core.Instance, error) {
	making.Lock()
	defer making.Unlock()
	instance, err := core.New(cfg)
	restoreLog()
	// None of the cores has a DNS of its own.
	internet.InitSystemDialer(localdns.New(), sharedHops)
	if err != nil {
		return nil, err
	}
	for _, handler := range exitsOf(instance) {
		if err := shareHop(handler); err != nil {
			closeCore(instance)
			return nil, err
		}
	}
	return instance, nil
}

func closeCore(instance *core.Instance) {
	for _, handler := range exitsOf(instance) {
		if strings.HasPrefix(handler.Tag(), hopTag) {
			sharedHops.RemoveHandler(context.Background(), handler.Tag())
		}
	}
	instance.Close()
	restoreLog()
}

func exitsOf(instance *core.Instance) []features.Handler {
	return instance.GetFeature(features.ManagerType()).(features.Manager).ListHandlers(context.Background())
}

func shareHop(handler features.Handler) error {
	if !strings.HasPrefix(handler.Tag(), hopTag) {
		return nil
	}
	return sharedHops.AddHandler(context.Background(), handler)
}

// A temporary core without inbounds. Returns the handshake time in ms or -1.
func probe(raw []byte) int {
	return probeConfigured(compileRouted(raw, 1400, false, nil))
}

func probeConfigured(cfg *core.Config, targets endpoints, err error) int {
	ms := -1
	withTemporary(cfg, targets, err, func(instance *core.Instance) { ms = latency(instance, 3*time.Second) })
	return ms
}

// withTemporary runs a core without inbounds for as long as the work takes. Without one there is no work.
func withTemporary(cfg *core.Config, targets endpoints, err error, work func(*core.Instance)) {
	defer func() { recover() }()
	if err != nil {
		return
	}
	cfg.Inbound = nil
	instance, err := newCore(cfg)
	if err != nil {
		return
	}
	holdProbe(targets, 1)
	defer func() {
		holdProbe(targets, -1)
		closeCore(instance)
	}()
	if instance.Start() != nil {
		return
	}
	restoreLog()
	work(instance)
}
