package kit

import (
	"bufio"
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/netip"
	"net/textproto"
	"strings"
	"time"
)

// Dial opens a TCP connection through the proxy.
type Dial func(ctx context.Context, target netip.AddrPort) (net.Conn, error)

// A connection to the proxy alone says nothing about its keys, so a verified TLS handshake with a known
// host goes through it, as in probe.go for Xray.
var (
	probeTarget  = netip.MustParseAddrPort("1.1.1.1:443")
	probeTarget6 = netip.MustParseAddrPort("[2606:4700:4700::1111]:443")
)

func handshake(ctx context.Context, dial Dial, target netip.AddrPort) (*tls.Conn, error) {
	conn, err := dial(ctx, target)
	if err != nil {
		return nil, err
	}
	client := tls.Client(conn, &tls.Config{ServerName: target.Addr().String(), MinVersion: tls.VersionTLS12, NextProtos: []string{"http/1.1"}})
	if err := client.HandshakeContext(ctx); err != nil {
		conn.Close()
		return nil, err
	}
	return client, nil
}

// Latency is the time of a handshake through the proxy in milliseconds, -1 when there is no answer.
func Latency(dial Dial, limit time.Duration) (int, error) {
	ctx, cancel := context.WithTimeout(context.Background(), limit)
	defer cancel()
	start := time.Now()
	conn, err := handshake(ctx, dial, probeTarget)
	if err != nil {
		return -1, err
	}
	conn.Close()
	return max(int(time.Since(start).Milliseconds()), 1), nil
}

// Inspection is what a server is good for.
type Inspection struct {
	Exit
	// Whether addresses of IPv6 can be reached through it.
	IPv6 bool `json:"ipv6"`
}

// Inspect finds out what there is to know about a server. One that does not answer has Ms -1.
func Inspect(dial Dial) Inspection {
	found := Inspection{Exit: FindExit(dial)}
	if found.Ms < 0 {
		return found
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if conn, err := handshake(ctx, dial, probeTarget6); err == nil {
		conn.Close()
		found.IPv6 = true
	}
	return found
}

type Exit struct {
	Ms      int    `json:"ms"`
	IP      string `json:"ip"`
	Country string `json:"country"`
	// The tunnel of another VPN that this one was started on top of, or "".
	Other string `json:"other"`
}

// FindExit asks Cloudflare which address and country the traffic comes out from.
func FindExit(dial Dial) Exit {
	exit := Exit{Ms: -1}
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	defer cancel()
	start := time.Now()
	conn, err := handshake(ctx, dial, probeTarget)
	if err != nil {
		return exit
	}
	defer conn.Close()
	exit.Ms = max(int(time.Since(start).Milliseconds()), 1)
	deadline, _ := ctx.Deadline()
	conn.SetDeadline(deadline)
	if _, err := io.WriteString(conn, "GET /cdn-cgi/trace HTTP/1.0\r\nHost: "+probeTarget.Addr().String()+
		"\r\nUser-Agent: Waevue\r\nAccept: text/plain\r\nConnection: close\r\n\r\n"); err != nil {
		return exit
	}
	reader := textproto.NewReader(bufio.NewReader(io.LimitReader(conn, 16*1024)))
	if status, err := reader.ReadLine(); err != nil || !strings.Contains(status, " 200") {
		return exit
	}
	if _, err := reader.ReadMIMEHeader(); err != nil {
		return exit
	}
	for {
		line, err := reader.ReadLine()
		if key, value, ok := strings.Cut(line, "="); ok {
			switch key {
			case "ip":
				if ip, err := netip.ParseAddr(value); err == nil {
					exit.IP = ip.String()
				}
			case "loc":
				if len(value) == 2 && strings.Trim(value, "ABCDEFGHIJKLMNOPQRSTUVWXYZ") == "" {
					exit.Country = value
				}
			}
		}
		if err != nil {
			return exit
		}
	}
}
