package main

import (
	"context"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/routing"
	rs "github.com/xtls/xray-core/features/routing/session"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestLocalRoutes(t *testing.T) {
	dir, _ := filepath.Abs("../src/main/assets")
	t.Setenv(platform.AssetLocation, dir)
	raw, e := os.ReadFile("fixtures/example.json")
	if e != nil {
		t.Fatal(e)
	}
	for _, local := range []string{`{"preset":4}`, `{"direct":{"domains":["ext:file"]}}`, `{"vpn":{"ips":["abc"]}}`} {
		if _, _, e := compileRouted(raw, 1400, false, []byte(local)); e == nil {
			t.Fatal("invalid routing accepted")
		}
	}
	local := []byte(`{"preset":2,"block":{"ips":["2001:db8::/32"]},"direct":{"domains":["example.org"],"ips":["192.0.2.0/24"]},"vpn":{"domains":["private.example.org"]}}`)
	for _, doc := range []string{strings.Replace(string(raw), "proxy", directTag, 1), strings.Replace(string(raw), `"outboundTag": "deny"`, `"outboundTag": "waevue-local-direct"`, 1)} {
		if _, _, e := compileRouted([]byte(doc), 1400, false, local); e == nil {
			t.Fatal("remote bypass accepted")
		}
	}
	cfg, _, e := compileRouted(raw, 1400, false, local)
	if e != nil {
		t.Fatal(e)
	}
	cfg.Inbound = nil
	x, e := core.New(cfg)
	if e != nil {
		t.Fatal(e)
	}
	defer x.Close()
	r := x.GetFeature(routing.RouterType()).(routing.Router)
	for _, tc := range [][3]string{{"192.0.2.2", "private.example.org", "proxy"}, {"2001:db8::1", "private.example.org", blockTag}, {"192.0.2.1", "other.com", directTag}, {"203.0.113.1", "www.example.org", directTag}, {"203.0.113.1", "example.ru", directTag}, {"10.0.0.1", "x.org", "deny"}, {"203.0.113.1", "yandex.com", directTag}, {"203.0.113.1", "vk.com", directTag}} {
		ob := &session.Outbound{Target: xnet.TCPDestination(xnet.ParseAddress(tc[0]), 443), RouteTarget: xnet.TCPDestination(xnet.DomainAddress(tc[1]), 443)}
		ctx := session.ContextWithOutbounds(context.Background(), []*session.Outbound{ob})
		route, e := r.PickRoute(rs.AsRoutingContext(ctx))
		if e != nil || route.GetOutboundTag() != tc[2] {
			t.Errorf("%v: %v, %v", tc, e, route)
		}
	}
}

func TestIPv6Off(t *testing.T) {
	dir, _ := filepath.Abs("../src/main/assets")
	t.Setenv(platform.AssetLocation, dir)
	raw, e := os.ReadFile("fixtures/example.json")
	if e != nil {
		t.Fatal(e)
	}
	cfg, _, e := compileRouted(raw, 1400, false, []byte(`{"preset":2,"ipv6":false,"vpn":{"ips":["2001:db8::/32"],"domains":["private.example.org"]}}`))
	if e != nil {
		t.Fatal(e)
	}
	cfg.Inbound = nil
	x, e := core.New(cfg)
	if e != nil {
		t.Fatal(e)
	}
	defer x.Close()
	r := x.GetFeature(routing.RouterType()).(routing.Router)
	for _, tc := range [][3]string{{"2001:db8::1", "example.org", blockTag}, {"2a00:1450::1", "example.ru", blockTag}, {"203.0.113.1", "example.ru", directTag}, {"8.8.8.8", "private.example.org", "proxy"}} {
		ob := &session.Outbound{Target: xnet.TCPDestination(xnet.ParseAddress(tc[0]), 443), RouteTarget: xnet.TCPDestination(xnet.DomainAddress(tc[1]), 443)}
		route, e := r.PickRoute(rs.AsRoutingContext(session.ContextWithOutbounds(context.Background(), []*session.Outbound{ob})))
		if e != nil || route.GetOutboundTag() != tc[2] {
			t.Errorf("%v: %v, %v", tc, e, route)
		}
	}
}
