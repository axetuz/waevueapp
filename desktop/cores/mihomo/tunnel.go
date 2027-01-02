package main

import (
	"context"
	"errors"
	"io"
	"net"
	"net/netip"
	"os"
	"runtime"
	"sync"
	"sync/atomic"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	N "github.com/metacubex/mihomo/common/net"
	"github.com/metacubex/mihomo/common/utils"
	"github.com/metacubex/mihomo/component/loopback"
	"github.com/metacubex/mihomo/component/process"
	"github.com/metacubex/mihomo/component/resolver"
	"github.com/metacubex/mihomo/component/sniffer"
	C "github.com/metacubex/mihomo/constant"
	protocol "github.com/metacubex/mihomo/constant/sniffer"
	LC "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/sing_tun"
	rules "github.com/metacubex/mihomo/rules/common"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/sing/common"
	"github.com/metacubex/sing/common/buf"
	"github.com/metacubex/sing/common/network"
	D "github.com/miekg/dns"

	"waevue.cfd/kit"
)

var (
	lock     sync.Mutex
	used     bool
	listener *sing_tun.Listener
	router   *kit.Router
	current  atomic.Pointer[server]
	// The profile of the exit in use, under the lock.
	profileInUse []byte
	ended        = make(chan struct{})
	tracker      = kit.NewTracker(findProgram)
	// The tunnel of another VPN that this one was started on top of, or "".
	carrier string
	ipv6    = kit.IPv6{Tracker: tracker, Log: func(text string) { journal.Add(2, "[waevue] "+text) }, Announce: kit.AnnounceIPv6}
)

// dialExit opens a connection through the server in use.
func dialExit(ctx context.Context, target netip.AddrPort) (net.Conn, error) {
	exit := current.Load()
	if exit == nil {
		return nil, errors.New("туннель не запущен")
	}
	return exit.dial(ctx, target)
}

func findProgram(f kit.Flow) string {
	_, path, err := process.FindProcessName(f.Network, f.Source.Addr(), int(f.Source.Port()))
	if err != nil {
		return ""
	}
	return path
}

// wakeSearch looks for a program once for each network. Linux loads what answers such questions, tcp_diag and
// udp_diag, when the first one comes. By the time it is there a short connection is over and its program unknown.
func wakeSearch() {
	for _, network := range []string{"tcp", "udp"} {
		findProgram(kit.Flow{Network: network, Source: netip.AddrPortFrom(netip.IPv4Unspecified(), 0)})
	}
}

func startTunnel(r *kit.Request) (err error) {
	lock.Lock()
	defer lock.Unlock()
	if used {
		return errors.New("туннель уже запущен")
	}
	o := r.Tunnel
	if o.MTU < 1280 || o.MTU > 1500 {
		return errors.New("неверный MTU")
	}
	var servers names
	for _, server := range o.DNS {
		addr, err := netip.ParseAddr(server)
		if err != nil || addr.Zone() != "" {
			return errors.New("неверный адрес DNS")
		}
		servers = append(servers, netip.AddrPortFrom(addr.Unmap(), 53))
	}
	if len(servers) == 0 || len(servers) > 4 {
		return errors.New("не задан DNS")
	}
	if router, err = kit.NewRouter(assets, r.Routes, o.Ads); err != nil {
		return err
	}
	exit, err := newExit(r.Profile)
	if err != nil {
		return err
	}
	used = true
	current.Store(exit)
	tracker.SetRules(r.Apps)

	ports := func(first, last uint16) utils.Range[uint16] { return utils.NewRange(first, last) }
	open := utils.IntRanges[uint16]{ports(80, 80), ports(8000, 8999)}
	secure := utils.IntRanges[uint16]{ports(443, 443), ports(8000, 8999)}
	// The name only chooses the route. The connection goes to the address that the program has asked for.
	sniffing, err := sniffer.NewDispatcher(&sniffer.Config{Enable: true, ParsePureIp: true, Sniffers: map[protocol.Type]sniffer.SnifferConfig{
		protocol.HTTP: {Ports: open}, protocol.TLS: {Ports: secure}, protocol.QUIC: {Ports: secure},
	}})
	if err != nil {
		return err
	}
	tunnel.UpdateSniffer(sniffing)
	tunnel.SetFindProcessMode(process.FindProcessOff)
	resolver.DefaultService = servers
	tunnel.UpdateProxies(map[string]C.Proxy{gateName: adapter.NewProxy(newGate())}, nil)
	tunnel.UpdateRules([]C.Rule{rules.NewMatch(gateName)}, nil, nil)

	options := LC.Tun{
		Enable: true, Stack: C.TunGvisor, AutoRoute: true, AutoDetectInterface: true, MTU: uint32(o.MTU),
		Inet4Address: []netip.Prefix{netip.MustParsePrefix("10.177.77.1/30")},
		// Nothing asks for names outside the tunnel, and what the tunnel cannot carry does not go around it.
		StrictRoute: true,
		// Answers to a ping would come from the physical network.
		DisableICMPForwarding: true,
	}
	if o.IPv6 {
		options.Inet6Address = []netip.Prefix{netip.MustParsePrefix("fd77:77::1/126")}
	}
	switch runtime.GOOS {
	case "windows":
		options.Device, options.DNSMode = "Waevue", "hijack"
	case "linux":
		// The service sets the DNS servers of the system.
		options.Device, options.DNSMode = "waevue0", "disabled"
		wakeSearch()
	}
	carrier = kit.Carrier()
	if listener, err = sing_tun.New(options, tunnel.Tunnel); err != nil {
		listener = nil
		current.Store(nil)
		exit.close()
		return err
	}
	tunnel.OnRunning()
	profileInUse = r.Profile
	ipv6.Start(o, r.Routes, dialExit)
	revival := kit.Revival{
		Alive: func() bool {
			ms, _ := kit.Latency(dialExit, 4*time.Second)
			return ms > 0
		},
		Renew:  renewExit,
		GiveUp: func() { stopTunnel(); os.Exit(0) },
		Log:    ipv6.Log,
	}
	go revival.Watch(ended)
	go tracker.Sampling(ended)
	journal.Add(2, "[waevue] туннель запущен")
	return nil
}

// switchServer puts another exit in place of the present one and ends what went through that. The interface
// stays, so nothing leaves outside the tunnel meanwhile.
func switchServer(profile []byte) error {
	lock.Lock()
	defer lock.Unlock()
	if listener == nil {
		return errors.New("туннель не запущен")
	}
	if err := replaceExit(profile); err != nil {
		return err
	}
	profileInUse = profile
	ipv6.Look(dialExit)
	journal.Add(2, "[waevue] сервер изменён")
	return nil
}

func replaceExit(profile []byte) error {
	exit, err := newExit(profile)
	if err != nil {
		return err
	}
	if old := current.Swap(exit); old != nil {
		old.close()
	}
	return nil
}

// renewExit drops the connections to the server and whatever the exit remembers about it.
func renewExit() {
	lock.Lock()
	defer lock.Unlock()
	if listener == nil {
		return
	}
	if err := replaceExit(profileInUse); err != nil {
		journal.Add(1, "[waevue] соединение с сервером не обновлено: "+err.Error())
	}
}

func stopTunnel() {
	lock.Lock()
	defer lock.Unlock()
	if listener == nil {
		return
	}
	tunnel.OnSuspend()
	close(ended)
	ipv6.Stop()
	listener.Close()
	listener = nil
	if exit := current.Swap(nil); exit != nil {
		exit.close()
	}
	tracker.Close("", 0, true)
	journal.Add(2, "[waevue] туннель остановлен")
}

// gate is the only way out that mihomo knows. It asks the router where a connection goes and tells the
// tracker about it.
type gate struct{ *outbound.Base }

const gateName = "waevue"

func newGate() *gate {
	return &gate{outbound.NewBase(outbound.BaseOption{Name: gateName, UDP: true})}
}

var direct = outbound.NewDirect()

// open registers a connection. ctx ends when the user closes it before it is there.
func open(ctx context.Context, m *C.Metadata, network string) (*kit.Conn, *closer, context.Context) {
	ctx, cancel := context.WithCancel(ctx)
	end := &closer{cancel: cancel}
	flow := kit.Flow{Network: network, Source: netip.AddrPortFrom(m.SrcIP.Unmap(), m.SrcPort), Target: netip.AddrPortFrom(m.DstIP.Unmap(), m.DstPort), Host: m.SniffHost}
	return tracker.Open(flow, router.Route(m.SniffHost, m.DstIP), end.end), end, ctx
}

// closer ends a connection from outside, also one that is still being made.
type closer struct {
	mu     sync.Mutex
	over   bool
	conn   io.Closer
	cancel context.CancelFunc
}

func (c *closer) end() {
	c.mu.Lock()
	conn := c.conn
	c.over = true
	c.mu.Unlock()
	c.cancel()
	if conn != nil {
		conn.Close()
	}
}

func (c *closer) set(conn io.Closer) {
	c.mu.Lock()
	c.conn = conn
	over := c.over
	c.mu.Unlock()
	if over {
		conn.Close()
	}
}

// try repeats what a server refuses for a moment. mihomo would do it ten times by itself, each time as a
// new connection.
func try[T any](ctx context.Context, conn *kit.Conn, dial func(context.Context, C.ProxyAdapter) (T, error)) (made T, err error) {
	for attempt := time.Duration(1); attempt <= 3 && ctx.Err() == nil; attempt++ {
		var way C.ProxyAdapter = direct
		if conn.Route == kit.Proxy {
			exit := current.Load()
			if exit == nil {
				break
			}
			way = exit.exit()
		}
		if made, err = dial(ctx, way); err == nil {
			return made, nil
		}
		select {
		case <-ctx.Done():
		case <-time.After(attempt * 200 * time.Millisecond):
		}
	}
	return made, errors.Join(err, loopback.ErrReject)
}

func (g *gate) DialContext(ctx context.Context, m *C.Metadata) (C.Conn, error) {
	conn, end, ctx := open(ctx, m, "tcp")
	if conn.Route == kit.Block {
		blocked := &blockedConn{conn: conn, sent: make(chan struct{})}
		end.set(blocked)
		return outbound.NewConn(blocked, g), nil
	}
	made, err := try(ctx, conn, func(ctx context.Context, way C.ProxyAdapter) (C.Conn, error) { return way.DialContext(ctx, m) })
	if err != nil {
		conn.Ended()
		return nil, err
	}
	counted := &countedConn{made, conn}
	end.set(counted)
	return counted, nil
}

func (g *gate) ListenPacketContext(ctx context.Context, m *C.Metadata) (C.PacketConn, error) {
	conn, end, ctx := open(ctx, m, "udp")
	if conn.Route == kit.Block {
		blocked := &blockedPackets{conn: conn, over: make(chan struct{})}
		end.set(blocked)
		return outbound.NewPacketConn(blocked, g), nil
	}
	made, err := try(ctx, conn, func(ctx context.Context, way C.ProxyAdapter) (C.PacketConn, error) {
		return way.ListenPacketContext(ctx, m)
	})
	if err != nil {
		conn.Ended()
		return nil, err
	}
	counted := &countedPackets{made, conn}
	end.set(counted)
	return counted, nil
}

// The wrapped connections do not say what they wrap, or mihomo would copy past the count.
type countedConn struct {
	C.Conn
	count *kit.Conn
}

func (c *countedConn) Read(b []byte) (int, error) {
	n, err := c.Conn.Read(b)
	c.count.Down(n)
	return n, err
}

func (c *countedConn) ReadBuffer(b *buf.Buffer) error {
	before := b.Len()
	err := c.Conn.ReadBuffer(b)
	c.count.Down(b.Len() - before)
	return err
}

func (c *countedConn) Write(b []byte) (int, error) {
	n, err := c.Conn.Write(b)
	c.count.Up(n)
	return n, err
}

func (c *countedConn) WriteBuffer(b *buf.Buffer) error {
	n := b.Len()
	err := c.Conn.WriteBuffer(b)
	if err == nil {
		c.count.Up(n)
	}
	return err
}

func (c *countedConn) NeedHandshake() bool { return N.NeedHandshake(c.Conn) }

// CloseWrite is what mihomo does with a connection that it can see into.
func (c *countedConn) CloseWrite() error {
	if half, ok := common.Cast[network.WriteCloser](c.Conn); ok {
		return half.CloseWrite()
	}
	return c.Close()
}

func (c *countedConn) Close() error {
	defer c.count.Ended()
	return c.Conn.Close()
}

type countedPackets struct {
	C.PacketConn
	count *kit.Conn
}

func (c *countedPackets) ReadFrom(b []byte) (int, net.Addr, error) {
	n, from, err := c.PacketConn.ReadFrom(b)
	c.count.Down(n)
	return n, from, err
}

func (c *countedPackets) WaitReadFrom() ([]byte, func(), net.Addr, error) {
	data, put, from, err := c.PacketConn.WaitReadFrom()
	c.count.Down(len(data))
	return data, put, from, err
}

func (c *countedPackets) WriteTo(b []byte, to net.Addr) (int, error) {
	n, err := c.PacketConn.WriteTo(b, to)
	c.count.Up(n)
	return n, err
}

func (c *countedPackets) Close() error {
	defer c.count.Ended()
	return c.PacketConn.Close()
}

// blockedConn takes what the program wants to send and hangs up.
type blockedConn struct {
	net.Conn
	conn *kit.Conn
	once sync.Once
	sent chan struct{}
}

func (c *blockedConn) Write(b []byte) (int, error) {
	c.conn.Up(len(b))
	c.once.Do(func() { close(c.sent) })
	return len(b), nil
}

func (c *blockedConn) Read([]byte) (int, error) {
	select {
	case <-c.sent:
	case <-time.After(50 * time.Millisecond):
	}
	return 0, io.EOF
}

func (c *blockedConn) Close() error                     { c.conn.Ended(); return nil }
func (c *blockedConn) LocalAddr() net.Addr              { return nil }
func (c *blockedConn) RemoteAddr() net.Addr             { return nil }
func (c *blockedConn) SetDeadline(time.Time) error      { return nil }
func (c *blockedConn) SetReadDeadline(time.Time) error  { return nil }
func (c *blockedConn) SetWriteDeadline(time.Time) error { return nil }

// blockedPackets swallows packets until the program has sent none for a while.
type blockedPackets struct {
	conn *kit.Conn
	once sync.Once
	over chan struct{}
}

func (c *blockedPackets) WriteTo(b []byte, _ net.Addr) (int, error) {
	c.conn.Up(len(b))
	return len(b), nil
}

func (c *blockedPackets) ReadFrom([]byte) (int, net.Addr, error) {
	select {
	case <-c.over:
	case <-time.After(30 * time.Second):
	}
	return 0, nil, io.EOF
}

func (c *blockedPackets) Close() error {
	c.once.Do(func() { close(c.over); c.conn.Ended() })
	return nil
}
func (c *blockedPackets) LocalAddr() net.Addr              { return &net.UDPAddr{} }
func (c *blockedPackets) SetDeadline(time.Time) error      { return nil }
func (c *blockedPackets) SetReadDeadline(time.Time) error  { return nil }
func (c *blockedPackets) SetWriteDeadline(time.Time) error { return nil }

// names answers what Windows asks the interface for, with the servers of the user and through the exit.
type names []netip.AddrPort

func (n names) ServeMsg(ctx context.Context, question *D.Msg) (*D.Msg, error) {
	exit := current.Load()
	if exit == nil {
		return nil, resolver.ErrIPNotFound
	}
	err := error(resolver.ErrIPNotFound)
	for _, server := range n {
		var reply *D.Msg
		if reply, err = ask(ctx, exit, server, question, false); err == nil && reply.Truncated {
			reply, err = ask(ctx, exit, server, question, true)
		}
		if err == nil {
			return reply, nil
		}
	}
	return nil, err
}

func ask(ctx context.Context, exit *server, target netip.AddrPort, question *D.Msg, stream bool) (*D.Msg, error) {
	ctx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	deadline, _ := ctx.Deadline()
	var conn net.Conn
	if stream {
		made, err := exit.dial(ctx, target)
		if err != nil {
			return nil, err
		}
		conn = made
	} else {
		packets, err := exit.exit().ListenPacketContext(ctx, &C.Metadata{NetWork: C.UDP, Type: C.INNER, DstIP: target.Addr(), DstPort: target.Port()})
		if err != nil {
			return nil, err
		}
		conn = N.NewBindPacketConn(packets, net.UDPAddrFromAddrPort(target))
	}
	defer conn.Close()
	conn.SetDeadline(deadline)
	wire := &D.Conn{Conn: conn, UDPSize: 4096}
	if stream {
		wire.Conn = streamed{conn}
	}
	if err := wire.WriteMsg(question); err != nil {
		return nil, err
	}
	for {
		reply, err := wire.ReadMsg()
		if err != nil || reply.Id == question.Id {
			return reply, err
		}
	}
}

// streamed hides that a connection could also carry packets: the length goes before every message.
type streamed struct{ net.Conn }
