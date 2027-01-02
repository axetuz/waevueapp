// The mihomo core of the apps for Windows, macOS and Linux: github.com/metacubex/mihomo with the same
// requests as the Xray one, see android/backend/desktop.go.
//
//	go build -tags with_gvisor -o waevue-mihomo .
//
// mihomo is under the GPL, version 3, and so is this program, see LICENSE. It is a program of its own: the
// service starts it and talks to it through its input and output.
//
// Of mihomo it takes the interface, the protocols and the handling of connections. The rules, the count of
// the traffic and the limits are the ones of the package kit, to be the same with every core. mihomo reads
// no file, opens no port and looks up no name here.
package main

import (
	"errors"
	"flag"
	"io"
	"os"
	"runtime/debug"
	"strings"

	mlog "github.com/metacubex/mihomo/log"
	"github.com/sirupsen/logrus"

	"waevue.cfd/kit"
)

var (
	assets  string
	journal kit.Log
)

func main() {
	flag.StringVar(&assets, "assets", "", "folder with geoip.dat and geosite.dat")
	flag.Parse()
	journal.SetLevel(2, false)
	// The output belongs to the answers. mihomo would write its log there.
	logrus.SetOutput(io.Discard)
	go keepLog()
	kit.Serve(os.Stdin, os.Stdout, handle)
	stopTunnel()
}

func keepLog() {
	levels := map[mlog.LogLevel]int{mlog.ERROR: 1, mlog.WARNING: 2, mlog.INFO: 3, mlog.DEBUG: 4}
	for event := range mlog.Subscribe() {
		if event.LogLevel == mlog.INFO && (strings.HasPrefix(event.Payload, "[TCP]") || strings.HasPrefix(event.Payload, "[UDP]")) {
			journal.Access(event.Payload)
		} else if level := levels[event.LogLevel]; level > 0 {
			journal.Add(level, event.Payload)
		}
	}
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
		exit, err := newExit(r.Profile)
		if err == nil {
			exit.close()
		}
		return err == nil, nil
	case "probe":
		return probe(r.Profile), nil
	case "ping":
		return ping(r.Profile), nil
	case "inspect":
		return inspect(r.Profile), nil
	case "info":
		if current.Load() == nil {
			return nil, errors.New("туннель не запущен")
		}
		found := kit.Inspection{Exit: kit.FindExit(dialExit), IPv6: ipv6.Works()}
		found.Other = carrier
		return found, nil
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
	case "trim":
		debug.FreeOSMemory()
		return nil, nil
	case "level":
		journal.SetLevel(r.Level, r.Access)
		return nil, nil
	case "logs":
		return journal.Since(r.After), nil
	case "clear":
		journal.Clear()
		return nil, nil
	}
	return nil, errors.New("неизвестная команда")
}
