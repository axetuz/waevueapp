package kit

import (
	"strconv"
	"strings"
	"sync"
	"time"
)

const keptLines = 800

// Log keeps the last lines in memory and nowhere else.
type Log struct {
	mu     sync.Mutex
	level  int // 0 off, 1 error, 2 warning, 3 info, 4 debug
	access bool
	lines  []string
	seq    int64
}

func (l *Log) SetLevel(level int, access bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.level, l.access = min(max(level, 0), 4), access
}

// Add keeps a line if its level is wanted.
func (l *Log) Add(level int, line string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if level <= l.level {
		l.keep(line)
	}
}

// Access keeps a line about a connection if the user wants to see those.
func (l *Log) Access(line string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.access {
		l.keep(line)
	}
}

func (l *Log) keep(line string) {
	line = strings.NewReplacer("\x00", "", "\r", "", "\n", " ").Replace(line)
	if len(line) > 2000 {
		line = strings.ToValidUTF8(line[:2000], "") + "…"
	}
	l.seq++
	if len(l.lines) >= keptLines {
		copy(l.lines, l.lines[1:])
		l.lines = l.lines[:keptLines-1]
	}
	l.lines = append(l.lines, time.Now().Format("15:04:05")+" "+line)
}

// Since returns the number of the last line and then those after a number.
func (l *Log) Since(after int64) string {
	l.mu.Lock()
	defer l.mu.Unlock()
	fresh := min(max(l.seq-after, 0), int64(len(l.lines)))
	return strings.Join(append([]string{strconv.FormatInt(l.seq, 10)}, l.lines[int64(len(l.lines))-fresh:]...), "\n")
}

func (l *Log) Clear() {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.lines = nil
}
