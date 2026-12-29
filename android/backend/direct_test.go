package main

import (
	"crypto/tls"
	"net"
	"net/http/httptest"
	"strconv"
	"testing"
	"time"
)

func TestPublicTarget(t *testing.T) {
	for _, ip := range []string{"127.0.0.1", "10.0.0.1", "192.168.1.1", "100.64.0.1", "169.254.1.1", "::1", "fe80::1", "fd00::1", "0.0.0.0", "224.0.0.1", "example.com"} {
		if _, ok := publicTarget(ip, 443); ok {
			t.Fatalf("%s accepted", ip)
		}
	}
	if _, ok := publicTarget("1.1.1.1", 0); ok {
		t.Fatal("port 0 accepted")
	}
	if target, ok := publicTarget("2606:4700:4700::1111", 443); !ok || target != "[2606:4700:4700::1111]:443" {
		t.Fatal(target)
	}
}

func TestCheckRejectsLocal(t *testing.T) {
	if ms, kind := checkTarget("127.0.0.1", 80, true, "", nil, time.Second); ms != -1 || kind != "invalid" {
		t.Fatal(ms, kind)
	}
	if tcpPing("192.168.0.1", 443, nil, time.Second) != -1 || udpPing("10.0.0.1", 443, nil, time.Second) != -1 {
		t.Fatal("local target measured")
	}
}

func TestClassify(t *testing.T) {
	// A local TLS server with a self-signed certificate: dial it directly, bypassing publicTarget.
	server := httptest.NewTLSServer(nil)
	defer server.Close()
	conn, err := net.Dial("tcp", server.Listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	err = tls.Client(conn, &tls.Config{ServerName: "example.com"}).Handshake()
	if classify(err) != "certificate" {
		t.Fatal(classify(err), err)
	}
	listener, _ := net.Listen("tcp", "127.0.0.1:0")
	port := listener.Addr().(*net.TCPAddr).Port
	listener.Close()
	_, err = net.Dial("tcp", "127.0.0.1:"+strconv.Itoa(port))
	if classify(err) != "refused" {
		t.Fatal(classify(err), err)
	}
}
