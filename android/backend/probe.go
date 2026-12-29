package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"io"
	"net/textproto"
	"strings"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/core"
)

const probeTarget = "1.1.1.1"

// A successful TCP connect to the proxy alone says nothing about authentication.
// Verify a TLS handshake through the candidate, without sending HTTP or local rules.
func checkTunnel(instance *core.Instance) bool {
	return latency(instance, 3*time.Second) > 0
}

func handshakeThrough(instance *core.Instance, config *tls.Config) bool {
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	conn, err := dialTLS(ctx, instance, config)
	if err != nil {
		return false
	}
	conn.Close()
	return true
}

func dialTLS(ctx context.Context, instance *core.Instance, config *tls.Config) (*tls.Conn, error) {
	return dialTarget(ctx, instance, probeTarget, config)
}

func dialTarget(ctx context.Context, instance *core.Instance, target string, config *tls.Config) (*tls.Conn, error) {
	conn, err := core.Dial(ctx, instance, xnet.TCPDestination(xnet.ParseAddress(target), 443))
	if err != nil {
		return nil, err
	}
	client := tls.Client(conn, config)
	if err := client.HandshakeContext(ctx); err != nil {
		conn.Close()
		return nil, err
	}
	return client, nil
}

func probeConfig() *tls.Config {
	return &tls.Config{ServerName: probeTarget, MinVersion: tls.VersionTLS12, NextProtos: []string{"http/1.1"}}
}

// Round trip of a new proxied connection with a verified TLS handshake, in milliseconds.
// Returns -1 when the server does not answer in time.
func latency(instance *core.Instance, limit time.Duration) int {
	ctx, cancel := context.WithTimeout(context.Background(), limit)
	defer cancel()
	start := time.Now()
	conn, err := dialTLS(ctx, instance, probeConfig())
	if err != nil {
		if logLevel.Load() >= 2 {
			appendLog("[probe] " + err.Error())
		}
		return -1
	}
	conn.Close()
	ms := int(time.Since(start).Milliseconds())
	if ms < 1 {
		ms = 1
	}
	return ms
}

type exitInfo struct {
	ms      int
	ip, loc string
}

// Ask Cloudflare's trace endpoint through the running core: it reports the exit IP and country.
func exitDetails(instance *core.Instance) (info exitInfo) {
	info.ms = -1
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	defer cancel()
	start := time.Now()
	conn, err := dialTLS(ctx, instance, probeConfig())
	if err != nil {
		return
	}
	defer conn.Close()
	info.ms = int(time.Since(start).Milliseconds())
	deadline, _ := ctx.Deadline()
	conn.SetDeadline(deadline)
	if _, err := io.WriteString(conn, "GET /cdn-cgi/trace HTTP/1.0\r\nHost: "+probeTarget+
		"\r\nUser-Agent: Waevue\r\nAccept: text/plain\r\nConnection: close\r\n\r\n"); err != nil {
		return
	}
	reader := textproto.NewReader(bufio.NewReader(io.LimitReader(conn, 16*1024)))
	status, err := reader.ReadLine()
	if err != nil || !strings.Contains(status, " 200") {
		return
	}
	if _, err := reader.ReadMIMEHeader(); err != nil {
		return
	}
	for {
		line, err := reader.ReadLine()
		if k, v, ok := strings.Cut(line, "="); ok {
			switch k {
			case "ip":
				info.ip = clean(v, 45)
			case "loc":
				info.loc = clean(v, 2)
			}
		}
		if err != nil || (info.ip != "" && info.loc != "") {
			return
		}
	}
}

func clean(v string, limit int) string {
	v = strings.TrimSpace(v)
	if len(v) > limit {
		return ""
	}
	for _, r := range v {
		if !(r == '.' || r == ':' || r >= '0' && r <= '9' || r >= 'a' && r <= 'f' || r >= 'A' && r <= 'Z') {
			return ""
		}
	}
	return v
}

const probeTarget6 = "2606:4700:4700::1111"

// Whether the exit node reaches IPv6 hosts: a verified TLS handshake to Cloudflare over IPv6.
func ipv6Works(instance *core.Instance) bool {
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	conn, err := dialTarget(ctx, instance, probeTarget6, &tls.Config{ServerName: probeTarget6,
		MinVersion: tls.VersionTLS12, NextProtos: []string{"http/1.1"}})
	if err != nil {
		if logLevel.Load() >= 2 {
			appendLog("[probe] IPv6: " + err.Error())
		}
		return false
	}
	conn.Close()
	return true
}
