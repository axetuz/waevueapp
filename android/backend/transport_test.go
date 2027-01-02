package main

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"fmt"
	"io"
	"net"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/common/serial"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/proxy/vless/outbound"
)

// permit lets the core reach an address, in builds that refuse all but the chosen server.
var permit = func(address net.Addr) (revoke func()) { return func() {} }

// Terminate a single VLESS request locally; never forward it to a public network.
func TestTLSRoundTrip(t *testing.T)    { localVLESS(t, false) }
func TestProbeThroughTLS(t *testing.T) { localVLESS(t, true) }
func localVLESS(t *testing.T, probe bool) {
	dir, _ := filepath.Abs("../src/main/assets")
	t.Setenv(platform.AssetLocation, dir)
	fixture := httptest.NewTLSServer(nil)
	fixture.Close()
	pin := sha256.Sum256(fixture.Certificate().Raw)
	listener, e := tls.Listen("tcp4", "127.0.0.1:0", fixture.TLS)
	if e != nil {
		t.Fatal(e)
	}
	defer listener.Close()
	defer permit(listener.Addr())()
	result := make(chan error, 1)
	go func() {
		conn, err := listener.Accept()
		if err != nil {
			result <- err
			return
		}
		defer conn.Close()
		conn.SetDeadline(time.Now().Add(5 * time.Second))
		// VLESS version, UUID, empty addons, TCP, port, IPv4, payload.
		if probe {
			header := make([]byte, 26)
			if _, err = io.ReadFull(conn, header); err == nil {
				if string(header[22:]) != "\x01\x01\x01\x01" {
					result <- fmt.Errorf("unexpected probe endpoint")
					return
				}
				if _, err = conn.Write([]byte{0, 0}); err == nil {
					// TLS 1.2 waits for the server Finished message before the probe closes.
					inner := fixture.TLS.Clone()
					inner.MaxVersion = tls.VersionTLS12
					err = tls.Server(conn, inner).Handshake()
				}
			}
			result <- err
			return
		}
		buf := make([]byte, 26+4)
		if _, err = io.ReadFull(conn, buf); err == nil {
			if buf[0] != 0 || buf[17] != 0 || buf[18] != 1 || buf[21] != 1 || string(buf[26:]) != "ping" {
				err = fmt.Errorf("unexpected VLESS frame")
			} else {
				_, err = conn.Write([]byte{0, 0, 'p', 'o', 'n', 'g'})
			}
		}
		result <- err
	}()
	raw, e := os.ReadFile("fixtures/example.json")
	if e != nil {
		t.Fatal(e)
	}
	profile := strings.Replace(string(raw), "\"serverName\"", fmt.Sprintf("\"pinnedPeerCertSha256\":\"%x\",\"serverName\"", pin), 1)
	cfg, _, e := compile([]byte(profile))
	if e != nil {
		t.Fatal(e)
	}
	// Only the test can substitute loopback and omit Android's TUN.
	cfg.Inbound = nil
	msg, e := cfg.Outbound[0].ProxySettings.GetInstance()
	if e != nil {
		t.Fatal(e)
	}
	server := msg.(*outbound.Config).Vnext
	server.Address = xnet.NewIPOrDomain(xnet.LocalHostIP)
	server.Port = uint32(listener.Addr().(*net.TCPAddr).Port)
	cfg.Outbound[0].ProxySettings = serial.ToTypedMessage(msg)
	x, e := core.New(cfg)
	if e != nil {
		t.Fatal(e)
	}
	defer x.Close()
	if e = x.Start(); e != nil {
		t.Fatal(e)
	}
	if probe {
		pool := x509.NewCertPool()
		pool.AddCert(fixture.Certificate())
		if !handshakeThrough(x, &tls.Config{RootCAs: pool, ServerName: "example.com", MinVersion: tls.VersionTLS12}) {
			t.Fatal("probe through VLESS failed")
		}
		if err := <-result; err != nil {
			t.Fatal(err)
		}
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	defer cancel()
	client, e := core.Dial(ctx, x, xnet.TCPDestination(xnet.ParseAddress("93.184.216.34"), 443))
	if e != nil {
		t.Fatal(e)
	}
	defer client.Close()
	if _, e = client.Write([]byte("ping")); e != nil {
		t.Fatal(e)
	}
	select {
	case err := <-result:
		if err != nil {
			t.Fatal(err)
		}
	case <-ctx.Done():
		t.Fatal("no TLS request")
	}
	reply := make([]byte, 4)
	if _, e = io.ReadFull(client, reply); e != nil || string(reply) != "pong" {
		t.Fatal("no VLESS response", e)
	}
}
