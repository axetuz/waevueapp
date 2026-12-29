package main

import (
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"

	"github.com/xtls/xray-core/common/geodata"
	"google.golang.org/protobuf/proto"
)

const assets = "../src/main/assets"

// The stream reader finds the same as a full decoding of both files.
func TestGeoIndex(t *testing.T) {
	text, err := geoIndex(assets)
	if err != nil {
		t.Fatal(err)
	}
	got := map[string][]string{}
	for _, line := range strings.Split(strings.TrimSpace(text), "\n") {
		parts := strings.Split(line, "\t")
		got[parts[0]+":"+parts[1]] = parts[2:]
	}
	load := func(name string, m proto.Message) {
		data, err := os.ReadFile(filepath.Join(assets, name))
		if err == nil {
			err = proto.Unmarshal(data, m)
		}
		if err != nil {
			t.Fatal(err)
		}
	}
	var ips geodata.GeoIPList
	var sites geodata.GeoSiteList
	load("geoip.dat", &ips)
	load("geosite.dat", &sites)
	if len(got) != len(ips.Entry)+len(sites.Entry) {
		t.Fatalf("%d categories, want %d", len(got), len(ips.Entry)+len(sites.Entry))
	}
	for _, e := range ips.Entry {
		if v := got["ip:"+strings.ToLower(e.Code)]; len(v) != 1 || v[0] != strconv.Itoa(len(e.Cidr)) {
			t.Errorf("geoip %s: %v, want %d", e.Code, v, len(e.Cidr))
		}
	}
	for _, e := range sites.Entry {
		attrs := map[string]bool{}
		for _, d := range e.Domain {
			for _, a := range d.Attribute {
				attrs[a.Key] = true
			}
		}
		v := got["site:"+strings.ToLower(e.Code)]
		if len(v) == 0 || v[0] != strconv.Itoa(len(e.Domain)) || (len(v) == 2) != (len(attrs) > 0) {
			t.Errorf("geosite %s: %v, want %d and %v", e.Code, v, len(e.Domain), attrs)
			continue
		}
		if len(v) == 2 && len(strings.Split(v[1], ",")) != len(attrs) {
			t.Errorf("geosite %s: attributes %v, want %v", e.Code, v[1], attrs)
		}
	}
	if _, err := geoIndex(t.TempDir()); err == nil {
		t.Error("missing files accepted")
	}
	// Every category the file offers can be used in a rule.
	for name := range got {
		kind, code, _ := strings.Cut(name, ":")
		if kind == "ip" && !validIP("geoip:"+code) || kind == "site" && domainRule("geosite:"+code) == "" {
			t.Errorf("%s cannot be a rule", name)
		}
	}
}

func TestGeoIndexDamaged(t *testing.T) {
	dir := t.TempDir()
	for _, data := range []string{"\x0a", "\x0a\x7f\x0a", "\x0a\xff\xff\xff\xff\xff\xff\xff\xff\xff\xff", "\x0d\x01"} {
		for _, name := range []string{"geoip.dat", "geosite.dat"} {
			if err := os.WriteFile(filepath.Join(dir, name), []byte(data), 0o600); err != nil {
				t.Fatal(err)
			}
		}
		if _, err := geoIndex(dir); err == nil {
			t.Errorf("%q accepted", data)
		}
	}
}

func BenchmarkGeoIndex(b *testing.B) {
	b.ReportAllocs()
	for b.Loop() {
		if _, err := geoIndex(assets); err != nil {
			b.Fatal(err)
		}
	}
}
