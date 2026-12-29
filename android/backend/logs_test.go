package main

import (
	"strconv"
	"strings"
	"testing"

	clog "github.com/xtls/xray-core/common/log"
	xnet "github.com/xtls/xray-core/common/net"
)

func TestLogRing(t *testing.T) {
	clearLogs()
	setLogLevel(0, false)
	noteLog(1, "hidden")
	if got := logsSince(0); strings.Contains(got, "hidden") {
		t.Fatal("log written while disabled")
	}
	setLogLevel(2, false)
	clog.Record(&clog.GeneralMessage{Severity: clog.Severity_Info, Content: "info line"})
	clog.Record(&clog.GeneralMessage{Severity: clog.Severity_Warning, Content: "warn\nline"})
	clog.Record(&clog.AccessMessage{From: xnet.TCPDestination(xnet.LocalHostIP, 1), To: "tcp:example.ru:443", Status: clog.AccessAccepted})
	got := logsSince(0)
	if strings.Contains(got, "info line") || !strings.Contains(got, "warn line") || strings.Contains(got, "example.ru") {
		t.Fatalf("level filter: %q", got)
	}
	setLogLevel(2, true)
	clog.Record(&clog.AccessMessage{From: xnet.TCPDestination(xnet.LocalHostIP, 1), To: "tcp:example.ru:443", Status: clog.AccessAccepted})
	lines := strings.Split(logsSince(0), "\n")
	seq, _ := strconv.ParseInt(lines[0], 10, 64)
	if !strings.Contains(lines[len(lines)-1], "example.ru") {
		t.Fatalf("access log missing: %q", lines)
	}
	if next := logsSince(seq); next != lines[0] {
		t.Fatalf("expected no new lines, got %q", next)
	}
	for i := 0; i < logCapacity+50; i++ {
		noteLog(1, "line "+strconv.Itoa(i))
	}
	all := strings.Split(logsSince(0), "\n")
	if len(all)-1 != logCapacity || !strings.HasSuffix(all[len(all)-1], "line "+strconv.Itoa(logCapacity+49)) {
		t.Fatalf("ring size %d", len(all)-1)
	}
	setLogLevel(0, false)
}
