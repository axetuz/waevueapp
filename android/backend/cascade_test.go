package main

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/xtls/xray-core/app/proxyman"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/routing"
	rs "github.com/xtls/xray-core/features/routing/session"
)

func TestCascade(t *testing.T) {
	dir, _ := filepath.Abs(assets)
	t.Setenv(platform.AssetLocation, dir)
	raw, err := os.ReadFile("fixtures/example.json")
	if err != nil {
		t.Fatal(err)
	}
	var doc struct{ Outbounds []json.RawMessage }
	if err = json.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	first := string(doc.Outbounds[0])
	hops := []string{first, strings.Replace(first, "192.0.2.1", "192.0.2.2", 1), strings.Replace(first, "192.0.2.1", "192.0.2.3", 1)}
	profile := []byte(`{"chain":true,"outbounds":[` + strings.Join(hops, ",") + "]}")
	cfg, allowed, err := compileRouted(profile, 1400, false, []byte(`{"mask":2}`))
	if err != nil {
		t.Fatal(err)
	}
	if len(allowed) != 1 {
		t.Fatal(allowed)
	}
	for ep := range allowed {
		if ep.addr.Addr().String() != "192.0.2.1" {
			t.Fatal(ep)
		}
	}
	hop := strings.TrimSuffix(cfg.Outbound[0].Tag, "2")
	if !strings.HasPrefix(hop, hopTag) {
		t.Fatal("wrong exit")
	}
	for i, want := range []string{hop + "1", hop + "0", ""} {
		out := cfg.Outbound[i]
		v, err := out.SenderSettings.GetInstance()
		if err != nil {
			t.Fatal(err)
		}
		if got := v.(*proxyman.SenderConfig).StreamSettings.GetSocketSettings().GetDialerProxy(); got != want {
			t.Fatalf("%s dials %s, expected %s", out.Tag, got, want)
		}
	}
}

func TestCombinedRoutes(t *testing.T) {
	dir, _ := filepath.Abs("../src/main/assets")
	t.Setenv(platform.AssetLocation, dir)
	raw, err := os.ReadFile("fixtures/example.json")
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := compileRouted(raw, 1400, false, []byte(`{"mask":3}`)); err == nil {
		t.Fatal("exclusive mode combined")
	}
	for _, tc := range []struct {
		local string
		cases [][3]string
	}{
		{`{"mask":1,"direct":{"domains":["example.ru"]},"vpn":{"ips":["77.88.8.8"]}}`, [][3]string{{"203.0.113.1", "example.ru", blockTag}, {"77.88.8.8", "example.org", blockTag}, {"203.0.113.1", "vk.com", blockTag}}},
		{`{"mask":2,"direct":{"domains":["example.ru"]},"vpn":{"ips":["77.88.8.8"]}}`, [][3]string{{"8.8.8.8", "example.ru", blockTag}, {"77.88.8.8", "example.org", blockTag}}},
		{`{"mask":8,"direct":{"domains":["example.ru"]},"vpn":{"ips":["77.88.8.8"]}}`, [][3]string{{"8.8.8.8", "example.ru", blockTag}, {"77.88.8.8", "example.org", blockTag}}},
		{`{"mask":10,"direct":{"domains":["example.ru"]},"vpn":{"ips":["77.88.8.8"]}}`, [][3]string{{"8.8.8.8", "example.ru", blockTag}, {"77.88.8.8", "example.org", blockTag}}},
		{`{"mask":6}`, [][3]string{{"10.0.0.1", "example.org", directTag}, {"8.8.8.8", "example.ru", directTag}}},
		{`{"mask":14}`, [][3]string{{"10.0.0.1", "example.org", blockTag}, {"8.8.8.8", "example.ru", directTag}}},
	} {
		cfg, _, err := compileRouted(raw, 1400, false, []byte(tc.local))
		if err != nil {
			t.Fatal(err)
		}
		cfg.Inbound = nil
		x, err := core.New(cfg)
		if err != nil {
			t.Fatal(err)
		}
		r := x.GetFeature(routing.RouterType()).(routing.Router)
		for _, c := range tc.cases {
			ob := &session.Outbound{Target: xnet.TCPDestination(xnet.ParseAddress(c[0]), 443), RouteTarget: xnet.TCPDestination(xnet.DomainAddress(c[1]), 443)}
			route, e := r.PickRoute(rs.AsRoutingContext(session.ContextWithOutbounds(context.Background(), []*session.Outbound{ob})))
			if e != nil || route.GetOutboundTag() != c[2] {
				t.Errorf("%v: %v %v", c, e, route)
			}
		}
		x.Close()
	}
}
