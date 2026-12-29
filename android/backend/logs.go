package main

import (
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	clog "github.com/xtls/xray-core/common/log"
)

// Xray log lines stay in process memory only. Java reads them on demand.
const logCapacity = 800

var (
	logLevel  atomic.Int32 // 0 off, 1 error, 2 warning, 3 info, 4 debug
	logAccess atomic.Bool
	logMu     sync.Mutex
	logLines  []string
	logSeq    int64
	ringLog   clog.Handler = ring{}
)

type ring struct{}

func (ring) Handle(m clog.Message) {
	switch msg := m.(type) {
	case *clog.AccessMessage:
		if !logAccess.Load() {
			return
		}
	case *clog.GeneralMessage:
		level := logLevel.Load()
		if level == 0 || int32(msg.Severity) > level {
			return
		}
	default:
		return
	}
	appendLog(m.String())
}

// Access records do not depend on severity. Handle filters them separately.
func (ring) Severity() clog.Severity { return clog.Severity(logLevel.Load()) }

// Every core.New installs its own global handler. Put the ring back afterwards.
func restoreLog() { clog.RegisterHandler(ringLog) }

func appendLog(line string) {
	line = strings.Map(func(r rune) rune {
		if r == 0 || r == '\r' {
			return -1
		}
		if r == '\n' {
			return ' '
		}
		return r
	}, line)
	if len(line) > 2000 {
		line = line[:2000] + "…"
	}
	stamp := time.Now().Format("15:04:05")
	logMu.Lock()
	defer logMu.Unlock()
	logSeq++
	if len(logLines) >= logCapacity {
		copy(logLines, logLines[1:])
		logLines = logLines[:logCapacity-1]
	}
	logLines = append(logLines, stamp+" "+line)
}

// Lines after the given sequence number. The first line holds the last sequence number.
func logsSince(after int64) string {
	logMu.Lock()
	defer logMu.Unlock()
	first := logSeq - int64(len(logLines))
	start := 0
	if after > first {
		start = int(after - first)
	}
	if start > len(logLines) {
		start = len(logLines)
	}
	var b strings.Builder
	b.WriteString(strconv.FormatInt(logSeq, 10))
	for _, line := range logLines[start:] {
		b.WriteByte('\n')
		b.WriteString(line)
	}
	return b.String()
}

func clearLogs() {
	logMu.Lock()
	defer logMu.Unlock()
	logLines = nil
}

func setLogLevel(level int, access bool) {
	if level < 0 {
		level = 0
	}
	if level > 4 {
		level = 4
	}
	logLevel.Store(int32(level))
	logAccess.Store(access)
	restoreLog()
}

func noteLog(severity int, line string) {
	if level := logLevel.Load(); level != 0 && int32(severity) <= level {
		appendLog("[waevue] " + line)
	}
}
