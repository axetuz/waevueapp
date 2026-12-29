package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/xtls/xray-core/common/geodata"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/core"
	"google.golang.org/protobuf/proto"
)

// heavyRoutes takes the largest categories of both geo files.
func heavyRoutes(t testing.TB, sites, ips int) []byte {
	text, err := geoIndex(assets)
	if err != nil {
		t.Fatal(err)
	}
	type item struct {
		code string
		n    int
	}
	all := map[string][]item{}
	for _, line := range strings.Split(strings.TrimSpace(text), "\n") {
		p := strings.Split(line, "\t")
		n, _ := strconv.Atoi(p[2])
		all[p[0]] = append(all[p[0]], item{p[1], n})
	}
	pick := func(kind string, n int) (list []string) {
		items := all[kind]
		sort.Slice(items, func(i, j int) bool { return items[i].n > items[j].n })
		for _, it := range items[:min(n, len(items))] {
			list = append(list, "geo"+kind+":"+it.code)
		}
		return
	}
	s, i := pick("site", sites), pick("ip", ips)
	third := func(l []string, k int) (part []string) {
		for j := k; j < len(l); j += 3 {
			part = append(part, l[j])
		}
		return
	}
	doc := map[string]any{"preset": 2}
	for k, name := range []string{"block", "vpn", "direct"} {
		doc[name] = map[string]any{"domains": third(s, k), "ips": third(i, k)}
	}
	b, _ := json.Marshal(doc)
	return b
}

func TestHeavyRouting(t *testing.T) {
	dir, _ := filepath.Abs(assets)
	t.Setenv(platform.AssetLocation, dir)
	raw, err := os.ReadFile("fixtures/example.json")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { packs.Store(nil) })
	for _, size := range [][2]int{{0, 0}, {10, 5}, {50, 50}, {250, 250}} {
		local := heavyRoutes(t, size[0], size[1])
		var before, after runtime.MemStats
		runtime.GC()
		runtime.ReadMemStats(&before)
		start := time.Now()
		cfg, _, err := compileRouted(raw, 1400, true, local)
		if err != nil {
			t.Fatal(size, err)
		}
		compiled := time.Since(start)
		cfg.Inbound = nil
		x, err := core.New(cfg)
		if err != nil {
			t.Fatal(size, err)
		}
		total := time.Since(start)
		runtime.GC()
		runtime.ReadMemStats(&after)
		t.Logf("geosite %d, geoip %d: check %v, core %v, kept %.1f MB, system %.1f MB", size[0], size[1], compiled.Round(time.Millisecond),
			total.Round(time.Millisecond), float64(after.HeapAlloc-before.HeapAlloc)/1e6, float64(after.HeapSys)/1e6)
		x.Close()
		runtime.KeepAlive(cfg)
	}
}

// Joined lists lead every address and site the same way as separate ones.
func TestJoinedLists(t *testing.T) {
	dir, _ := filepath.Abs(assets)
	local := string(heavyRoutes(t, 60, 60))
	way := func(from int) func(ip, domain string) string {
		old := packFrom
		packFrom = from
		defer func() { packFrom = old; packs.Store(nil) }()
		r := router(t, dir, local)
		if used := packs.Load() != nil; used != (from < 1000) {
			t.Fatal("joined lists used:", used)
		}
		return r
	}
	separate, joined := way(1000), way(2)
	var ips geodata.GeoIPList
	var sites geodata.GeoSiteList
	for name, list := range map[string]proto.Message{"geoip.dat": &ips, "geosite.dat": &sites} {
		data, _ := os.ReadFile(filepath.Join(assets, name))
		if err := proto.Unmarshal(data, list); err != nil {
			t.Fatal(err)
		}
	}
	ways := map[string]int{}
	same := func(ip, domain string) {
		a, b := separate(ip, domain), joined(ip, domain)
		if a != b {
			t.Fatalf("%s %s: %s, joined %s", ip, domain, a, b)
		}
		ways[a]++
	}
	for _, e := range ips.Entry {
		for i := 0; i < len(e.Cidr); i += 1 + len(e.Cidr)/20 {
			same(xnet.IP(e.Cidr[i].Ip).String(), "")
		}
	}
	for _, e := range sites.Entry {
		for i := 0; i < len(e.Domain); i += 1 + len(e.Domain)/10 {
			if d := e.Domain[i]; d.Type != geodata.Domain_Regex {
				same("192.0.2.1", "a."+strings.TrimPrefix(d.Value, "."))
				same("192.0.2.1", strings.TrimPrefix(d.Value, "."))
			}
		}
	}
	t.Log(ways)
	if len(ways) < 4 {
		t.Error("not all ways were taken")
	}
}
