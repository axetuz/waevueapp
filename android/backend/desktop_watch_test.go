//go:build waevue_desktop

package main

import (
	"context"
	"encoding/json"
	"io"
	"math/rand/v2"
	"net"
	"net/netip"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/xtls/xray-core/app/proxyman"
	"github.com/xtls/xray-core/common/buf"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/routing"
	rs "github.com/xtls/xray-core/features/routing/session"
	"github.com/xtls/xray-core/transport"
	"github.com/xtls/xray-core/transport/internet"
	"github.com/xtls/xray-core/transport/pipe"

	"waevue.cfd/kit"
)

func chain(t *testing.T) []byte {
	var doc struct{ Outbounds []json.RawMessage }
	if err := json.Unmarshal(example(t), &doc); err != nil {
		t.Fatal(err)
	}
	first := string(doc.Outbounds[0])
	hop := func(ip string) string { return strings.Replace(first, "192.0.2.1", ip, 1) }
	return []byte(`{"chain":true,"outbounds":[` + first + "," + hop("192.0.2.2") + "," + hop("192.0.2.3") + "]}")
}

func TestChainOfServers(t *testing.T) {
	cfg, targets, err := compileExit(chain(t))
	if err != nil {
		t.Fatal(err)
	}
	if len(targets) != 1 || !targets[endpoint{netip.MustParseAddrPort("192.0.2.1:443"), false}] {
		t.Error("the core may reach", targets)
	}
	hop := strings.TrimSuffix(cfg.Outbound[2].Tag, "0")
	if !strings.HasPrefix(hop, hopTag) {
		t.Error("the entry has the tag", hop)
	}
	for i, want := range [][2]string{{exitTag, hop + "1"}, {hop + "1", hop + "0"}, {hop + "0", ""}} {
		settings, err := cfg.Outbound[i].SenderSettings.GetInstance()
		if err != nil {
			t.Fatal(err)
		}
		through := settings.(*proxyman.SenderConfig).StreamSettings.GetSocketSettings().GetDialerProxy()
		if got := [2]string{cfg.Outbound[i].Tag, through}; got != want {
			t.Errorf("%v, want %v", got, want)
		}
	}
	if len(cfg.Outbound) != 3 {
		t.Error(len(cfg.Outbound), "ways out")
	}
}

// tunnelCore is the core of a tunnel but for its interface.
func tunnelCore(t *testing.T, profile []byte, routes string) *core.Instance {
	profile, _, err := exitOnly(profile)
	if err != nil {
		t.Fatal(err)
	}
	cfg, _, err := compileAdjusted(profile, 1400, false, []byte(routes), func(safe object) {
		renameExit(safe)
		addExits(safe)
	})
	if err != nil {
		t.Fatal(err)
	}
	cfg.Inbound = nil
	instance, err := newCore(cfg)
	if err != nil {
		t.Fatal(err)
	}
	if err := watchExits(instance); err != nil {
		t.Fatal(err)
	}
	if err := instance.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { closeCore(instance) })
	return instance
}

// Xray has one list of exits for the whole process. A core that measures a server must not take the one of
// the tunnel away: a chain finds the way to its entry there.
func TestChainOutlivesProbes(t *testing.T) {
	entry := func(instance *core.Instance) string {
		for _, handler := range exits(instance).ListHandlers(background) {
			if tag := handler.Tag(); strings.HasPrefix(tag, hopTag) && strings.HasSuffix(tag, "0") {
				return tag
			}
		}
		t.Fatal("the chain has no entry")
		return ""
	}
	reachable := func(tag string) bool {
		target := xnet.TCPDestination(xnet.ParseAddress("192.0.2.2"), 443)
		conn, err := internet.DialSystem(background, target, &internet.SocketConfig{DialerProxy: tag})
		if err == nil {
			conn.Close()
		}
		return err == nil
	}
	tunnel := tunnelCore(t, chain(t), `{"mask":1}`)
	old := entry(tunnel)
	if !reachable(old) {
		t.Fatal("the chain does not work at all")
	}
	for _, profile := range [][]byte{example(t), chain(t)} {
		cfg, targets, err := compileExit(profile)
		worked := false
		withTemporary(cfg, targets, err, func(instance *core.Instance) {
			worked = true
			if !reachable(old) {
				t.Error("a probe cuts the chain off")
			}
			if len(cfg.Outbound) > 1 {
				if own := entry(instance); own == old || !reachable(own) {
					t.Error("the chain of the probe:", own)
				}
			}
		})
		if !worked || !reachable(old) {
			t.Error("after a probe the chain is gone")
		}
	}
	lock.Lock()
	running = tunnel
	lock.Unlock()
	defer func() {
		lock.Lock()
		running = nil
		lock.Unlock()
		permitted.Store(nil)
	}()
	if err := switchServer(chain(t)); err != nil {
		t.Fatal(err)
	}
	if reachable(old) || !reachable(entry(tunnel)) {
		t.Error("the new chain is not in the place of the old one")
	}
}

func TestExitsAreWatched(t *testing.T) {
	for _, profile := range [][]byte{example(t), chain(t)} {
		instance := tunnelCore(t, profile, `{"mask":1,"vpn":{"domains":["example.org"]}}`)
		manager := exits(instance)
		if got := manager.GetDefaultHandler(); got.Tag() != exitTag {
			t.Error("without a rule traffic goes to", got.Tag())
		}
		for route, tag := range routeTags {
			if w, ok := manager.GetHandler(tag).(*watched); !ok || w.route != route {
				t.Error("not watched:", tag)
			}
		}
		// Another server takes the place, also of a chain and by a chain.
		lock.Lock()
		running = instance
		lock.Unlock()
		for _, next := range [][]byte{chain(t), example(t), chain(t)} {
			if err := switchServer(next); err != nil {
				t.Fatal(err)
			}
			if got := manager.GetDefaultHandler(); got.Tag() != exitTag {
				t.Error("after a change traffic goes to", got.Tag())
			}
		}
		if got := len(manager.ListHandlers(background)); got != 5 {
			t.Error(got, "ways out after the changes")
		}
		lock.Lock()
		running = nil
		lock.Unlock()
		permitted.Store(nil)
	}
}

// dispatch opens a connection as the interface of the tunnel does.
func dispatch(instance *core.Instance, target string) (write func(string) error, read func() (string, error), over chan struct{}) {
	source, _ := xnet.ParseDestination("tcp:127.0.0.1:1")
	ctx := session.ContextWithInbound(context.Background(), &session.Inbound{Tag: "vpn", Source: source})
	upReader, upWriter := pipe.New()
	downReader, downWriter := pipe.New()
	over = make(chan struct{})
	destination, _ := xnet.ParseDestination("tcp:" + target)
	go func() {
		defer close(over)
		dispatcher := instance.GetFeature(routing.DispatcherType()).(routing.Dispatcher)
		dispatcher.DispatchLink(ctx, destination, &transport.Link{Reader: &buf.TimeoutWrapperReader{Reader: upReader}, Writer: downWriter})
	}()
	write = func(text string) error {
		return upWriter.WriteMultiBuffer(buf.MergeBytes(nil, []byte(text)))
	}
	read = func() (string, error) {
		data, err := downReader.ReadMultiBuffer()
		return data.String(), err
	}
	return
}

func TestConnectionsAreTracked(t *testing.T) {
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			go io.Copy(conn, conn)
		}
	}()
	defer func(old *kit.Tracker) { tracker = old }(tracker)
	tracker = kit.NewTracker(func(kit.Flow) string { return "program" })
	instance := tunnelCore(t, example(t), `{"mask":1,"direct":{"ips":["127.0.0.1"]},"block":{"ips":["127.0.0.2"]}}`)
	permitted.Store(&endpoints{})
	defer permitted.Store(nil)

	write, read, over := dispatch(instance, listener.Addr().String())
	write("hello")
	if got, err := read(); err != nil || got != "hello" {
		t.Fatal(got, err)
	}
	conns := waitConns(t, 1)
	if c := conns[0]; c.Route != kit.Direct || c.Down != 5 || c.Up != 5 || c.Ended || c.Address != listener.Addr().String() {
		t.Errorf("%+v", c)
	}
	tracker.Close("program", 0, false)
	wait(t, over, "closed")

	write, _, over = dispatch(instance, "127.0.0.2:80")
	write("blocked")
	wait(t, over, "blocked")
	for _, c := range waitConns(t, 2) {
		if !c.Ended || c.Address == "127.0.0.2:80" && (c.Route != kit.Block || c.Up != 7) {
			t.Errorf("%+v", c)
		}
	}

	// The rule of the program goes before the routes, but not before what is blocked.
	tracker.SetRules([]kit.Rule{{App: "program", Route: "block"}})
	write, _, over = dispatch(instance, listener.Addr().String())
	write("x")
	wait(t, over, "blocked by the rule of the program")
	tracker.SetRules([]kit.Rule{{App: "program", Route: "direct"}})
	_, _, over = dispatch(instance, "127.0.0.2:80")
	wait(t, over, "blocked before the rule of the program")

	// Out of the tunnel although no route leads there: to an address that needs the exit otherwise.
	instance = tunnelCore(t, example(t), `{"mask":1}`)
	write, read, over = dispatch(instance, listener.Addr().String())
	write("again")
	if got, err := read(); err != nil || got != "again" {
		t.Error(got, err)
	}
	tracker.Close("program", 0, false)
	wait(t, over, "closed")
}

func waitConns(t *testing.T, count int) []kit.Connection {
	t.Helper()
	for range 200 {
		if list := tracker.Connections("program"); len(list) >= count {
			return list
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatal("the connection is not known")
	return nil
}

func wait(t *testing.T, over chan struct{}, what string) {
	t.Helper()
	select {
	case <-over:
	case <-time.After(3 * time.Second):
		t.Fatal("still open, but should be", what)
	}
}

// The router of the other cores decides like Xray, with the real geo files.
func TestRouterAgreesWithXray(t *testing.T) {
	raw := example(t)
	assets := os.Getenv(platform.AssetLocation)
	hosts := []string{"", "example.org", "ya.ru", "www.gosuslugi.ru", "vk.com", "пример.рф", "xn--e1afmkfd.xn--p1ai", "google.com",
		"www.youtube.com", "doubleclick.net", "ads.google.com", "x.doubleclick.net", "telegram.org", "t.me", "github.com",
		"api.openai.com", "www.netflix.com", "mail.yandex.com", "steamcommunity.com", "a.b.c.example.org", "com", "localhost"}
	var addresses []netip.Addr
	for _, text := range []string{"8.8.8.8", "77.88.8.8", "10.1.2.3", "192.168.1.1", "127.0.0.1", "2a02:6b8::1", "2606:4700::1111", "fd00::1", "192.0.2.7", "192.0.3.0"} {
		addresses = append(addresses, netip.MustParseAddr(text))
	}
	random := rand.New(rand.NewPCG(1, 2))
	for range 3000 {
		addresses = append(addresses, netip.AddrFrom4([4]byte{byte(1 + random.IntN(223)), byte(random.IntN(256)), byte(random.IntN(256)), byte(random.IntN(256))}))
	}
	for _, c := range []struct {
		document string
		ads      bool
	}{
		{`{"mask":1}`, true},
		{`{"mask":1,"ipv6":false,"vpn":{"domains":["geosite:google","keyword:tube"],"ips":["geoip:us"]},"direct":{"domains":["full:vk.com","regexp:^t\\.me$"],"ips":["192.0.2.0/24"]}}`, false},
		{`{"mask":6,"block":{"domains":["geosite:google@ads","telegram.org"],"ips":["geoip:!ru"]}}`, false},
		{`{"mask":14,"direct":{"domains":["geosite:category-games"],"ips":["geoip:de","2606:4700::/32"]}}`, true},
		{`{"mask":8}`, false},
	} {
		cfg, _, err := compileRouted(raw, 1400, c.ads, []byte(c.document))
		if err != nil {
			t.Fatal(c.document, err)
		}
		cfg.Inbound = nil
		instance, err := core.New(cfg)
		if err != nil {
			t.Fatal(err)
		}
		xray := instance.GetFeature(routing.RouterType()).(routing.Router)
		ours, err := kit.NewRouter(assets, []byte(c.document), c.ads)
		if err != nil {
			t.Fatal(c.document, err)
		}
		wrong := 0
		compare := func(host string, ip netip.Addr) {
			out := &session.Outbound{Target: xnet.TCPDestination(xnet.IPAddress(ip.AsSlice()), 443)}
			if host != "" {
				out.RouteTarget = xnet.TCPDestination(xnet.DomainAddress(host), 443)
			}
			want := kit.Proxy
			route, err := xray.PickRoute(rs.AsRoutingContext(session.ContextWithOutbounds(context.Background(), []*session.Outbound{out})))
			if err == nil && route.GetOutboundTag() == blockTag {
				want = kit.Block
			} else if err == nil && route.GetOutboundTag() == directTag {
				want = kit.Direct
			}
			if got := ours.Route(host, ip); got != want {
				if wrong++; wrong < 5 {
					t.Errorf("%s: %q %s: %d, Xray says %d", c.document, host, ip, got, want)
				}
			}
		}
		for i, ip := range addresses {
			compare("", ip)
			compare(hosts[i%len(hosts)], ip)
		}
		for _, host := range hosts {
			for _, ip := range addresses[:10] {
				compare(host, ip)
			}
		}
		instance.Close()
	}
	restoreLog()
}

func TestGeo(t *testing.T) {
	example(t)
	list, err := handle(&kit.Request{Cmd: "geo"})
	if text, _ := list.(string); err != nil || !strings.Contains(text, "site\tgoogle\t") || !strings.Contains(text, "ip\tru\t") {
		t.Error("no categories", err)
	}
}

func TestProgramOfConnection(t *testing.T) {
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	conn, err := net.Dial("tcp4", listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	self, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	want, err := os.Stat(self)
	if err != nil {
		t.Fatal(err)
	}
	path := findProgram(kit.Flow{Network: "tcp", Source: conn.LocalAddr().(*net.TCPAddr).AddrPort(), Target: conn.RemoteAddr().(*net.TCPAddr).AddrPort()})
	// The system may name the same file in another way: in macOS /var is a link to /private/var.
	if got, err := os.Stat(kit.Program(path)); err != nil || !os.SameFile(got, want) {
		t.Errorf("%q, want %q", path, self)
	}
}
