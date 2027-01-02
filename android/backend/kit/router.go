package kit

import (
	"encoding/json"
	"errors"
	"net/netip"
	"strings"
)

// Router decides where a connection goes, by the routing document of the apps. The order of the rules is
// the one of applyRoutes in routes.go, which writes the same document down for Xray.
type Router struct{ steps []step }

type step struct {
	route    Route
	domains  Domains
	networks Networks
}

type ruleset struct {
	Domains []string `json:"domains"`
	IPs     []string `json:"ips"`
}

type document struct {
	Mask   int     `json:"mask"`
	Block  ruleset `json:"block"`
	VPN    ruleset `json:"vpn"`
	Direct ruleset `json:"direct"`
	IPv6   *bool   `json:"ipv6"`
}

var russia = ruleset{
	Domains: []string{"domain:ru", "domain:xn--p1ai", "domain:su", "geosite:category-ru", "geosite:category-gov-ru"},
	IPs:     []string{"geoip:ru"},
}

// NewRouter reads the document and the categories it names from the geo files in the folder assets.
func NewRouter(assets string, raw []byte, ads bool) (*Router, error) {
	var d document
	if json.Unmarshal(raw, &d) != nil || d.Mask < 1 || d.Mask > 15 || d.Mask&1 != 0 && d.Mask != 1 {
		return nil, errors.New("неверные правила маршрутов")
	}
	sites, err := openGeo(assets, "geosite.dat")
	if err != nil {
		return nil, err
	}
	countries, err := openGeo(assets, "geoip.dat")
	if err != nil {
		return nil, err
	}
	r := &Router{}
	add := func(route Route, set ruleset) {
		s := step{route: route}
		for _, rule := range set.Domains {
			err = errors.Join(err, s.domain(rule, sites))
		}
		for _, rule := range set.IPs {
			err = errors.Join(err, s.network(rule, countries))
		}
		s.domains.done()
		s.networks.done()
		r.steps = append(r.steps, s)
	}
	local := ruleset{IPs: []string{"geoip:private"}}
	if d.IPv6 != nil && !*d.IPv6 {
		add(Block, ruleset{IPs: []string{"::/0"}})
	}
	if d.Mask&4 == 0 {
		add(Block, russia)
	}
	add(Block, d.Block)
	if ads {
		add(Block, ruleset{Domains: []string{"geosite:category-ads-all"}})
	}
	add(Proxy, d.VPN)
	add(Direct, d.Direct)
	if d.Mask&8 != 0 {
		add(Block, local)
	} else if d.Mask&2 != 0 {
		add(Direct, local)
	}
	if d.Mask&4 != 0 {
		add(Direct, russia)
	}
	if err != nil {
		return nil, err
	}
	return r, nil
}

func missing(rule string) error {
	return errors.New("в геобазах нет категории из правила " + rule)
}

func (s *step) domain(rule string, sites geoFile) error {
	kind, value, typed := strings.Cut(rule, ":")
	switch {
	case !typed:
		s.domains.root(rule)
	case kind == "domain":
		s.domains.root(value)
	case kind == "full":
		s.domains.full(value)
	case kind == "keyword":
		s.domains.keyword(value)
	case kind == "regexp":
		return s.domains.pattern(value)
	case kind == "geosite":
		code, attributes, some := strings.Cut(value, "@")
		entry := sites[code]
		if entry == nil {
			return missing(rule)
		}
		var list []string
		if some {
			list = strings.Split(attributes, "@")
		}
		return s.domains.add(entry, list)
	default:
		return errors.New("неверное правило " + rule)
	}
	return nil
}

func (s *step) network(rule string, countries geoFile) error {
	if code, geo := strings.CutPrefix(rule, "geoip:"); geo {
		code, except := strings.CutPrefix(code, "!")
		entry := countries[code]
		if entry == nil {
			return missing(rule)
		}
		if !except {
			return s.networks.add(entry)
		}
		other := &Networks{}
		err := other.add(entry)
		other.done()
		s.networks.except = append(s.networks.except, other)
		return err
	}
	prefix, err := netip.ParsePrefix(rule)
	if ip, single := netip.ParseAddr(rule); single == nil {
		prefix, err = ip.Prefix(ip.BitLen())
	}
	if err != nil {
		return errors.New("неверное правило " + rule)
	}
	s.networks.prefix(prefix)
	return nil
}

// Route takes the name of the site, "" when it is not known, and the address.
func (r *Router) Route(host string, ip netip.Addr) Route {
	host, ip = strings.ToLower(strings.TrimSuffix(host, ".")), ip.Unmap()
	for i := range r.steps {
		if s := &r.steps[i]; s.domains.has(host) || s.networks.has(ip) {
			return s.route
		}
	}
	return Proxy
}
