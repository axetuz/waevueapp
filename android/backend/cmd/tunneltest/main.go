// Command tunneltest runs two VPN servers on this computer for the tunnel test of the Android app.
//
//	go run ./cmd/tunneltest            # prints how to start the test
//
// They listen on 127.0.0.1 unless -listen says otherwise; an emulator reaches them as 10.0.2.2. The
// certificate and the user id are made anew each time. Only the first one has IPv6. desktop/tests/tunnel.sh takes the profiles with -json. See src/androidTest/java/app/waevue/demo/TunnelCheck.java.
package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"flag"
	"fmt"
	"log"
	"maps"
	"math/big"
	"os"
	"os/signal"
	"strings"
	"time"

	_ "github.com/xtls/xray-core/app/dispatcher"
	_ "github.com/xtls/xray-core/app/log"
	_ "github.com/xtls/xray-core/app/proxyman/inbound"
	_ "github.com/xtls/xray-core/app/proxyman/outbound"
	_ "github.com/xtls/xray-core/app/router"
	"github.com/xtls/xray-core/common/uuid"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf"
	_ "github.com/xtls/xray-core/proxy/blackhole"
	_ "github.com/xtls/xray-core/proxy/freedom"
	_ "github.com/xtls/xray-core/proxy/vless/inbound"
	_ "github.com/xtls/xray-core/transport/internet/tcp"
	_ "github.com/xtls/xray-core/transport/internet/tls"
)

type object = map[string]any

const name = "vpn.example.org"

func main() {
	port := flag.Int("port", 18443, "the first of two ports")
	host := flag.String("host", "10.0.2.2", "this computer as the phone sees it")
	listen := flag.String("listen", "127.0.0.1", "address of the servers")
	card := flag.String("interface", "", "network card for what the servers open, when the tunnel is on this computer too")
	plain := flag.Bool("json", false, "print only the profiles, for the test of the desktop core")
	flag.Parse()

	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	check(err)
	der, err := x509.CreateCertificate(rand.Reader, &x509.Certificate{
		SerialNumber: big.NewInt(time.Now().UnixNano()), Subject: pkix.Name{CommonName: name}, DNSNames: []string{name},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(48 * time.Hour),
	}, &x509.Certificate{Subject: pkix.Name{CommonName: name}}, &key.PublicKey, key)
	check(err)
	secret, err := x509.MarshalECPrivateKey(key)
	check(err)
	lines := func(kind string, b []byte) []string {
		return strings.Split(strings.TrimSpace(string(pem.EncodeToMemory(&pem.Block{Type: kind, Bytes: b}))), "\n")
	}
	pin := sha256.Sum256(der)
	id := uuid.New()

	// The first server has to reach the second one, for the test of a chain. Xray keeps the users of a server
	// away from private addresses otherwise.
	out := object{"protocol": "freedom", "settings": object{"finalRules": []any{object{"action": "allow"}}}}
	if *card != "" {
		out["streamSettings"] = object{"sockopt": object{"interface": *card}}
	}
	// The machines for the tests have no IPv6, so the first server only looks as if it had: Cloudflare answers
	// for its addresses at those of IPv4 as well.
	instead := func(tag, target string) object {
		six := maps.Clone(out)
		six["tag"], six["settings"] = tag, object{"redirect": target, "finalRules": []any{object{"action": "allow"}}}
		return six
	}
	to := func(tag, network string) object { return object{"type": "field", "ip": []string{network}, "outboundTag": tag} }
	outs := [][]any{{out, instead("dns6", "1.1.1.1:443"), instead("web6", "104.16.132.229:443"), object{"protocol": "blackhole", "tag": "no6"}}, {out, object{"protocol": "blackhole", "tag": "no6"}}}
	rules := [][]any{{to("dns6", "2606:4700:4700::/48"), to("web6", "2606:4700::/32"), to("no6", "::/0")}, {to("no6", "::/0")}}
	var profiles []object
	for i := range 2 {
		server := object{
			"log": object{"loglevel": "warning", "access": ""},
			"inbounds": []any{object{
				"listen": *listen, "port": *port + i, "protocol": "vless",
				"settings": object{"decryption": "none", "clients": []any{object{"id": id.String()}}},
				"streamSettings": object{"network": "tcp", "security": "tls", "tlsSettings": object{"certificates": []any{object{
					"certificate": lines("CERTIFICATE", der), "key": lines("EC PRIVATE KEY", secret),
				}}}},
			}},
			"outbounds": outs[i], "routing": object{"rules": rules[i]},
		}
		raw, _ := json.Marshal(server)
		var c conf.Config
		check(json.Unmarshal(raw, &c))
		built, err := c.Build()
		check(err)
		instance, err := core.New(built)
		check(err)
		check(instance.Start())
		defer instance.Close()
		profiles = append(profiles, object{"outbounds": []any{object{
			"tag": "proxy", "protocol": "vless",
			"settings": object{"vnext": []any{object{"address": *host, "port": *port + i,
				"users": []any{object{"id": id.String(), "encryption": "none"}}}}},
			"streamSettings": object{"network": "tcp", "security": "tls",
				"tlsSettings": object{"serverName": name, "pinnedPeerCertSha256": hex.EncodeToString(pin[:])}},
		}}})
	}
	raw, _ := json.Marshal(profiles)
	if *plain {
		fmt.Println(string(raw))
	} else {
		fmt.Println("adb shell am instrument -w -e tunnel " + base64.RawURLEncoding.EncodeToString(raw) +
			" app.waevue.demo.test/app.waevue.demo.EngineTest")
	}
	stop := make(chan os.Signal, 1)
	signal.Notify(stop, os.Interrupt)
	<-stop
}

func check(err error) {
	if err != nil {
		log.Fatal(err)
	}
}
