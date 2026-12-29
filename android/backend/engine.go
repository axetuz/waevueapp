//go:build android || ios

package main

import "C"

import (
	"context"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"net"
	"net/netip"
	"os"
	"strconv"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
	"unsafe"

	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/stats"
	"github.com/xtls/xray-core/transport/internet"
)

var (
	lock      sync.Mutex
	running   *core.Instance
	permitted atomic.Pointer[endpoints]
	counter   [2]atomic.Pointer[stats.Counter]

	// Probes may run next to the active core. Their endpoints are counted separately.
	probeMu   sync.Mutex
	probeSet  = map[endpoint]int{}
	assetOnce sync.Mutex
)

func allowed(e endpoint) bool {
	if allow := permitted.Load(); allow != nil && (*allow)[e] {
		return true
	}
	probeMu.Lock()
	defer probeMu.Unlock()
	return probeSet[e] > 0
}

func holdProbe(targets endpoints, add int) {
	probeMu.Lock()
	defer probeMu.Unlock()
	for e := range targets {
		probeSet[e] += add
		if probeSet[e] <= 0 {
			delete(probeSet, e)
		}
	}
}

func init() {
	if err := internet.RegisterDialerController(func(network, address string, c syscall.RawConn) error {
		dest, err := netip.ParseAddrPort(address)
		udp := network == "udp" || network == "udp4" || network == "udp6"
		if err != nil || (!udp && network != "tcp4" && network != "tcp6" && network != "tcp") || !allowed(endpoint{dest, udp}) {
			return invalid
		}
		return protectControl(network, address, c)
	}); err != nil {
		panic("dial controller unavailable")
	}
	internet.UseAlternativeSystemDialer(&routeDialer{})
	restoreLog()
}

type routeDialer struct{ internet.DefaultSystemDialer }

func (d *routeDialer) Dial(ctx context.Context, src xnet.Address, dest xnet.Destination, opt *internet.SocketConfig) (xnet.Conn, error) {
	// Only the locally injected freedom handler may open non-proxy sockets.
	obs := session.OutboundsFromContext(ctx)
	if len(obs) > 0 && obs[len(obs)-1].Tag == directTag && obs[len(obs)-1].Name == "freedom" {
		if permitted.Load() == nil || !dest.Address.Family().IsIP() || (dest.Network != xnet.Network_TCP && dest.Network != xnet.Network_UDP) {
			return nil, invalid
		}
		dialer := net.Dialer{Timeout: 12 * time.Second, Control: protectControl}
		return dialer.DialContext(ctx, dest.Network.SystemString(), dest.NetAddr())
	}
	return d.DefaultSystemDialer.Dial(ctx, src, dest, opt)
}

func setAssets(path *C.char) bool {
	assetOnce.Lock()
	defer assetOnce.Unlock()
	return os.Setenv(platform.AssetLocation, C.GoString(path)) == nil
}

// A temporary core without inbounds. Returns the handshake time in ms or -1.
func probe(raw []byte) (ms int) {
	ms = -1
	defer func() {
		if recover() != nil {
			ms = -1
		}
	}()
	cfg, targets, err := compileRouted(raw, 1400, false, nil)
	if err != nil {
		return
	}
	cfg.Inbound = nil
	instance, err := core.New(cfg)
	restoreLog()
	if err != nil {
		return
	}
	holdProbe(targets, 1)
	defer func() {
		holdProbe(targets, -1)
		instance.Close()
		restoreLog()
	}()
	if instance.Start() != nil {
		return
	}
	restoreLog()
	return latency(instance, 3*time.Second)
}

// The Java service retains its own TUN descriptor. Stopping the core keeps the interface,
// so packets have nowhere to go while a new profile starts.
//
//export RunCore
func RunCore(fd C.int, path *C.char, data unsafe.Pointer, length, mtu, ads C.int, routes unsafe.Pointer, routeLen C.int) (result C.int) {
	raw := C.GoBytes(data, length)
	defer clear(raw)
	if !setAssets(path) {
		return 0
	}
	if fd == -2 {
		if routeLen > 0 {
			return 0
		}
		if probe(raw) > 0 {
			return 1
		}
		return 0
	}
	lock.Lock()
	defer lock.Unlock()
	defer func() {
		if recover() != nil {
			result = 0
		}
	}()
	local := C.GoBytes(routes, routeLen)
	defer clear(local)
	defer packs.Store(nil)
	cfg, targets, err := compileRouted(raw, int(mtu), ads != 0, local)
	if err != nil {
		if rule := missingRule(C.GoString(path), local); rule != "" {
			noteLog(1, "в геобазах нет категории из правила "+rule)
		} else {
			noteLog(1, "профиль отклонён проверкой")
		}
		return 0
	}
	if fd < 0 {
		return 1
	}
	if running != nil || os.Setenv(platform.TunFdKey, strconv.Itoa(int(fd))) != nil {
		return 0
	}
	instance, err := core.New(cfg)
	restoreLog()
	if err != nil {
		noteLog(1, "Xray: "+err.Error())
		return 0
	}
	defer func() {
		if result == 0 {
			permitted.Store(nil)
			instance.Close()
			restoreLog()
		}
	}()
	permitted.Store(&targets)
	if err := instance.Start(); err != nil {
		noteLog(1, "Xray: "+err.Error())
		return 0
	}
	restoreLog()
	manager := instance.GetFeature(stats.ManagerType()).(stats.Manager)
	for i, direction := range []string{"downlink", "uplink"} {
		c := manager.GetCounter("inbound>>>vpn>>>traffic>>>" + direction)
		if c != nil {
			counter[i].Store(&c)
		}
	}
	running = instance
	noteLog(2, "ядро Xray запущено")
	return 1
}

//export ProbeCore
func ProbeCore(path *C.char, data unsafe.Pointer, length C.int) C.int {
	raw := C.GoBytes(data, length)
	defer clear(raw)
	if !setAssets(path) {
		return -1
	}
	return C.int(probe(raw))
}

// "ms\nip\nloc" measured through the running core, or nil without a session.
//
//export InfoCore
func InfoCore(full C.int) *C.char {
	lock.Lock()
	instance := running
	lock.Unlock()
	if instance == nil {
		return nil
	}
	var info exitInfo
	if full != 0 {
		info = exitDetails(instance)
	} else {
		info.ms = latency(instance, 5*time.Second)
	}
	return C.CString(strconv.Itoa(info.ms) + "\n" + info.ip + "\n" + info.loc)
}

// 1 when IPv6 works through the running core, 0 when not, -1 without a session.
//
//export Ipv6Core
func Ipv6Core() C.int {
	lock.Lock()
	instance := running
	lock.Unlock()
	if instance == nil {
		return -1
	}
	if ipv6Works(instance) {
		return 1
	}
	return 0
}

// Ping of a server on the physical network: TCP connect, or a QUIC packet with udp set.
//
//export DirectPing
func DirectPing(ip *C.char, port, udp C.int) C.int {
	if udp != 0 {
		return C.int(udpPing(C.GoString(ip), int(port), protectControl, 3*time.Second))
	}
	return C.int(tcpPing(C.GoString(ip), int(port), protectControl, 3*time.Second))
}

// Availability check on the physical network: "ms\nerror", see checkTarget.
//
//export CheckTarget
func CheckTarget(ip *C.char, port, useTLS C.int, sni *C.char) *C.char {
	ms, kind := checkTarget(C.GoString(ip), int(port), useTLS != 0, C.GoString(sni), protectControl, 5*time.Second)
	return C.CString(strconv.Itoa(ms) + "\n" + kind)
}

// The categories of the geo files in a folder, see geoIndex. nil when they cannot be read.
//
//export GeoIndex
func GeoIndex(path *C.char) *C.char {
	text, err := geoIndex(C.GoString(path))
	if err != nil {
		noteLog(1, "геобазы не прочитаны: "+err.Error())
		return nil
	}
	return C.CString(text)
}

//export RuleKind
func RuleKind(rule *C.char) C.int { return C.int(ruleKind(C.GoString(rule))) }

//export Traffic
func Traffic(i C.int) C.longlong {
	if i >= 0 && i < 2 {
		if c := counter[i].Load(); c != nil {
			return C.longlong((*c).Value())
		}
	}
	return 0
}

//export StopCore
func StopCore() {
	lock.Lock()
	defer lock.Unlock()
	permitted.Store(nil)
	for i := range counter {
		counter[i].Store(nil)
	}
	if running != nil {
		running.Close()
		running = nil
		restoreLog()
		noteLog(2, "ядро Xray остановлено")
	}
}

//export SetLogLevel
func SetLogLevel(level, access C.int) { setLogLevel(int(level), access != 0) }

//export ReadLogs
func ReadLogs(after C.longlong) *C.char { return C.CString(logsSince(int64(after))) }

//export ClearLogs
func ClearLogs() { clearLogs() }

//export NoteLog
func NoteLog(severity C.int, line *C.char) { noteLog(int(severity), C.GoString(line)) }

func main() {}
