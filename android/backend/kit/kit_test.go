package kit

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"
)

func flow(port uint16, target string) Flow {
	return Flow{Network: "tcp", Source: netip.AddrPortFrom(netip.MustParseAddr("10.177.77.1"), port), Target: netip.MustParseAddrPort(target)}
}

// Programs by source port: 1000 to 1999 are "one", 2000 to 2999 are "two", others are not known.
func tracker() *Tracker {
	return NewTracker(func(f Flow) string {
		return map[uint16]string{1: "/bin/one", 2: "/bin/two"}[f.Source.Port()/1000]
	})
}

func until(t *testing.T, what string, done func() bool) {
	t.Helper()
	for range 200 {
		if done() {
			return
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatal("waited in vain:", what)
}

func apps(t *Tracker) map[string]App {
	list := map[string]App{}
	for _, a := range t.Apps() {
		list[filepath.ToSlash(a.ID)] = a
	}
	return list
}

func TestTraffic(t *testing.T) {
	tr := tracker()
	one := tr.Open(flow(1001, "192.0.2.1:443"), Proxy, func() {})
	two := tr.Open(flow(2001, "192.0.2.2:443"), Direct, func() {})
	blocked := tr.Open(flow(1002, "192.0.2.3:443"), Block, func() {})
	one.Down(1000)
	one.Up(10)
	two.Down(500)
	blocked.Up(7)
	blocked.Ended()
	blocked.Ended()
	until(t, "programs", func() bool { return len(apps(tr)) == 2 })
	tr.sample()
	got := tr.Traffic(0)
	if want := (Sample{1000, 10, 500, 0, 0, 7, 1}); got.Total != want || len(got.Samples) != 1 || got.Samples[0] != want {
		t.Errorf("%+v", got)
	}
	if sum := tr.Totals(); sum != [2]int64{1500, 10} {
		t.Error(sum)
	}
	list := apps(tr)
	if a := list["/bin/one"]; a.Down != 1000 || a.Up != 17 || a.Speed != [2]int64{1000, 10} || a.Open != 1 || a.Blocked != 1 || a.Routes[Block][1] != 7 {
		t.Errorf("%+v", a)
	}
	// Totals stay when a connection ends, speeds do not.
	one.Down(5)
	one.Ended()
	tr.sample()
	if a := apps(tr)["/bin/one"]; a.Down != 1005 || a.Speed != [2]int64{} || a.Open != 0 {
		t.Errorf("%+v", a)
	}
	conns := tr.Connections(filepath.FromSlash("/bin/one"))
	if len(conns) != 2 || !conns[0].Ended || conns[0].Address != "192.0.2.1:443" || conns[1].Route != Block {
		t.Errorf("%+v", conns)
	}
	if next := tr.Traffic(got.Seq); len(next.Samples) != 1 || next.Samples[0][0] != 5 {
		t.Errorf("%+v", next)
	}
	if none := tr.Traffic(100); len(none.Samples) != 0 {
		t.Errorf("%+v", none)
	}
}

func TestRulesOfPrograms(t *testing.T) {
	tr := tracker()
	closed := make(chan int, 4)
	open := func(n int, port uint16, route Route) *Conn {
		return tr.Open(flow(port, "192.0.2.1:443"), route, func() { closed <- n })
	}
	open(1, 1001, Proxy)
	open(2, 2001, Proxy)
	until(t, "programs", func() bool { return len(apps(tr)) == 2 })
	one := Rule{App: filepath.FromSlash("/bin/one"), Route: "direct"}
	tr.SetRules([]Rule{one})
	if got := <-closed; got != 1 || len(closed) != 0 {
		t.Error("closed the wrong connection")
	}
	for _, c := range []struct {
		port   uint16
		target string
		route  Route
		want   Route
	}{
		{1002, "192.0.2.1:443", Proxy, Direct},
		{2002, "192.0.2.1:443", Proxy, Proxy},
		{1003, "192.0.2.1:443", Block, Block},
		{1004, "192.0.2.1:53", Proxy, Proxy},
	} {
		if got := tr.Open(flow(c.port, c.target), c.route, func() {}).Route; got != c.want {
			t.Errorf("%+v: %d", c, got)
		}
	}
	one.Route = "vpn"
	tr.SetRules([]Rule{one})
	if got := tr.Open(flow(1005, "192.0.2.1:443"), Direct, func() {}).Route; got != Proxy {
		t.Error("vpn:", got)
	}
	if got := tr.Open(flow(1005, "192.168.0.1:80"), Direct, func() {}).Route; got != Direct {
		t.Error("the local network went to the VPN")
	}
	one.Route = "block"
	tr.SetRules([]Rule{one})
	if got := tr.Open(flow(1006, "192.0.2.1:443"), Direct, func() {}).Route; got != Block {
		t.Error("block:", got)
	}
}

func TestClose(t *testing.T) {
	tr := tracker()
	closed := map[int]bool{}
	for i, port := range []uint16{1001, 1002, 2001, 3001} {
		tr.Open(flow(port, "192.0.2.1:443"), Proxy, func() { closed[i] = true })
	}
	until(t, "programs", func() bool { return len(apps(tr)) == 3 && apps(tr)["/bin/one"].Open == 2 })
	one := filepath.FromSlash("/bin/one")
	last := tr.Connections(one)[0].ID
	if tr.Close(one, last, false); len(closed) != 1 {
		t.Error(closed)
	}
	if tr.Close(one, 0, false); len(closed) != 2 {
		t.Error(closed)
	}
	if tr.Close("", 0, true); len(closed) != 4 {
		t.Error(closed)
	}
}

func TestLimit(t *testing.T) {
	tr := tracker()
	tr.SetRules([]Rule{{App: filepath.FromSlash("/bin/one"), Down: 100_000}})
	c := tr.Open(flow(1001, "192.0.2.1:443"), Proxy, func() {})
	start := time.Now()
	for range 40 {
		c.Down(1000)
	}
	// 40 KB at 100 KB/s, less what may pass at once.
	if took := time.Since(start); took < 250*time.Millisecond || took > 600*time.Millisecond {
		t.Error("took", took)
	}
	start = time.Now()
	c.Up(1 << 30)
	if time.Since(start) > 50*time.Millisecond {
		t.Error("the other direction was held back too")
	}
	// Neither a new limit nor the end of the connection waits for the old one.
	for name, act := range map[string]func(){"unlimited": func() { tr.SetRules(nil) }, "ended": c.Ended} {
		tr.SetRules([]Rule{{App: filepath.FromSlash("/bin/one"), Down: 1000}})
		start = time.Now()
		time.AfterFunc(50*time.Millisecond, act)
		c.Down(1_000_000)
		if time.Since(start) > time.Second {
			t.Error("still waiting:", name)
		}
	}
}

func TestProgramNames(t *testing.T) {
	if got := Program("/usr/bin/curl (deleted)"); filepath.ToSlash(got) != "/usr/bin/curl" {
		t.Error(got)
	}
	tr := NewTracker(func(f Flow) string { return fmt.Sprint("/bin/", f.Source.Port()) })
	for port := range uint16(keptApps + 50) {
		tr.Open(flow(port, "192.0.2.1:443"), Proxy, func() {}).Ended()
	}
	count := func() (conns, apps int) {
		tr.mu.Lock()
		defer tr.mu.Unlock()
		return len(tr.conns), len(tr.apps)
	}
	until(t, "programs", func() bool { conns, _ := count(); return conns == 0 })
	if _, apps := count(); apps > keptApps {
		t.Error(apps, "programs are kept")
	}
}

func field(num int, body string) string {
	return string(binary.AppendUvarint([]byte{byte(num<<3 | 2)}, uint64(len(body)))) + body
}

func number(num int, value uint64) string {
	return string(binary.AppendUvarint([]byte{byte(num << 3)}, value))
}

func geoFiles(t *testing.T) string {
	dir := t.TempDir()
	site := func(code string, domains ...string) string { return field(1, field(1, code)+strings.Join(domains, "")) }
	domain := func(kind uint64, value string, attributes ...string) string {
		body := number(1, kind) + field(2, value)
		for _, a := range attributes {
			body += field(3, field(1, a)+number(2, 1))
		}
		return field(2, body)
	}
	country := func(code string, prefixes ...string) string {
		body := field(1, code)
		for _, p := range prefixes {
			prefix := netip.MustParsePrefix(p)
			body += field(2, field(1, string(prefix.Addr().AsSlice()))+number(2, uint64(prefix.Bits())))
		}
		return field(1, body)
	}
	files := map[string]string{
		"geosite.dat": site("CATEGORY-RU", domain(2, "yandex.com")) + site("CATEGORY-GOV-RU", domain(3, "gov.example")) +
			site("CATEGORY-ADS-ALL", domain(0, "adserver"), domain(1, `^ad[0-9]+\.`)) +
			site("SHOP", domain(2, "shop.org"), domain(2, "ads.shop.org", "ads")),
		"geoip.dat": country("RU", "77.88.0.0/16", "77.88.8.0/24", "2a02:6b8::/32") + country("PRIVATE", "10.0.0.0/8", "192.168.0.0/16", "fc00::/7"),
	}
	for name, body := range files {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(body), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	return dir
}

func TestRouter(t *testing.T) {
	dir := geoFiles(t)
	for _, c := range []struct {
		document string
		ads      bool
		host, ip string
		want     Route
	}{
		{`{"mask":1}`, false, "example.org", "192.0.2.1", Proxy},
		{`{"mask":1}`, false, "www.yandex.com", "192.0.2.1", Block},
		{`{"mask":1}`, false, "notyandex.com", "192.0.2.1", Proxy},
		{`{"mask":1}`, false, "gov.example", "192.0.2.1", Block},
		{`{"mask":1}`, false, "www.gov.example", "192.0.2.1", Proxy},
		{`{"mask":1}`, false, "Example.RU.", "192.0.2.1", Block},
		{`{"mask":1}`, false, "", "77.88.8.8", Block},
		{`{"mask":1}`, false, "", "77.88.255.255", Block},
		{`{"mask":1}`, false, "", "77.89.0.0", Proxy},
		{`{"mask":1}`, false, "", "2a02:6b8::1", Block},
		{`{"mask":1,"ipv6":false}`, false, "example.org", "2001:db8::1", Block},
		{`{"mask":4}`, false, "ya.ru", "192.0.2.1", Direct},
		{`{"mask":6}`, false, "", "10.1.2.3", Direct},
		{`{"mask":2}`, false, "", "10.1.2.3", Direct},
		{`{"mask":14}`, false, "", "::ffff:10.1.2.3", Block},
		{`{"mask":1}`, true, "x.adserver.net", "192.0.2.1", Block},
		{`{"mask":1}`, true, "ad12.example.org", "192.0.2.1", Block},
		{`{"mask":1}`, false, "ad12.example.org", "192.0.2.1", Proxy},
		{`{"mask":1,"direct":{"domains":["geosite:shop@ads"]}}`, false, "ads.shop.org", "192.0.2.1", Direct},
		{`{"mask":1,"direct":{"domains":["geosite:shop@ads"]}}`, false, "shop.org", "192.0.2.1", Proxy},
		{`{"mask":1,"direct":{"domains":["full:a.org"]}}`, false, "b.a.org", "192.0.2.1", Proxy},
		{`{"mask":1,"direct":{"domains":["a.org"]},"vpn":{"domains":["keyword:b."]}}`, false, "b.a.org", "192.0.2.1", Proxy},
		{`{"mask":1,"direct":{"domains":["regexp:^a\\d\\."]}}`, false, "a1.org", "192.0.2.1", Direct},
		{`{"mask":4,"direct":{"ips":["geoip:!ru"]}}`, false, "", "8.8.8.8", Direct},
		{`{"mask":4,"block":{"ips":["geoip:!ru"]}}`, false, "", "77.88.8.8", Direct},
		{`{"mask":1,"block":{"ips":["192.0.2.7","198.51.100.0/24"]}}`, false, "", "192.0.2.7", Block},
		{`{"mask":1,"block":{"ips":["192.0.2.7","198.51.100.0/24"]}}`, false, "", "198.51.101.0", Proxy},
	} {
		r, err := NewRouter(dir, []byte(c.document), c.ads)
		if err != nil {
			t.Fatal(c.document, err)
		}
		if got := r.Route(c.host, netip.MustParseAddr(c.ip)); got != c.want {
			t.Errorf("%+v: %d", c, got)
		}
	}
	for _, bad := range []string{``, `{}`, `{"mask":3}`, `{"mask":16}`, `{"mask":1,"vpn":{"domains":["geosite:none"]}}`,
		`{"mask":1,"vpn":{"ips":["geoip:none"]}}`, `{"mask":1,"vpn":{"ips":["10.0.0.0/33"]}}`, `{"mask":1,"vpn":{"domains":["ext:file"]}}`} {
		if _, err := NewRouter(dir, []byte(bad), false); err == nil {
			t.Error("accepted", bad)
		}
	}
}

func TestProfiles(t *testing.T) {
	good := `{"protocol":"vless","settings":{"vnext":[{"address":"192.0.2.1","port":443,"users":[{"id":"u","encryption":"none","flow":"f"}]}]},
		"streamSettings":{"network":"raw","security":"tls","tlsSettings":{"serverName":"a.org","alpn":"h2,http/1.1"}}}`
	hops, err := Hops([]byte(`{"outbounds":[` + good + `,{"protocol":"blackhole"}]}`))
	if err != nil || len(hops) != 1 {
		t.Fatal(err, len(hops))
	}
	if h := hops[0]; h.Address.String() != "192.0.2.1:443" || h.ID != "u" || h.Flow != "f" || h.Network != "tcp" || h.TLS.ServerName != "a.org" || len(h.TLS.ALPN) != 2 {
		t.Errorf("%+v", h)
	}
	if hops, err := Hops([]byte(`{"chain":true,"outbounds":[` + good + `,` + good + `]}`)); err != nil || len(hops) != 2 {
		t.Error("a chain:", err)
	}
	flat := `{"outbounds":[{"protocol":"hysteria","settings":{"address":"192.0.2.1","port":443,"version":2},
		"streamSettings":{"network":"hysteria","security":"tls","hysteriaSettings":{"version":2,"auth":"p"}}}]}`
	if hops, err := Hops([]byte(flat)); err != nil || hops[0].Password != "p" {
		t.Error("hysteria:", err)
	}
	for name, change := range map[string][2]string{
		"unknown field":   {`"network"`, `"sockopt":{},"network"`},
		"a name":          {`192.0.2.1`, `a.org`},
		"this computer":   {`192.0.2.1`, `127.0.0.1`},
		"no encryption":   {`"security":"tls"`, `"security":"none"`},
		"no check":        {`"serverName"`, `"allowInsecure":true,"serverName"`},
		"other transport": {`"raw"`, `"kcp"`},
		"no user":         {`"id":"u"`, `"id":""`},
		"other protocol":  {`"vless"`, `"freedom"`},
	} {
		if _, err := Hops([]byte(`{"outbounds":[` + strings.Replace(good, change[0], change[1], 1) + `]}`)); err == nil {
			t.Error("accepted:", name)
		}
	}
	for _, bad := range []string{``, `{}`, `{"outbounds":[]}`, `{"chain":true,"outbounds":[` + good + `]}`} {
		if _, err := Hops([]byte(bad)); err == nil {
			t.Error("accepted", bad)
		}
	}
}

func TestInspect(t *testing.T) {
	var asked []netip.AddrPort
	found := Inspect(func(_ context.Context, target netip.AddrPort) (net.Conn, error) {
		asked = append(asked, target)
		return nil, errors.New("dead")
	})
	// A server that does not answer is not asked about IPv6.
	if found.Ms != -1 || found.IPv6 || len(asked) != 1 || asked[0] != probeTarget {
		t.Error(found, asked)
	}
	// The service gets one flat object.
	found = Inspection{Exit: Exit{Ms: 5, IP: "192.0.2.1", Country: "DE"}, IPv6: true}
	if raw, _ := json.Marshal(found); string(raw) != `{"ms":5,"ip":"192.0.2.1","country":"DE","other":"","ipv6":true}` {
		t.Error(string(raw))
	}
}

func TestIPv6WaitsForTheServer(t *testing.T) {
	tr := tracker()
	route := func(target string, route Route) Route { return tr.Open(flow(1001, target), route, func() {}).Route }
	dead := func(context.Context, netip.AddrPort) (net.Conn, error) { return nil, errors.New("dead") }
	var told []bool
	six := IPv6{Tracker: tr, Log: func(string) {}, Announce: func(works bool) error { told = append(told, works); return nil }}
	six.Start(Tunnel{IPv6: true, Auto6: true}, nil, dead)
	if route("[2001:db8::1]:443", Proxy) != Block || route("192.0.2.1:443", Proxy) != Proxy || route("[2001:db8::1]:443", Direct) != Direct {
		t.Error("IPv6 went to a server that may not reach it")
	}
	if tr.SetRules([]Rule{{App: filepath.FromSlash("/bin/one"), Route: "vpn"}}); route("[2001:db8::1]:443", Direct) != Block {
		t.Error("also by the rule of a program")
	}
	// The answer of a server that is no longer in use does not count.
	old := six.turn
	six.Look(dead)
	if six.settle(old); six.Works() || route("[2001:db8::1]:443", Proxy) != Block {
		t.Error("an old answer let IPv6 in")
	}
	if six.settle(six.turn); !six.Works() || route("[2001:db8::1]:443", Proxy) != Proxy {
		t.Error("IPv6 stays out")
	}
	// Another server takes a moment to answer. The system hears of it only when it has no IPv6.
	if six.Look(dead); !slices.Equal(told, []bool{false, true}) {
		t.Error("told", told)
	}
	if six.giveUp(six.turn); !slices.Equal(told, []bool{false, true, false}) {
		t.Error("told", told)
	}
	told = nil
	six.Start(Tunnel{IPv6: true}, nil, dead)
	if six.Works() || route("[2001:db8::1]:443", Proxy) != Proxy || !slices.Equal(told, []bool{false, true}) {
		t.Error("IPv6 that is always on waits", told)
	}
	if six.Stop(); !slices.Equal(told, []bool{false, true, false}) {
		t.Error("told", told)
	}
	last := six.turn + 1
	six.Start(Tunnel{IPv6: true}, json.RawMessage(`{"mask":1,"ipv6":false}`), dead)
	if told[len(told)-1] || six.turn != last || six.Works() {
		t.Error("IPv6 that is off", told)
	}
}

func TestRevival(t *testing.T) {
	if len(homeAddresses()) == 0 {
		t.Skip("no network")
	}
	try := func(answers ...bool) (renewed int, gaveUp bool) {
		r := Revival{Renew: func() { renewed++ }, GiveUp: func() { gaveUp = true }, Log: func(string) {}, patience: 1}
		r.Alive = func() bool {
			if len(answers) == 0 {
				return false
			}
			answer := answers[0]
			answers = answers[1:]
			return answer
		}
		r.revive(&clock{stop: make(chan struct{}), last: time.Now()}, true)
		return
	}
	done := make(chan struct{})
	go func() {
		defer close(done)
		if renewed, gaveUp := try(true); renewed != 1 || gaveUp {
			t.Error("after sleep:", renewed, gaveUp)
		}
	}()
	if renewed, gaveUp := try(false, true); renewed != 2 || gaveUp {
		t.Error("the second try:", renewed, gaveUp)
	}
	if renewed, gaveUp := try(); renewed != 2 || !gaveUp {
		t.Error("a tunnel that stays dead:", renewed, gaveUp)
	}
	<-done
	a, b := netip.MustParsePrefix("192.0.2.1/32"), netip.MustParsePrefix("2001:db8::/64")
	one, both := map[netip.Prefix]bool{a: true}, map[netip.Prefix]bool{a: true, b: true}
	if lost(one, both) || !lost(both, one) {
		t.Error("only an address that is gone matters")
	}
	if !own(netip.MustParseAddr("10.177.77.2")) || own(netip.MustParseAddr("10.0.0.2")) {
		t.Error("the address of the tunnel is not one of a network")
	}
}

func TestServe(t *testing.T) {
	out, in := io.Pipe()
	go Serve(strings.NewReader(`{"id":1,"cmd":"a"}`+"\n"), in, func(r *Request) (any, error) { return r.Cmd, nil })
	var got answer
	if err := json.NewDecoder(out).Decode(&got); err != nil || got.ID != 1 || got.Value != "a" {
		t.Error(got, err)
	}
	if _, err := careful(func(*Request) (any, error) { panic("x") }, nil); err == nil {
		t.Error("a panic is not an error")
	}
	if _, err := careful(func(*Request) (any, error) { return nil, errors.New("no") }, nil); err == nil || err.Error() != "no" {
		t.Error(err)
	}
}

func TestLog(t *testing.T) {
	var l Log
	l.SetLevel(2, false)
	l.Add(3, "no")
	l.Add(2, "one\ntwo")
	l.Access("no")
	if got := strings.Split(l.Since(0), "\n"); len(got) != 2 || got[0] != "1" || !strings.HasSuffix(got[1], "one two") {
		t.Error(got)
	}
	if got := l.Since(1); got != "1" {
		t.Error(got)
	}
	l.SetLevel(2, true)
	for range keptLines + 5 {
		l.Access("line")
	}
	if got := strings.Count(l.Since(0), "\n"); got != keptLines {
		t.Error(got)
	}
}
