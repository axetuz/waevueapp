//go:build waevue_desktop

// With the tag waevue_desktop this module is a program: the Xray core of the apps for Windows, macOS and
// Linux.
//
//	go build -tags waevue_desktop -o waevue-engine .
//
// The Waevue service starts it, writes one JSON request a line to its input and reads one JSON answer a
// line from its output. Nothing else can reach it: it opens no port, reads no configuration file and takes
// no secrets from the command line. When its input ends, it removes the tunnel and exits, so it never
// outlives the service. One process holds one tunnel; a new tunnel needs a new process.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"net"
	"net/netip"
	"os"
	"runtime"
	"runtime/debug"
	"slices"
	"strings"
	"syscall"
	"time"

	"github.com/xtls/xray-core/common"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf"
	"github.com/xtls/xray-core/transport/internet"

	"waevue.cfd/kit"
)

// The exit of the profile always has this tag, so that another server can take its place.
const exitTag = "exit"

var (
	// The tunnel of another VPN that this one was started on top of, or "".
	carrier string
	// The profile of the exit in use, under the lock.
	profileInUse []byte
	ipv6         = kit.IPv6{Tracker: tracker, Log: func(text string) { noteLog(2, text) }, Announce: kit.AnnounceIPv6}
)

func main() {
	assets := flag.String("assets", "", "folder with geoip.dat and geosite.dat")
	flag.Parse()
	if os.Setenv(platform.AssetLocation, *assets) != nil {
		os.Exit(2)
	}
	setLogLevel(2, false)
	onDial = track
	kit.Serve(os.Stdin, os.Stdout, handle)
	stopTunnel()
}

func handle(r *kit.Request) (any, error) {
	switch r.Cmd {
	case "start":
		defer debug.FreeOSMemory()
		return nil, startTunnel(r)
	case "switch":
		return nil, switchServer(r.Profile)
	case "stop":
		stopTunnel()
		return nil, nil
	case "check":
		_, _, err := compileExit(r.Profile)
		return err == nil, nil
	case "probe":
		return probeConfigured(compileExit(r.Profile)), nil
	case "ping":
		return ping(r.Profile), nil
	case "inspect":
		return inspect(r.Profile), nil
	case "info":
		instance := current()
		if instance == nil {
			return nil, errors.New("туннель не запущен")
		}
		info := exitDetails(instance)
		return kit.Inspection{Exit: kit.Exit{Ms: info.ms, IP: info.ip, Country: info.loc, Other: carrier}, IPv6: ipv6.Works()}, nil
	case "ipv6":
		instance := current()
		return instance != nil && ipv6Works(instance), nil
	case "totals":
		return tracker.Totals(), nil
	case "traffic":
		return tracker.Traffic(r.After), nil
	case "apps":
		return tracker.Apps(), nil
	case "connections":
		return tracker.Connections(r.App), nil
	case "app_rules":
		tracker.SetRules(r.Apps)
		return nil, nil
	case "close":
		tracker.Close(r.App, r.Conn, false)
		return nil, nil
	case "rules":
		return checkRules(r.Rules), nil
	case "geo":
		defer debug.FreeOSMemory()
		return geoIndex(os.Getenv(platform.AssetLocation))
	case "trim":
		debug.FreeOSMemory()
		return nil, nil
	case "level":
		setLogLevel(r.Level, r.Access)
		return nil, nil
	case "logs":
		return logsSince(r.After), nil
	case "clear":
		clearLogs()
		return nil, nil
	}
	return nil, errors.New("неизвестная команда")
}

// inspect finds out what a server is good for, without a tunnel or past it.
func inspect(profile []byte) kit.Inspection {
	found := kit.Inspection{Exit: kit.Exit{Ms: -1}}
	cfg, targets, err := compileExit(profile)
	withTemporary(cfg, targets, err, func(instance *core.Instance) { found = kit.Inspect(through(instance)) })
	return found
}

func through(instance *core.Instance) kit.Dial {
	return func(ctx context.Context, target netip.AddrPort) (net.Conn, error) {
		return core.Dial(ctx, instance, xnet.TCPDestination(xnet.IPAddress(target.Addr().AsSlice()), xnet.Port(target.Port())))
	}
}

// ping measures the way to the server itself, of a chain to its entry, past the tunnel.
func ping(profile []byte) int {
	hops, err := kit.Hops(profile)
	if err != nil {
		return -1
	}
	address, port := hops[0].Address.Addr().String(), int(hops[0].Address.Port())
	if hops[0].Protocol == "hysteria" {
		return udpPing(address, port, protectControl, 3*time.Second)
	}
	return tcpPing(address, port, protectControl, 3*time.Second)
}

func current() *core.Instance {
	lock.Lock()
	defer lock.Unlock()
	return running
}

// checkRules returns for each rule 1 (a domain), 2 (an address), 0 (not a rule) or -1 (a list that is not
// in the geo files).
func checkRules(rules []string) []int {
	kinds := make([]int, len(rules))
	for i, rule := range rules {
		kinds[i] = ruleKind(rule)
		if kinds[i] == 0 || !strings.HasPrefix(rule, "geo") {
			continue
		}
		one, _ := json.Marshal(preferences{Direct: ruleset{Domains: []string{rule}}})
		if missingRule(os.Getenv(platform.AssetLocation), one) != "" {
			kinds[i] = -1
		}
	}
	return kinds
}

// exitOnly leaves the first outbound of a profile, or all hops of a chain. Routing belongs to the app.
func exitOnly(raw []byte) (profile []byte, hops int, err error) {
	var p object
	if len(raw) > 1<<20 || json.Unmarshal(raw, &p) != nil {
		return nil, 0, invalid
	}
	outs, _ := p["outbounds"].([]any)
	if len(outs) == 0 {
		return nil, 0, invalid
	}
	if p["chain"] == true {
		profile, err = json.Marshal(object{"chain": true, "outbounds": outs})
		return profile, len(outs), err
	}
	exit, _ := outs[0].(object)
	if exit == nil {
		return nil, 0, invalid
	}
	exit["tag"] = exitTag
	profile, err = json.Marshal(object{"outbounds": []any{exit}})
	return profile, 1, err
}

// compileExit makes the exit alone, the last server of a chain first. It has no routing.
func compileExit(raw []byte) (*core.Config, endpoints, error) {
	profile, hops, err := exitOnly(raw)
	if err != nil {
		return nil, nil, err
	}
	var routes []byte
	if hops > 1 {
		// A chain is only taken together with routes.
		routes = []byte(`{"mask":1}`)
	}
	return compileAdjusted(profile, 1400, false, routes, func(safe object) {
		renameExit(safe)
		safe["outbounds"] = safe["outbounds"].([]any)[:hops]
		delete(safe, "routing")
	})
}

// renameExit gives the exit of a chain the known tag. Nothing dials through the exit but the rules.
func renameExit(safe object) {
	exit := safe["outbounds"].([]any)[0].(object)
	old := exit["tag"]
	exit["tag"] = exitTag
	routing, _ := safe["routing"].(object)
	rules, _ := routing["rules"].([]any)
	for _, rule := range rules {
		if rule := rule.(object); rule["outboundTag"] == old {
			rule["outboundTag"] = exitTag
		}
	}
}

// tunnelSettings asks Xray for the interface, its addresses, the routes and the leak protection. Xray keeps
// its own sockets on the physical interface (autoOutboundsInterface is "auto" when there are routes).
func tunnelSettings(o kit.Tunnel) (object, error) {
	if len(o.DNS) == 0 || len(o.DNS) > 4 {
		return nil, errors.New("не задан DNS")
	}
	for _, server := range o.DNS {
		if addr, err := netip.ParseAddr(server); err != nil || addr.Zone() != "" {
			return nil, errors.New("неверный адрес DNS")
		}
	}
	settings := object{"mtu": o.MTU, "desc": "Waevue", "gateway": []string{"10.177.77.1/30"}}
	// More specific than any default route, whatever its metric.
	routes := []string{"0.0.0.0/1", "128.0.0.0/1"}
	six := []string{"::/1", "8000::/1"}
	switch runtime.GOOS {
	case "windows":
		settings["name"] = "Waevue"
		settings["dns"] = o.DNS
		routes, six = []string{"0.0.0.0/0"}, []string{"::/0"}
		leaks := []string{"dns", "misconfigtun"}
		if o.Strict {
			leaks[0] = "allexceptlan"
		}
		settings["autoSystemWfpBlockLeak"] = leaks
	case "darwin":
		name, err := conf.GetAvailableTunName()
		if err != nil {
			return nil, err
		}
		settings["name"] = name
		// Xray makes routes of it that leave 0.0.0.0/8 out. With 0.0.0.0/1 macOS finds no way out for the sockets
		// on the physical interface: that route takes the place of the default one, and nothing reaches the server.
		routes, six = []string{"0.0.0.0/0"}, []string{"::/0"}
	default:
		settings["name"] = "waevue0"
	}
	// The tunnel always takes IPv6, or it would go around. When IPv6 is off, the core closes it at once.
	if o.IPv6 {
		settings["gateway"] = []string{"10.177.77.1/30", "fd77:77::1/126"}
		routes = append(routes, six...)
	}
	settings["autoSystemRoutingTable"] = routes
	return settings, nil
}

func startTunnel(r *kit.Request) error {
	lock.Lock()
	defer lock.Unlock()
	if permitted.Load() != nil {
		return errors.New("туннель уже запущен")
	}
	settings, err := tunnelSettings(r.Tunnel)
	if err != nil {
		return err
	}
	profile, _, err := exitOnly(r.Profile)
	if err != nil {
		return errors.New("профиль сервера повреждён")
	}
	defer packs.Store(nil)
	cfg, targets, err := compileAdjusted(profile, r.Tunnel.MTU, r.Tunnel.Ads, r.Routes, func(safe object) {
		safe["inbounds"].([]any)[0].(object)["settings"] = settings
		renameExit(safe)
		addExits(safe)
	})
	if err != nil {
		if rule := missingRule(os.Getenv(platform.AssetLocation), r.Routes); rule != "" {
			return errors.New("в геобазах нет категории из правила " + rule)
		}
		return errors.New("профиль отклонён проверкой")
	}
	instance, err := newCore(cfg)
	if err != nil {
		return err
	}
	tracker.SetRules(r.Apps)
	if err := watchExits(instance); err != nil {
		closeCore(instance)
		return err
	}
	permitted.Store(&targets)
	carrier = kit.Carrier()
	err = instance.Start()
	restoreLog()
	if err != nil {
		// permitted stays: this process has used up its only start.
		closeCore(instance)
		permitted.Store(&endpoints{})
		return err
	}
	running = instance
	profileInUse = r.Profile
	ipv6.Start(r.Tunnel, r.Routes, through(instance))
	revival := kit.Revival{
		Alive:  func() bool { return latency(instance, 4*time.Second) > 0 },
		Renew:  renewExit,
		GiveUp: func() { stopTunnel(); os.Exit(0) },
		Log:    ipv6.Log,
	}
	go revival.Watch(ended)
	go tracker.Sampling(ended)
	noteLog(2, "туннель запущен")
	return nil
}

// renewExit drops the connections to the server and whatever the exit remembers about it.
func renewExit() {
	lock.Lock()
	defer lock.Unlock()
	if running == nil {
		return
	}
	if err := replaceExit(profileInUse); err != nil {
		noteLog(1, "соединение с сервером не обновлено: "+err.Error())
	}
}

// switchServer puts another exit in place of the present one. The interface, its routes and the filters
// stay, so nothing leaves outside the tunnel meanwhile: without an exit Xray closes every connection.
func switchServer(raw []byte) error {
	lock.Lock()
	defer lock.Unlock()
	if running == nil {
		return errors.New("туннель не запущен")
	}
	if err := replaceExit(raw); err != nil {
		return err
	}
	profileInUse = raw
	ipv6.Look(through(running))
	noteLog(2, "сервер изменён")
	return nil
}

func replaceExit(raw []byte) error {
	cfg, targets, err := compileExit(raw)
	if err != nil {
		return errors.New("профиль отклонён проверкой")
	}
	manager := exits(running)
	permitted.Store(&targets)
	for _, old := range manager.ListHandlers(background) {
		if tag := old.Tag(); tag == exitTag || strings.HasPrefix(tag, hopTag) {
			if err := manager.RemoveHandler(background, tag); err != nil {
				return err
			}
			sharedHops.RemoveHandler(background, tag)
			common.Close(old)
		}
	}
	sockets.Close()
	// The exit comes first: the manager takes the first one it gets for its default.
	for _, config := range cfg.Outbound {
		if err := addExit(running, config); err != nil {
			return err
		}
	}
	return nil
}

func stopTunnel() {
	lock.Lock()
	defer lock.Unlock()
	if running == nil {
		return
	}
	permitted.Store(&endpoints{})
	close(ended)
	ipv6.Stop()
	closeCore(running)
	running = nil
	noteLog(2, "туннель остановлен")
}

// The controller of session.go comes first and only checks the address. The one Xray adds with the tunnel
// binds the socket to the physical interface.
func coreControl(_, _ string, _ syscall.RawConn) error { return nil }

// protectControl binds the sockets that are opened past Xray: direct connections and pings.
func protectControl(network, address string, c syscall.RawConn) error {
	internet.ControllersLock.Lock()
	controllers := slices.Clone(internet.Controllers[1:])
	internet.ControllersLock.Unlock()
	for _, control := range controllers {
		if err := control(network, address, c); err != nil {
			return err
		}
	}
	return nil
}
