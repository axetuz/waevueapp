package main

import (
	"context"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"io"
	"net"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"syscall"
	"time"
)

// Measurements on the physical network, outside the tunnel. They never send application data:
// a TCP connect, a TLS handshake that is closed at once, or a single QUIC packet.

type control func(network, address string, c syscall.RawConn) error

// Only public unicast addresses: never the local network or the device itself.
func publicTarget(ip string, port int) (string, bool) {
	addr, err := netip.ParseAddr(ip)
	if err != nil || addr.Zone() != "" || port < 1 || port > 65535 {
		return "", false
	}
	addr = addr.Unmap()
	if !addr.IsGlobalUnicast() || addr.IsPrivate() || netip.MustParsePrefix("100.64.0.0/10").Contains(addr) {
		return "", false
	}
	return net.JoinHostPort(addr.String(), strconv.Itoa(port)), true
}

func elapsed(start time.Time) int {
	ms := int(time.Since(start).Milliseconds())
	if ms < 1 {
		ms = 1
	}
	return ms
}

// TCP connect time to the server itself, in ms, or -1.
func tcpPing(ip string, port int, ctl control, limit time.Duration) int {
	ms, _ := checkTarget(ip, port, false, "", ctl, limit)
	return ms
}

// QUIC servers (Hysteria2) answer a long-header packet with an unknown version by a Version
// Negotiation packet (RFC 9000, 6.1). The round trip of that reply is the UDP ping.
func udpPing(ip string, port int, ctl control, limit time.Duration) int {
	target, ok := publicTarget(ip, port)
	if !ok {
		return -1
	}
	ctx, cancel := context.WithTimeout(context.Background(), limit)
	defer cancel()
	conn, err := (&net.Dialer{Control: ctl}).DialContext(ctx, "udp", target)
	if err != nil {
		return -1
	}
	defer conn.Close()
	packet := make([]byte, 1200)
	rand.Read(packet)
	packet[0] = 0xc0 | packet[0]&0x0f
	copy(packet[1:5], []byte{0x1a, 0x2a, 0x3a, 0x4a}) // a reserved version, never negotiated
	packet[5] = 8                                     // destination connection ID length
	packet[14] = 8                                    // source connection ID length
	deadline, _ := ctx.Deadline()
	conn.SetDeadline(deadline)
	reply := make([]byte, 1500)
	start := time.Now()
	// Datagrams can be lost: send up to three times within the limit.
	for attempt := 0; attempt < 3; attempt++ {
		if _, err := conn.Write(packet); err != nil {
			return -1
		}
		conn.SetReadDeadline(minTime(deadline, time.Now().Add(limit/3)))
		n, err := conn.Read(reply)
		if err == nil && n >= 7 && reply[0]&0x80 != 0 {
			return elapsed(start)
		}
		if err != nil && !errors.Is(err, os.ErrDeadlineExceeded) {
			return -1
		}
		start = time.Now()
	}
	return -1
}

func minTime(a, b time.Time) time.Time {
	if a.Before(b) {
		return a
	}
	return b
}

// One availability check: a TCP connect, and with useTLS a verified TLS handshake.
// The connection is closed right after: no request is sent and nothing is downloaded.
// Returns the time in ms and an error class: "", timeout, refused, reset, unreachable,
// tls, certificate or invalid.
func checkTarget(ip string, port int, useTLS bool, sni string, ctl control, limit time.Duration) (int, string) {
	target, ok := publicTarget(ip, port)
	if !ok {
		return -1, "invalid"
	}
	ctx, cancel := context.WithTimeout(context.Background(), limit)
	defer cancel()
	start := time.Now()
	conn, err := (&net.Dialer{Control: ctl}).DialContext(ctx, "tcp", target)
	if err != nil {
		return -1, classify(err)
	}
	defer conn.Close()
	if !useTLS {
		return elapsed(start), ""
	}
	if sni == "" {
		sni = ip
	}
	client := tls.Client(conn, &tls.Config{ServerName: sni, MinVersion: tls.VersionTLS12,
		NextProtos: []string{"h2", "http/1.1"}})
	if err := client.HandshakeContext(ctx); err != nil {
		return -1, classify(err)
	}
	return elapsed(start), ""
}

func classify(err error) string {
	var certificate *tls.CertificateVerificationError
	var unknown x509.UnknownAuthorityError
	var hostname x509.HostnameError
	var invalid x509.CertificateInvalidError
	var alert tls.AlertError
	switch {
	case errors.As(err, &certificate), errors.As(err, &unknown), errors.As(err, &hostname), errors.As(err, &invalid):
		return "certificate"
	case errors.Is(err, context.DeadlineExceeded), errors.Is(err, os.ErrDeadlineExceeded):
		return "timeout"
	case errors.Is(err, syscall.ECONNREFUSED):
		return "refused"
	case errors.Is(err, syscall.ECONNRESET), errors.Is(err, io.EOF), errors.Is(err, syscall.EPIPE):
		return "reset"
	case errors.Is(err, syscall.ENETUNREACH), errors.Is(err, syscall.EHOSTUNREACH):
		return "unreachable"
	case errors.As(err, &alert):
		return "tls"
	}
	// Windows reports WSA codes that do not match the syscall constants.
	switch text := err.Error(); {
	case strings.Contains(text, "refused"):
		return "refused"
	case strings.Contains(text, "reset"), strings.Contains(text, "forcibly closed"):
		return "reset"
	}
	var timeout interface{ Timeout() bool }
	if errors.As(err, &timeout) && timeout.Timeout() {
		return "timeout"
	}
	return "tls"
}
