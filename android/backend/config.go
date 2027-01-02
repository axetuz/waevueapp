package main

import (
	"encoding/json"
	"errors"
	"net/netip"
	"strconv"
	"strings"
	"sync/atomic"

	_ "github.com/xtls/xray-core/app/dispatcher"
	_ "github.com/xtls/xray-core/app/log"
	_ "github.com/xtls/xray-core/app/policy"
	_ "github.com/xtls/xray-core/app/proxyman/inbound"
	_ "github.com/xtls/xray-core/app/proxyman/outbound"
	_ "github.com/xtls/xray-core/app/router"
	_ "github.com/xtls/xray-core/app/stats"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf"
	_ "github.com/xtls/xray-core/proxy/blackhole"
	_ "github.com/xtls/xray-core/proxy/hysteria"
	_ "github.com/xtls/xray-core/proxy/trojan"
	_ "github.com/xtls/xray-core/proxy/vless/outbound"
	_ "github.com/xtls/xray-core/proxy/vmess/outbound"
	_ "github.com/xtls/xray-core/transport/internet/grpc"
	_ "github.com/xtls/xray-core/transport/internet/hysteria"
	_ "github.com/xtls/xray-core/transport/internet/splithttp"
	_ "github.com/xtls/xray-core/transport/internet/tagged/taggedimpl"
	_ "github.com/xtls/xray-core/transport/internet/tcp"
	_ "github.com/xtls/xray-core/transport/internet/websocket"
)

// The servers of a chain: this, the number of the chain and the place in it.
const hopTag = "waevue-local-hop-"

var chains atomic.Uint64

type object = map[string]any
type endpoint struct {
	addr netip.AddrPort
	udp  bool
}
type endpoints map[endpoint]bool

var invalid = errors.New("unsupported or unsafe Xray profile")

func only(m object, keys string) bool {
	if m == nil {
		return false
	}
	for k := range m {
		if strings.ContainsAny(k, " \n\t") || !strings.Contains(" "+keys+" ", " "+k+" ") {
			return false
		}
	}
	return true
}

func checkOutbound(o object, allowed endpoints) bool {
	if !only(o, "protocol settings streamSettings tag") {
		return false
	}
	s, _ := o["streamSettings"].(object)
	if !only(s, "network security tlsSettings realitySettings wsSettings grpcSettings xhttpSettings hysteriaSettings") {
		return false
	}
	if (o["protocol"] == "hysteria") != (s["network"] == "hysteria") {
		return false
	}
	switch s["network"] {
	case "xhttp":
		x, _ := s["xhttpSettings"].(object)
		if !only(x, "host path mode") || s["security"] != "reality" {
			return false
		}
	case "hysteria":
		h, _ := s["hysteriaSettings"].(object)
		auth, _ := h["auth"].(string)
		if s["security"] != "tls" || !only(h, "auth version") || h["version"] != float64(2) || auth == "" {
			return false
		}
	case nil, "tcp", "raw":
	case "ws":
		ws, _ := s["wsSettings"].(object)
		if !only(ws, "host path headers") {
			return false
		}
	case "grpc":
		g, _ := s["grpcSettings"].(object)
		if !only(g, "serviceName authority multiMode") {
			return false
		}
	default:
		return false
	}
	switch s["security"] {
	case "tls":
		t, _ := s["tlsSettings"].(object)
		if !only(t, "serverName fingerprint alpn minVersion enableSessionResumption allowInsecure pinnedPeerCertSha256") ||
			(t["allowInsecure"] != nil && t["allowInsecure"] != false) {
			return false
		}
		if fp, _ := t["fingerprint"].(string); strings.EqualFold(fp, "unsafe") {
			return false
		}
		if t["minVersion"] == nil {
			t["minVersion"] = "1.2"
		}
		if t["minVersion"] != "1.2" && t["minVersion"] != "1.3" {
			return false
		}
		delete(s, "realitySettings")
	case "reality":
		r, _ := s["realitySettings"].(object)
		if !only(r, "serverName fingerprint publicKey password shortId spiderX mldsa65Verify") {
			return false
		}
		delete(s, "tlsSettings")
	default:
		return false
	}
	settings, _ := o["settings"].(object)
	if settings == nil {
		return false
	}
	peer := settings
	var list string
	switch o["protocol"] {
	case "vless", "vmess":
		list = "vnext"
	case "trojan":
		list = "servers"
	case "hysteria":
		if !only(settings, "version address port") || settings["version"] != float64(2) {
			return false
		}
	default:
		return false
	}
	if entries, ok := settings[list].([]any); ok {
		if !only(settings, list) || len(entries) != 1 {
			return false
		}
		peer, _ = entries[0].(object)
	}
	if !only(peer, "address port users id password flow encryption security level email alterId version") {
		return false
	}
	if users, ok := peer["users"].([]any); ok {
		if len(users) != 1 {
			return false
		}
		user, _ := users[0].(object)
		if !only(user, "id flow encryption security level email alterId") {
			return false
		}
	}
	addr, _ := peer["address"].(string)
	ip, err := netip.ParseAddr(addr)
	port, _ := peer["port"].(float64)
	if err != nil || !ip.IsGlobalUnicast() || ip.Zone() != "" || port < 1 || port > 65535 || port != float64(uint16(port)) {
		return false
	}
	allowed[endpoint{netip.AddrPortFrom(ip.Unmap(), uint16(port)), o["protocol"] == "hysteria"}] = true
	return true
}

// Only let the imported document select authenticated remote transports and routing.
// Never pass user-defined listeners, scripts, environment or filesystem paths to core.
func compile(raw []byte) (config *core.Config, allowed endpoints, err error) {
	return compileWithOptions(raw, 1400, false)
}

func compileWithOptions(raw []byte, mtu int, blockAds bool) (config *core.Config, allowed endpoints, err error) {
	return compileRouted(raw, mtu, blockAds, nil)
}

func compileRouted(raw []byte, mtu int, blockAds bool, local []byte) (config *core.Config, allowed endpoints, err error) {
	return compileAdjusted(raw, mtu, blockAds, local, nil)
}

// adjust may change the finished document before Xray reads it: the desktop sets up its interface there.
func compileAdjusted(raw []byte, mtu int, blockAds bool, local []byte, adjust func(object)) (config *core.Config, allowed endpoints, err error) {
	if mtu < 1280 || mtu > 1500 {
		return nil, nil, invalid
	}
	defer func() {
		if recover() != nil {
			config = nil
			allowed = nil
			err = invalid
		}
	}()
	var profile object
	if len(raw) > 1024*1024 || json.Unmarshal(raw, &profile) != nil || !only(profile, "remarks log inbounds outbounds routing chain") {
		return nil, nil, invalid
	}
	outs, _ := profile["outbounds"].([]any)
	if len(outs) == 0 || len(outs) > 32 {
		return nil, nil, invalid
	}
	_, chain := profile["chain"]
	if chain && (len(local) == 0 || profile["chain"] != true || len(outs) < 2 || profile["routing"] != nil) {
		return nil, nil, invalid
	}
	allowed = make(endpoints)
	// Hops of different chains never have the same tag, see newCore.
	hop := hopTag + strconv.FormatUint(chains.Add(1), 10) + "-"
	tags := map[string]bool{}
	for i, item := range outs {
		o, _ := item.(object)
		if chain {
			// Only the entry may open a physical socket.
			targets := make(endpoints)
			if i == 0 {
				targets = allowed
			}
			if !checkOutbound(o, targets) {
				return nil, nil, invalid
			}
			o["tag"] = hop + strconv.Itoa(i)
			if i > 0 {
				o["streamSettings"].(object)["sockopt"] = object{"dialerProxy": outs[i-1].(object)["tag"]}
			}
			continue
		}
		tag, _ := o["tag"].(string)
		if tags[tag] || strings.HasPrefix(tag, "waevue-local-") {
			return nil, nil, invalid
		}
		tags[tag] = true
		if o["protocol"] == "blackhole" && i > 0 {
			outs[i] = object{"protocol": "blackhole", "tag": tag}
		} else if !checkOutbound(o, allowed) {
			return nil, nil, invalid
		}
	}
	if chain {
		// Unmatched traffic uses the first outbound, the exit.
		for i, j := 0, len(outs)-1; i < j; i, j = i+1, j-1 {
			outs[i], outs[j] = outs[j], outs[i]
		}
	}
	var safe object
	json.Unmarshal([]byte(`{
 "log":{"loglevel":"none","access":"none","error":"none"},
 "stats":{},"policy":{"system":{"statsInboundUplink":true,"statsInboundDownlink":true}},
 "inbounds":[{"protocol":"tun","tag":"vpn","settings":{"name":"waevue","mtu":1400},
 "sniffing":{"enabled":true,"destOverride":["http","tls","quic"],"routeOnly":true}}]
 }`), &safe)
	safe["inbounds"].([]any)[0].(object)["settings"].(object)["mtu"] = mtu
	safe["outbounds"] = outs
	if profile["routing"] != nil {
		r, _ := profile["routing"].(object)
		if !only(r, "domainStrategy rules") || (r["domainStrategy"] != nil && !strings.EqualFold(r["domainStrategy"].(string), "AsIs")) {
			return nil, nil, invalid
		}
		rules, _ := r["rules"].([]any)
		if rules == nil || len(rules) > 512 {
			return nil, nil, invalid
		}
		for _, item := range rules {
			rule, _ := item.(object)
			if !only(rule, "type domain ip network port protocol outboundTag ruleTag") || !tags[rule["outboundTag"].(string)] {
				return nil, nil, invalid
			}
			for _, k := range []string{"domain", "ip"} {
				if rule[k] == nil {
					continue
				}
				entries, ok := rule[k].([]any)
				if !ok {
					return nil, nil, invalid
				}
				for _, v := range entries {
					str := strings.ToLower(strings.TrimSpace(v.(string)))
					if strings.Contains(str, "ext:") || strings.Contains(str, "ext-") || (strings.ContainsAny(str, "\\") && !(k == "domain" && strings.HasPrefix(str, "regexp:"))) {
						return nil, nil, invalid
					}
				}
			}
		}
		safe["routing"] = r
	}
	if applyRoutes(safe, local, blockAds) != nil {
		return nil, nil, invalid
	}
	if adjust != nil {
		adjust(safe)
	}
	b, e := json.Marshal(safe)
	var c conf.Config
	if e != nil || json.Unmarshal(b, &c) != nil {
		return nil, nil, invalid
	}
	config, err = c.Build()
	return
}
