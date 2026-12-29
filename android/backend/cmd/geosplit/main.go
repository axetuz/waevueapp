// Command geosplit prepares the geo files for iOS, where a VPN extension gets about 50 MB.
//
// Xray reads only the categories in use, but it decodes a whole one at once: the 270 thousand networks
// of the United States take 40 MB for a moment, and iOS stops the extension. So the largest countries
// are cut into parts ("US~1", "US~2"…), and geoip.parts says how many there are. The core puts them
// together again, see geoip in routes.go. No network is lost: the parts are the same list in order.
//
//	go run ./cmd/geosplit -in ../src/main/assets -out ../../ios/Resources/geo
package main

import (
	"flag"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"strings"

	"github.com/xtls/xray-core/common/geodata"
	"google.golang.org/protobuf/proto"
)

// A part takes about 4 MB while it is read.
const partSize = 25000

func main() {
	in := flag.String("in", "", "folder with geoip.dat and geosite.dat")
	out := flag.String("out", "", "output folder")
	flag.Parse()
	if *in == "" || *out == "" {
		log.Fatal("usage: geosplit -in DIR -out DIR")
	}
	check(os.MkdirAll(*out, 0o755))

	data, err := os.ReadFile(filepath.Join(*in, "geoip.dat"))
	check(err)
	var list geodata.GeoIPList
	check(proto.Unmarshal(data, &list))
	entries, parts := split(list.Entry)
	data, err = proto.Marshal(&geodata.GeoIPList{Entry: entries})
	check(err)
	write(*out, "geoip.dat", data)
	write(*out, "geoip.parts", []byte(parts))

	data, err = os.ReadFile(filepath.Join(*in, "geosite.dat"))
	check(err)
	write(*out, "geosite.dat", data)
}

func split(list []*geodata.GeoIP) (entries []*geodata.GeoIP, parts string) {
	for _, e := range list {
		if len(e.Cidr) <= partSize {
			entries = append(entries, e)
			continue
		}
		n := 0
		for from := 0; from < len(e.Cidr); from += partSize {
			n++
			entries = append(entries, &geodata.GeoIP{Code: fmt.Sprintf("%s~%d", e.Code, n),
				Cidr: e.Cidr[from:min(from+partSize, len(e.Cidr))]})
		}
		parts += fmt.Sprintf("%s %d\n", strings.ToLower(e.Code), n)
	}
	return
}

func write(dir, name string, data []byte) {
	path := filepath.Join(dir, name)
	check(os.WriteFile(path, data, 0o644))
	log.Printf("%s: %d bytes", path, len(data))
}

func check(err error) {
	if err != nil {
		log.Fatal(err)
	}
}
