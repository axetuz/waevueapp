package main

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"

	"github.com/xtls/xray-core/common/geodata"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/routing"
	rs "github.com/xtls/xray-core/features/routing/session"
	"google.golang.org/protobuf/proto"
)

// router builds the core with the local rules and returns the way of a connection: its outbound tag.
func router(t *testing.T, geo, local string) func(ip, domain string) string {
	t.Helper()
	t.Setenv(platform.AssetLocation, geo)
	raw, err := os.ReadFile("fixtures/example.json")
	if err != nil {
		t.Fatal(err)
	}
	cfg, _, err := compileRouted(raw, 1400, false, []byte(local))
	if err != nil {
		t.Fatal(local, err)
	}
	cfg.Inbound = nil
	x, err := core.New(cfg)
	if err != nil {
		t.Fatal(local, err)
	}
	t.Cleanup(func() { x.Close() })
	r := x.GetFeature(routing.RouterType()).(routing.Router)
	return func(ip, domain string) string {
		ob := &session.Outbound{Target: xnet.TCPDestination(xnet.ParseAddress(ip), 443)}
		if domain != "" {
			ob.RouteTarget = xnet.TCPDestination(xnet.DomainAddress(domain), 443)
		}
		route, err := r.PickRoute(rs.AsRoutingContext(session.ContextWithOutbounds(context.Background(), []*session.Outbound{ob})))
		if err != nil {
			return "default"
		}
		return route.GetOutboundTag()
	}
}

func rules(key string, list ...string) string {
	b, _ := json.Marshal(map[string]any{"preset": 2, "vpn": map[string]any{key: list}})
	return string(b)
}

func TestRuleKinds(t *testing.T) {
	dir, _ := filepath.Abs(assets)
	const any = "203.0.113.1"
	for _, tc := range []struct {
		key, rule, ip, domain string
		match                 bool
	}{
		{"domains", "example.org", any, "www.example.org", true},
		{"domains", "domain:example.org", any, "www.example.org", true},
		{"domains", "domain:ru", any, "example.ru", true},
		{"domains", "domain:ru", any, "example.rue", false},
		{"domains", "full:example.org", any, "example.org", true},
		{"domains", "full:example.org", any, "www.example.org", false},
		{"domains", "keyword:exam", any, "my-example.org", true},
		{"domains", "keyword:exam", any, "other.org", false},
		{"domains", `regexp:^cdn[0-9]{1,3}\.example\.org$`, any, "cdn12.example.org", true},
		{"domains", `regexp:^cdn[0-9]{1,3}\.example\.org$`, any, "cdn1234.example.org", false},
		{"domains", "geosite:google", any, "www.google.com", true},
		{"domains", "geosite:google", any, "yandex.ru", false},
		{"domains", "geosite:google@ads", any, "googleadservices.com", true},
		{"domains", "geosite:google@ads", any, "www.google.com", false},
		{"domains", "geosite:geolocation-!cn", any, "www.google.com", true},
		{"ips", "192.0.2.0/24", "192.0.2.7", "", true},
		{"ips", "2001:4860:4860::8888", "2001:4860:4860::8888", "", true},
		{"ips", "geoip:us", "8.8.8.8", "", true},
		{"ips", "geoip:us", "2600:1f18::1", "", true},
		{"ips", "geoip:us", "77.88.8.8", "", false},
		{"ips", "geoip:ru", "77.88.8.8", "www.google.com", true},
		{"ips", "geoip:!us", "77.88.8.8", "", true},
		{"ips", "geoip:!us", "8.8.8.8", "", false},
	} {
		if got := router(t, dir, rules(tc.key, tc.rule))(tc.ip, tc.domain); (got == "proxy") != tc.match {
			t.Errorf("%s for %s %s: %s", tc.rule, tc.ip, tc.domain, got)
		}
	}
}

func TestRuleOrder(t *testing.T) {
	dir, _ := filepath.Abs(assets)
	way := router(t, dir, `{"preset":2,"block":{"domains":["geosite:tiktok"]},"vpn":{"domains":["geosite:vk"],"ips":["geoip:us"]},"direct":{"domains":["geosite:google"],"ips":["geoip:us","geoip:de"]}}`)
	for _, tc := range [][3]string{
		{"8.8.8.8", "www.tiktok.com", blockTag},       // blocking comes first
		{"77.88.8.8", "vk.com", "proxy"},              // own rules before the built-in «Россия напрямую»
		{"77.88.8.8", "example.org", directTag},       // built-in
		{"8.8.8.8", "example.org", "proxy"},           // the same country in two lists: the VPN wins
		{"203.0.113.1", "google.com", directTag},      // no address rule matches
		{"101.101.101.101", "example.org", "default"}, // nothing matches: the first outbound
	} {
		if got := way(tc[0], tc[1]); got != tc[2] {
			t.Errorf("%v: %s", tc, got)
		}
	}
}

func TestRulesRejected(t *testing.T) {
	for _, bad := range []string{"", "localhost", "a..b", "-", "ext:file:x", "ext-domain:x:y", "geosite:", "geosite:a b", "geosite:x@", "geosite:../x",
		"geosite:x:y", "regexp:", "regexp:(", "keyword:", "keyword:a/b", "full:", "domain:a..b", "dotless:x", "GEOSITE:x", "geoip:ru"} {
		if domainRule(bad) != "" {
			t.Errorf("domain %q accepted", bad)
		}
	}
	for _, bad := range []string{"", "1.2.3", "1.2.3.4/33", "fe80::1%en0", "geoip:", "geoip:!!ru", "geoip:ru~1", "ext:geoip.dat:ru", "!geoip:ru", "geosite:x"} {
		if validIP(bad) {
			t.Errorf("address %q accepted", bad)
		}
	}
	// Well written, but there is no such category: the whole profile is refused, nothing is skipped.
	dir, _ := filepath.Abs(assets)
	t.Setenv(platform.AssetLocation, dir)
	raw, _ := os.ReadFile("fixtures/example.json")
	for _, local := range []string{rules("domains", "geosite:no-such-category"), rules("ips", "geoip:qq")} {
		if _, _, err := compileRouted(raw, 1400, false, []byte(local)); err == nil {
			t.Errorf("%s accepted", local)
		}
	}
}

// The files for iOS have large countries in parts, see cmd/geosplit. Rules must work the same.
func TestCutCountries(t *testing.T) {
	data, err := os.ReadFile(filepath.Join(assets, "geoip.dat"))
	if err != nil {
		t.Fatal(err)
	}
	var list, cut geodata.GeoIPList
	if err := proto.Unmarshal(data, &list); err != nil {
		t.Fatal(err)
	}
	for _, e := range list.Entry {
		if e.Code != "US" {
			if e.Code == "RU" || e.Code == "PRIVATE" {
				cut.Entry = append(cut.Entry, e)
			}
			continue
		}
		i := 0
		for part := range slices.Chunk(e.Cidr, len(e.Cidr)/3+1) {
			i++
			cut.Entry = append(cut.Entry, &geodata.GeoIP{Code: fmt.Sprintf("US~%d", i), Cidr: part})
		}
	}
	dir := t.TempDir()
	out, _ := proto.Marshal(&cut)
	sites, _ := os.ReadFile(filepath.Join(assets, "geosite.dat"))
	for name, body := range map[string][]byte{"geoip.dat": out, "geosite.dat": sites, "geoip.parts": []byte("us 3\n")} {
		if err := os.WriteFile(filepath.Join(dir, name), body, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	text, err := geoIndex(dir)
	if err != nil || !strings.Contains(text, "ip\tus\t270862\n") || strings.Contains(text, "~") {
		t.Fatal("index of a cut file", err)
	}
	whole, _ := filepath.Abs(assets)
	for _, rule := range []string{"geoip:us", "geoip:!us"} {
		a, b := router(t, whole, rules("ips", rule)), router(t, dir, rules("ips", rule))
		for _, e := range list.Entry {
			if e.Code != "US" && e.Code != "RU" {
				continue
			}
			for i := 0; i < len(e.Cidr); i += 997 {
				ip := xnet.IP(e.Cidr[i].Ip).String()
				if x, y := a(ip, ""), b(ip, ""); x != y {
					t.Fatalf("%s for %s: %s and %s", rule, ip, x, y)
				}
			}
		}
	}
}

func TestRuleKindForApps(t *testing.T) {
	for rule, want := range map[string]int{
		"example.org": 1, "full:a.example.org": 1, "keyword:ads": 1, `regexp:^a{1,3}\.example\.org$`: 1, "geosite:google@ads": 1,
		"192.0.2.1": 2, "192.0.2.0/24": 2, "2001:db8::/32": 2, "geoip:ru": 2, "geoip:!ru": 2,
		"": 0, "1.2.3": 0, "999.1.1.1": 0, "1.2.3.4/33": 0, "localhost": 0, "regexp:(?=a)": 0, "ext:file:x": 0, "https://example.org": 0,
	} {
		if got := ruleKind(rule); got != want {
			t.Errorf("%q: %d, want %d", rule, got, want)
		}
	}
}

func TestMissingRule(t *testing.T) {
	for rule, want := range map[string]string{"geosite:google@ads": "", "geosite:no-such": "geosite:no-such", "example.org": ""} {
		if got := missingRule(assets, []byte(rules("domains", rule))); got != want {
			t.Errorf("%q: %q", rule, got)
		}
	}
	for rule, want := range map[string]string{"geoip:!ru": "", "geoip:qq": "geoip:qq", "192.0.2.1": ""} {
		if got := missingRule(assets, []byte(rules("ips", rule))); got != want {
			t.Errorf("%q: %q", rule, got)
		}
	}
}
