package main

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"strconv"
	"strings"
	"time"

	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/proxydialer"
	C "github.com/metacubex/mihomo/constant"

	"waevue.cfd/kit"
)

// server is the way out through one server or a chain of them.
type server struct {
	hops    []C.ProxyAdapter // the entry first
	sockets kit.Sockets
}

func (s *server) exit() C.ProxyAdapter { return s.hops[len(s.hops)-1] }

func (s *server) close() {
	for _, hop := range s.hops {
		hop.Close()
	}
	s.sockets.Close()
}

func (s *server) dial(ctx context.Context, target netip.AddrPort) (net.Conn, error) {
	return s.exit().DialContext(ctx, &C.Metadata{NetWork: C.TCP, Type: C.INNER, DstIP: target.Addr(), DstPort: target.Port()})
}

// guard is what the entry gets for the network: sockets to its address and to nothing else.
type guard struct {
	server *server
	target netip.AddrPort
}

var errForbidden = errors.New("соединение с посторонним адресом запрещено")

func (g *guard) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	if target, err := netip.ParseAddrPort(address); err != nil || target != g.target || !strings.HasPrefix(network, "tcp") {
		return nil, errForbidden
	}
	conn, err := dialer.NewDialer().DialContext(ctx, network, address)
	if c, ok := conn.(*net.TCPConn); ok {
		kit.Keep(&g.server.sockets, c, func(c *net.TCPConn) { c.Close() })
	}
	return conn, err
}

func (g *guard) ListenPacket(ctx context.Context, network, address string, target netip.AddrPort) (net.PacketConn, error) {
	if target != g.target {
		return nil, errForbidden
	}
	conn, err := dialer.NewDialer().ListenPacket(ctx, network, address, target)
	if err != nil {
		return nil, err
	}
	if c, ok := conn.(*net.UDPConn); ok {
		kit.Keep(&g.server.sockets, c, func(c *net.UDPConn) { c.Close() })
	}
	return conn, nil
}

func newExit(profile []byte) (*server, error) {
	hops, err := kit.Hops(profile)
	if err != nil {
		return nil, err
	}
	s := &server{}
	for i, hop := range hops {
		var through C.Dialer = &guard{s, hop.Address}
		if i > 0 {
			through = proxydialer.New(s.hops[i-1], false)
		}
		adapter, err := newHop(hop, "hop-"+strconv.Itoa(i), through)
		if err != nil {
			s.close()
			return nil, err
		}
		s.hops = append(s.hops, adapter)
	}
	return s, nil
}

// newHop says in the words of mihomo what the profile says in those of Xray. What mihomo cannot do is an
// error: leaving a check out would be worse than another server.
func newHop(h kit.Hop, name string, through C.Dialer) (C.ProxyAdapter, error) {
	refuse := func(what string) (C.ProxyAdapter, error) {
		return nil, errors.New("mihomo не поддерживает " + what)
	}
	basic := outbound.BasicOption{DialerForAPI: through}
	address, port := h.Address.Addr().String(), int(h.Address.Port())
	var serverName, fingerprint, pin string
	var alpn []string
	var reality outbound.RealityOptions
	if t := h.TLS; t != nil {
		serverName, fingerprint, alpn = t.ServerName, t.Fingerprint, t.ALPN
		if t.MinVersion != "" && t.MinVersion != "1.2" {
			return refuse("нижнюю версию TLS " + t.MinVersion)
		}
		if pin = t.Pins; strings.ContainsAny(pin, ",~") {
			return refuse("несколько отпечатков сертификата")
		}
	}
	if r := h.Reality; r != nil {
		serverName, fingerprint = r.ServerName, r.Fingerprint
		reality = outbound.RealityOptions{PublicKey: r.PublicKey, ShortID: r.ShortID}
		if r.MLDSA65 != "" {
			return refuse("проверку ML-DSA-65")
		}
		if reality.PublicKey == "" {
			return nil, errors.New("нет ключа REALITY")
		}
	}
	if serverName == "" {
		serverName = address
	}
	if fingerprint == "" {
		// As Xray does without a word about it.
		fingerprint = "chrome"
	}
	if h.GRPC.MultiMode {
		return refuse("режим multi для gRPC")
	}
	if h.Network == "grpc" && h.GRPC.Authority != "" && h.GRPC.Authority != serverName {
		return refuse("отдельный authority для gRPC")
	}
	grpc := outbound.GrpcOptions{GrpcServiceName: h.GRPC.ServiceName}
	ws := outbound.WSOptions{Path: h.WS.Path, Headers: map[string]string{}}
	for key, value := range h.WS.Headers {
		ws.Headers[key] = value
	}
	if h.WS.Host != "" {
		ws.Headers["Host"] = h.WS.Host
	}
	switch h.Protocol {
	case "vless":
		return outbound.NewVless(outbound.VlessOption{
			BasicOption: basic, Name: name, Server: address, Port: port, UUID: h.ID, Flow: h.Flow, Encryption: h.Encryption,
			TLS: true, UDP: true, ServerName: serverName, ALPN: alpn, ClientFingerprint: fingerprint, Fingerprint: pin,
			RealityOpts: reality, Network: h.Network, GrpcOpts: grpc, WSOpts: ws,
			XHTTPOpts: outbound.XHTTPOptions{Host: h.XHTTP.Host, Path: h.XHTTP.Path, Mode: h.XHTTP.Mode},
		})
	case "vmess":
		if h.Network == "xhttp" {
			return refuse("VMess через XHTTP")
		}
		cipher := h.Encryption
		if cipher == "" {
			cipher = "auto"
		}
		return outbound.NewVmess(outbound.VmessOption{
			BasicOption: basic, Name: name, Server: address, Port: port, UUID: h.ID, Cipher: cipher,
			TLS: true, UDP: true, XUDP: true, ServerName: serverName, ALPN: alpn, ClientFingerprint: fingerprint, Fingerprint: pin,
			RealityOpts: reality, Network: h.Network, GrpcOpts: grpc, WSOpts: ws,
		})
	case "trojan":
		if h.Network == "xhttp" {
			return refuse("Trojan через XHTTP")
		}
		return outbound.NewTrojan(outbound.TrojanOption{
			BasicOption: basic, Name: name, Server: address, Port: port, Password: h.Password,
			UDP: true, SNI: serverName, ALPN: alpn, ClientFingerprint: fingerprint, Fingerprint: pin,
			RealityOpts: reality, Network: h.Network, GrpcOpts: grpc, WSOpts: ws,
		})
	case "hysteria":
		return outbound.NewHysteria2(outbound.Hysteria2Option{
			BasicOption: basic, Name: name, Server: address, Port: port, Password: h.Password, SNI: serverName, ALPN: alpn, Fingerprint: pin,
		})
	}
	return refuse("протокол " + h.Protocol)
}

// probe measures a server without a tunnel, or past it.
func probe(profile []byte) int {
	exit, err := newExit(profile)
	if err != nil {
		return -1
	}
	defer exit.close()
	ms, err := kit.Latency(exit.dial, 3*time.Second)
	if err != nil {
		journal.Add(2, "[probe] "+err.Error())
	}
	return ms
}

// inspect finds out what a server is good for, without a tunnel or past it.
func inspect(profile []byte) kit.Inspection {
	exit, err := newExit(profile)
	if err != nil {
		return kit.Inspection{Exit: kit.Exit{Ms: -1}}
	}
	defer exit.close()
	return kit.Inspect(exit.dial)
}

// ping measures the way to the server itself, of a chain to its entry, past the tunnel. A server that only
// speaks UDP is measured through the proxy.
func ping(profile []byte) int {
	hops, err := kit.Hops(profile)
	if err != nil {
		return -1
	}
	if hops[0].Protocol == "hysteria" {
		return probe(profile)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	start := time.Now()
	conn, err := dialer.NewDialer().DialContext(ctx, "tcp", hops[0].Address.String())
	if err != nil {
		return -1
	}
	conn.Close()
	return max(int(time.Since(start).Milliseconds()), 1)
}
