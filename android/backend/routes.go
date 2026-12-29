package main

import (
	"encoding/json"
	_ "github.com/xtls/xray-core/proxy/freedom"
	"net/netip"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"

	"github.com/xtls/xray-core/common/platform"
)

const directTag = "waevue-local-direct"
const blockTag = "waevue-local-block"
const proxyTag = "waevue-local-vpn"

type ruleset struct {
	Domains []string `json:"domains"`
	IPs     []string `json:"ips"`
}
type preferences struct {
	Mask   int     `json:"mask"`
	Preset int     `json:"preset"`
	Block  ruleset `json:"block"`
	VPN    ruleset `json:"vpn"`
	Direct ruleset `json:"direct"`
	// iOS: false blocks IPv6 inside the tunnel. The tunnel still takes ::/0, or IPv6 would bypass it.
	IPv6 *bool `json:"ipv6,omitempty"`
}

// A rule is written as in Xray. Domains: a bare name or "domain:" (with subdomains), "full:", "keyword:",
// "regexp:" and "geosite:category", which may end with "@attribute". Addresses: an IP, a network and
// "geoip:code", also "geoip:!code" for everything else. Files ("ext:") stay out of reach.
var (
	label    = regexp.MustCompile(`^[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?$`)
	keyword  = regexp.MustCompile(`^[a-z0-9._-]{1,100}$`)
	siteCode = regexp.MustCompile(`^[a-z0-9][a-z0-9!._-]{0,99}(@!?[a-z0-9_-]{1,50}){0,4}$`)
	ipCode   = regexp.MustCompile(`^!?[a-z0-9][a-z0-9._-]{0,49}$`)
)

const maxRules = 512

func validName(name string, dots bool) bool {
	if name == "" || len(name) > 253 || dots && !strings.Contains(name, ".") {
		return false
	}
	digits := true
	for _, part := range strings.Split(name, ".") {
		if !label.MatchString(part) {
			return false
		}
		digits = digits && strings.Trim(part, "0123456789") == ""
	}
	// "1.2.3" is a mistyped address.
	return !digits
}

// domainRule returns the rule for Xray, or "" when it is not valid.
func domainRule(s string) string {
	kind, value, typed := strings.Cut(s, ":")
	ok := false
	switch {
	case !typed:
		if validName(s, true) {
			return "domain:" + s
		}
		return ""
	case kind == "domain", kind == "full":
		ok = validName(value, false)
	case kind == "keyword":
		ok = keyword.MatchString(value)
	case kind == "geosite":
		ok = siteCode.MatchString(value)
	case kind == "regexp" && value != "" && len(value) <= 500:
		_, err := regexp.Compile(value)
		ok = err == nil
	}
	if !ok {
		return ""
	}
	return s
}

func validIP(s string) bool {
	if code, geo := strings.CutPrefix(s, "geoip:"); geo {
		return ipCode.MatchString(code)
	}
	if addr, err := netip.ParseAddr(s); err == nil {
		return addr.Zone() == ""
	}
	_, err := netip.ParsePrefix(s)
	return err == nil
}

// ruleKind tells the apps where a rule belongs: 1 is a domain, 2 is an address, 0 is not a rule.
func ruleKind(s string) int {
	switch {
	case validIP(s):
		return 2
	case domainRule(s) != "":
		return 1
	}
	return 0
}

// missingRule finds the first rule whose category is not in the geo files, for the log. One such rule is
// enough for Xray to refuse the profile: skipping it would send its traffic another way without a word.
func missingRule(dir string, local []byte) string {
	var p preferences
	if json.Unmarshal(local, &p) != nil {
		return ""
	}
	index, err := geoIndex(dir)
	if err != nil {
		return ""
	}
	index = "\n" + index
	for _, group := range []ruleset{p.Block, p.VPN, p.Direct} {
		for _, rule := range append(group.Domains, group.IPs...) {
			kind, code, ok := strings.Cut(rule, ":")
			kind, geo := strings.CutPrefix(kind, "geo")
			if !ok || !geo {
				continue
			}
			code, _, _ = strings.Cut(strings.TrimPrefix(code, "!"), "@")
			if !strings.Contains(index, "\n"+kind+"\t"+code+"\t") {
				return rule
			}
		}
	}
	return ""
}

// prepare checks the rules and writes the domains the way Xray reads them.
func (s *ruleset) prepare() bool {
	if len(s.Domains)+len(s.IPs) > maxRules {
		return false
	}
	for i, d := range s.Domains {
		if s.Domains[i] = domainRule(d); s.Domains[i] == "" {
			return false
		}
	}
	for _, ip := range s.IPs {
		if !validIP(ip) {
			return false
		}
	}
	return true
}

// geoParts reads which countries cmd/geosplit has cut, and into how many parts. Android has whole ones.
func geoParts() map[string]int {
	data, _ := os.ReadFile(filepath.Join(os.Getenv(platform.AssetLocation), "geoip.parts"))
	parts := map[string]int{}
	for _, line := range strings.Split(string(data), "\n") {
		code, count, _ := strings.Cut(line, " ")
		if n, err := strconv.Atoi(count); err == nil && n > 0 && n < 100 {
			parts[code] = n
		}
	}
	return parts
}

// geoRules takes the countries out of a list of addresses. Each gets a rule of its own, as does each
// part of a cut one: Xray reads the networks of one rule at once, and together they would need too much
// memory. The rules of a list follow each other and lead to the same place, so nothing else changes.
// "Everything but this country" has to stay one rule.
func geoRules(list []string, parts map[string]int) (plain []string, geo [][]string) {
	for _, item := range list {
		code, ok := strings.CutPrefix(item, "geoip:")
		if !ok {
			plain = append(plain, item)
			continue
		}
		name, except := strings.CutPrefix(code, "!")
		n := parts[name]
		if n == 0 {
			geo = append(geo, []string{item})
			continue
		}
		var all []string
		for i := 1; i <= n; i++ {
			all = append(all, item+"~"+strconv.Itoa(i))
		}
		if except {
			geo = append(geo, all)
			continue
		}
		for _, part := range all {
			geo = append(geo, []string{part})
		}
	}
	return
}

// Called only after all subscription rules have been checked against the original tags.
func applyRoutes(safe object, local []byte, ads bool) error {
	var p preferences
	if len(local) > 256*1024 || len(local) > 0 && json.Unmarshal(local, &p) != nil ||
		p.Preset < 0 || p.Preset > 3 || !p.Block.prepare() || !p.VPN.prepare() || !p.Direct.prepare() {
		return invalid
	}
	outs := safe["outbounds"].([]any)
	primary := outs[0].(object)
	proxy, _ := primary["tag"].(string)
	var rules []any
	block, direct := false, false
	add := func(tag, key string, values []string) {
		if len(values) == 0 {
			return
		}
		rules = append(rules, object{"type": "field", "outboundTag": tag, key: values})
		block = block || tag == blockTag
		direct = direct || tag == directTag
	}
	parts, lists := geoParts(), newPacker()
	addIPs := func(tag string, list []string) {
		plain, geo := geoRules(list, parts)
		var single []string
		for _, rule := range geo {
			if len(rule) == 1 {
				single = append(single, rule[0])
			} else {
				add(tag, "ip", rule)
			}
		}
		except, countries := lists.join("ip", single)
		add(tag, "ip", plain)
		for _, rule := range append(except, countries...) {
			add(tag, "ip", []string{rule})
		}
	}
	group := func(tag string, r ruleset) {
		names, categories := lists.join("site", r.Domains)
		add(tag, "domain", append(names, categories...))
		addIPs(tag, r.IPs)
	}
	if p.IPv6 != nil && !*p.IPv6 {
		add(blockTag, "ip", []string{"::/0"})
	}
	if proxy == "" && len(p.VPN.Domains)+len(p.VPN.IPs) > 0 {
		proxy = proxyTag
		primary["tag"] = proxy
	}
	mask := p.Mask
	if mask == 0 {
		mask = 1 << p.Preset
	}
	if mask < 1 || mask > 15 || (mask&1 != 0 && mask != 1) {
		return invalid
	}
	russian := func(tag string) {
		add(tag, "domain", []string{"domain:ru", "domain:xn--p1ai", "domain:su", "geosite:category-ru", "geosite:category-gov-ru"})
		addIPs(tag, []string{"geoip:ru"})
	}
	if mask&4 == 0 && len(local) > 0 {
		russian(blockTag)
	}
	group(blockTag, p.Block)
	if ads {
		add(blockTag, "domain", []string{"geosite:category-ads-all"})
	}
	group(proxy, p.VPN)
	group(directTag, p.Direct)
	if mask&8 != 0 {
		add(blockTag, "ip", []string{"geoip:private"})
	} else if mask&2 != 0 {
		add(directTag, "ip", []string{"geoip:private"})
	}
	if mask&4 != 0 {
		russian(directTag)
	}
	if len(rules) == 0 {
		return nil
	}
	lists.done()
	if block {
		outs = append(outs, object{"protocol": "blackhole", "tag": blockTag})
	}
	if direct {
		outs = append(outs, object{"protocol": "freedom", "tag": directTag, "settings": object{}})
	}
	r, _ := safe["routing"].(object)
	remote, _ := r["rules"].([]any)
	safe["routing"] = object{"domainStrategy": "AsIs", "rules": append(rules, remote...)}
	safe["outbounds"] = outs
	return nil
}
