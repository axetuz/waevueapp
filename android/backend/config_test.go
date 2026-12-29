package main

import (
	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/core"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestProfile(t *testing.T) {
	dir, _ := filepath.Abs("../src/main/assets")
	t.Setenv(platform.AssetLocation, dir)
	raw, e := os.ReadFile("fixtures/example.json")
	if e != nil {
		t.Fatal(e)
	}
	c, targets, e := compile(raw)
	if e != nil {
		t.Fatal(e)
	}
	if len(c.Inbound) != 1 || c.Inbound[0].Tag != "vpn" || len(targets) != 1 {
		t.Fatal("unexpected interface")
	}
	inst, e := core.New(c)
	if e != nil {
		t.Fatal(e)
	}
	inst.Close()
	regex := strings.Replace(string(raw), "geosite:category-ads-all", `regexp:^example\\.org$`, 1)
	if _, _, e := compile([]byte(regex)); e != nil {
		t.Fatal("escaped regex", e)
	}
	options, _, err := compileWithOptions(raw, 1280, true)
	if err != nil || len(options.Outbound) != len(c.Outbound)+1 {
		t.Fatal("GeoSite block rule", err)
	}
	if _, _, err := compileWithOptions(raw, 1000, false); err == nil {
		t.Fatal("invalid MTU")
	}
	for _, change := range [][2]string{
		{"\"tls\"", "\"none\""},
		{"\"vless\"", "\"freedom\""},
		{"192.0.2.1", "127.0.0.1"},
		{"\"serverName\"", "\"allowInsecure\":true,\"serverName\""},
		{"\"serverName\"", "\"masterKeyLog\":\"file\",\"serverName\""},
		{"\"serverName\"", "\"fingerprint\":\"unsafe\",\"serverName\""},
		{"\"outbounds\"", "\"env\":{},\"outbounds\""},
		{"\"rules\"", "\"script\":\"file\",\"rules\""},
		{"geoip:private", "ext:/file:private"},
		{"\"deny\"", "\"proxy\""},
	} {
		if _, _, err := compile([]byte(strings.Replace(string(raw), change[0], change[1], 1))); err == nil {
			t.Errorf("accepted %v", change)
		}
	}
}
