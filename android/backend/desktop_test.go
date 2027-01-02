//go:build waevue_desktop

package main

import (
	"context"
	"encoding/json"
	"net"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"testing"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/transport/internet"

	"waevue.cfd/kit"
)

func init() {
	permit = func(address net.Addr) func() {
		targets := endpoints{{address.(*net.TCPAddr).AddrPort(), false}: true}
		holdProbe(targets, 1)
		return func() { holdProbe(targets, -1) }
	}
}

// The core connects to the chosen server and to nothing else.
func TestOnlyPermittedAddresses(t *testing.T) {
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	address := listener.Addr().(*net.TCPAddr)
	dial := func() error {
		conn, err := internet.DialSystem(context.Background(), xnet.TCPDestination(xnet.LocalHostIP, xnet.Port(address.Port)), nil)
		if err == nil {
			conn.Close()
		}
		return err
	}
	if dial() == nil {
		t.Error("connected without permission")
	}
	revoke := permit(address)
	if err := dial(); err != nil {
		t.Errorf("refused the permitted address: %v", err)
	}
	revoke()
	if dial() == nil {
		t.Error("connected after the permission ended")
	}
}

func example(t *testing.T) []byte {
	t.Helper()
	dir, _ := filepath.Abs("../src/main/assets")
	t.Setenv(platform.AssetLocation, dir)
	raw, err := os.ReadFile("fixtures/example.json")
	if err != nil {
		t.Fatal(err)
	}
	return raw
}

// Whatever a subscription brings, the tunnel gets one exit with a known tag and no routing.
func TestExitOnly(t *testing.T) {
	cfg, targets, err := compileExit(example(t))
	if err != nil {
		t.Fatal(err)
	}
	if len(cfg.Outbound) != 1 || cfg.Outbound[0].Tag != exitTag || len(targets) != 1 {
		t.Fatalf("%d exits, %d addresses", len(cfg.Outbound), len(targets))
	}
	for _, raw := range []string{``, `null`, `[]`, `{}`, `{"outbounds":[]}`, `{"outbounds":[1]}`,
		`{"outbounds":[{"protocol":"freedom"}]}`, `{"outbounds":[{"protocol":"blackhole"}]}`} {
		if _, _, err := compileExit([]byte(raw)); err == nil {
			t.Errorf("accepted %q", raw)
		}
	}
}

func TestTunnelSettings(t *testing.T) {
	good := kit.Tunnel{MTU: 1400, DNS: []string{"1.1.1.1"}, IPv6: true, Strict: true}
	settings, err := tunnelSettings(good)
	if err != nil {
		t.Fatal(err)
	}
	four, six := 0, 0
	for _, route := range settings["autoSystemRoutingTable"].([]string) {
		if strings.Contains(route, ".") {
			four++
		} else {
			six++
		}
	}
	if four == 0 || four != six {
		t.Errorf("%d IPv4 and %d IPv6 routes", four, six)
	}
	if runtime.GOOS == "darwin" && slices.Contains(settings["autoSystemRoutingTable"].([]string), "0.0.0.0/1") {
		t.Error("this route hides the default one from the sockets on the physical interface")
	}
	if runtime.GOOS == "windows" && settings["autoSystemWfpBlockLeak"].([]string)[0] != "allexceptlan" {
		t.Error("strict protection is not on")
	}
	profile, _, _ := exitOnly(example(t))
	cfg, _, err := compileAdjusted(profile, 1400, false, []byte(`{"mask":1}`), func(safe object) {
		safe["inbounds"].([]any)[0].(object)["settings"] = settings
	})
	if err != nil || len(cfg.Inbound) != 1 {
		t.Fatal("Xray does not take the settings", err)
	}
	for _, dns := range [][]string{nil, {"example.org"}, {"fe80::1%eth0"}, {"1.1.1.1", ""}} {
		bad := good
		if bad.DNS = dns; func() error { _, err := tunnelSettings(bad); return err }() == nil {
			t.Errorf("accepted DNS %q", dns)
		}
	}
}

func TestRules(t *testing.T) {
	example(t)
	rules := []string{"example.org", "192.0.2.0/24", "geosite:google", "geoip:ru", "geosite:no-such-list", "ext:file", "1.2.3"}
	for i, want := range []int{1, 2, 1, 2, -1, 0, 0} {
		if got := checkRules(rules)[i]; got != want {
			t.Errorf("%s: %d, want %d", rules[i], got, want)
		}
	}
}

// A connection through the previous server ends when another one takes over.
func TestTrackedConnectionsClose(t *testing.T) {
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	conn, err := net.Dial("tcp4", listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	track(conn)
	sockets.Close()
	if _, err := conn.Write([]byte("x")); err == nil {
		t.Error("the connection is still open")
	}
}

func TestRequests(t *testing.T) {
	profile := json.RawMessage(example(t))
	for cmd, want := range map[string]any{"check": true, "ipv6": false, "stop": nil} {
		if got, err := handle(&kit.Request{Cmd: cmd, Profile: profile}); err != nil || got != want {
			t.Errorf("%s: %v %v", cmd, got, err)
		}
	}
	// Without a server there is nothing to find out.
	if got, err := handle(&kit.Request{Cmd: "inspect", Profile: json.RawMessage("{}")}); err != nil || got != (kit.Inspection{Exit: kit.Exit{Ms: -1}}) {
		t.Error("inspect:", got, err)
	}
	for _, cmd := range []string{"", "RunCore", "switch", "info"} {
		if _, err := handle(&kit.Request{Cmd: cmd, Profile: profile}); err == nil {
			t.Errorf("%q was accepted without a tunnel", cmd)
		}
	}
}
