package main

import (
	"context"
	"encoding/json"
	"io"
	"net"
	"net/netip"
	"os"
	"strings"
	"testing"
	"time"

	C "github.com/metacubex/mihomo/constant"

	"waevue.cfd/kit"
)

const reality = `"security":"reality","realitySettings":{"serverName":"a.org","publicKey":"jNXHt1yRo0vDuchQlIP6Z0ZvjT3KtzVI-T4E7RoLJS0","shortId":"01ab"}`
const secure = `"security":"tls","tlsSettings":{"serverName":"a.org","fingerprint":"firefox","alpn":["h2"]}`

func profile(protocol, user, stream string) []byte {
	list := `"vnext":[{"address":"192.0.2.1","port":443,"users":[` + user + `]}]`
	switch protocol {
	case "trojan":
		list = `"servers":[{"address":"192.0.2.1","port":443,"password":"p"}]`
	case "hysteria":
		list = `"address":"192.0.2.1","port":443,"version":2`
	}
	return []byte(`{"outbounds":[{"protocol":"` + protocol + `","settings":{` + list + `},"streamSettings":{` + stream + `}}]}`)
}

func TestProfiles(t *testing.T) {
	user := `{"id":"11111111-2222-4333-8444-555555555555","encryption":"none"}`
	vmess := `{"id":"11111111-2222-4333-8444-555555555555","security":"auto","alterId":0}`
	vision := strings.Replace(user, `"none"`, `"none","flow":"xtls-rprx-vision"`, 1)
	for name, c := range map[string]struct {
		raw  []byte
		good bool
	}{
		"vless":           {profile("vless", user, `"network":"tcp",`+secure), true},
		"vision, reality": {profile("vless", vision, `"network":"tcp",`+reality), true},
		"xhttp":           {profile("vless", user, `"network":"xhttp","xhttpSettings":{"path":"/x","mode":"auto"},`+reality), true},
		"ws":              {profile("vless", user, `"network":"ws","wsSettings":{"path":"/w","host":"b.org"},`+secure), true},
		"grpc":            {profile("vless", user, `"network":"grpc","grpcSettings":{"serviceName":"s"},`+secure), true},
		"vmess":           {profile("vmess", vmess, `"network":"ws","wsSettings":{"path":"/w"},`+secure), true},
		"trojan":          {profile("trojan", "", `"network":"tcp",`+secure), true},
		"hysteria":        {profile("hysteria", "", `"network":"hysteria","hysteriaSettings":{"version":2,"auth":"p"},`+secure), true},
		"grpc multi":      {profile("vless", user, `"network":"grpc","grpcSettings":{"serviceName":"s","multiMode":true},`+secure), false},
		"ml-dsa":          {profile("vless", user, `"network":"tcp",`+strings.Replace(reality, `"shortId"`, `"mldsa65Verify":"x","shortId"`, 1)), false},
		"tls 1.3 only":    {profile("vless", user, `"network":"tcp",`+strings.Replace(secure, `"alpn"`, `"minVersion":"1.3","alpn"`, 1)), false},
		"no key":          {profile("vless", user, `"network":"tcp","security":"reality","realitySettings":{"serverName":"a.org"}`), false},
		"bad key":         {profile("vless", user, `"network":"tcp",`+strings.Replace(reality, "jNXH", "", 1)), false},
		"other flow":      {profile("vless", strings.Replace(user, `"none"`, `"none","flow":"xtls-rprx-direct-x"`, 1), `"network":"tcp",`+secure), false},
	} {
		exit, err := newExit(c.raw)
		if (err == nil) != c.good {
			t.Errorf("%s: %v", name, err)
		}
		if err == nil {
			exit.close()
		}
	}
	one := string(profile("vless", user, `"network":"tcp",`+secure))
	hop := one[len(`{"outbounds":[`) : len(one)-2]
	exit, err := newExit([]byte(`{"chain":true,"outbounds":[` + hop + "," + strings.Replace(hop, "192.0.2.1", "192.0.2.2", 1) + `]}`))
	if err != nil || len(exit.hops) != 2 || exit.exit().Addr() != "192.0.2.2:443" {
		t.Error("a chain:", err)
	}
	for _, request := range []kit.Request{{Cmd: "check", Profile: []byte(one)}, {Cmd: "check", Profile: []byte("{}")}} {
		if got, err := handle(&request); err != nil || got != (len(request.Profile) > 2) {
			t.Error(got, err)
		}
	}
	for _, cmd := range []string{"", "info", "switch"} {
		if _, err := handle(&kit.Request{Cmd: cmd, Profile: []byte(one)}); err == nil {
			t.Errorf("%q was accepted without a tunnel", cmd)
		}
	}
}

func TestGuard(t *testing.T) {
	listener := echo(t)
	address := netip.MustParseAddrPort(listener.Addr().String())
	s := &server{}
	g := &guard{s, address}
	if _, err := g.DialContext(context.Background(), "tcp", "127.0.0.1:1"); err != errForbidden {
		t.Error("another address:", err)
	}
	if _, err := g.ListenPacket(context.Background(), "udp", "", netip.MustParseAddrPort("127.0.0.1:1")); err != errForbidden {
		t.Error("another address:", err)
	}
	conn, err := g.DialContext(context.Background(), "tcp", address.String())
	if err != nil {
		t.Fatal(err)
	}
	s.sockets.Close()
	if _, err := conn.Write([]byte("x")); err == nil {
		t.Error("the connection to a former server stays")
	}
}

func echo(t *testing.T) net.Listener {
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			go io.Copy(conn, conn)
		}
	}()
	return listener
}

// The way of a connection past the interface: route, count, close.
func TestGate(t *testing.T) {
	assets = "../../../android/src/main/assets"
	if _, err := os.Stat(assets + "/geoip.dat"); err != nil {
		t.Skip("no geo files")
	}
	defer func(old *kit.Tracker) { tracker = old }(tracker)
	tracker = kit.NewTracker(func(kit.Flow) string { return "program" })
	routes, _ := json.Marshal(map[string]any{"mask": 1, "direct": map[string]any{"ips": []string{"127.0.0.1"}}, "block": map[string]any{"ips": []string{"127.0.0.2"}}})
	var err error
	if router, err = kit.NewRouter(assets, routes, false); err != nil {
		t.Fatal(err)
	}
	address := netip.MustParseAddrPort(echo(t).Addr().String())
	g := newGate()
	to := func(ip string) *C.Metadata {
		return &C.Metadata{NetWork: C.TCP, SrcIP: netip.MustParseAddr("10.177.77.1"), SrcPort: 1, DstIP: netip.MustParseAddr(ip), DstPort: address.Port()}
	}
	ctx, cancel := context.WithCancel(context.Background())
	conn, err := g.DialContext(ctx, to("127.0.0.1"))
	cancel()
	if err != nil {
		t.Fatal(err)
	}
	conn.Write([]byte("hello"))
	answer := make([]byte, 5)
	if _, err := io.ReadFull(conn, answer); err != nil || string(answer) != "hello" {
		t.Fatal(string(answer), err)
	}
	time.Sleep(50 * time.Millisecond)
	list := tracker.Connections("program")
	if len(list) != 1 || list[0].Route != kit.Direct || list[0].Down != 5 || list[0].Up != 5 {
		t.Fatalf("%+v", list)
	}
	tracker.Close("program", 0, false)
	if _, err := conn.Read(answer); err == nil {
		t.Error("still open")
	}
	blocked, err := g.DialContext(context.Background(), to("127.0.0.2"))
	if err != nil {
		t.Fatal(err)
	}
	blocked.Write([]byte("blocked"))
	if _, err := blocked.Read(answer); err != io.EOF {
		t.Error("blocked:", err)
	}
	blocked.Close()
	if total := tracker.Totals(); total != [2]int64{5, 5} {
		t.Error(total)
	}
	time.Sleep(50 * time.Millisecond)
	if apps := tracker.Apps(); len(apps) != 1 || apps[0].Blocked != 1 || apps[0].Routes[kit.Block][1] != 7 || apps[0].Open != 0 {
		t.Errorf("%+v", apps)
	}
	// Without an exit nothing leaves.
	if _, err := g.DialContext(context.Background(), to("127.0.0.3")); err == nil {
		t.Error("left without an exit")
	}
}
