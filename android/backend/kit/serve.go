// Package kit is what the cores of the apps for Windows, macOS and Linux have in common, whatever their
// protocol code is: the requests of the service, the connections of the programs with their limits, the
// routing rules and the reader of the geo files. It needs nothing but the standard library.
package kit

import (
	"bufio"
	"encoding/json"
	"errors"
	"io"
	"sync"
)

// Request is one line of the input. Cores use the fields that belong to the command.
type Request struct {
	ID      int64           `json:"id"`
	Cmd     string          `json:"cmd"`
	Profile json.RawMessage `json:"profile"`
	Routes  json.RawMessage `json:"routes"`
	Tunnel  Tunnel          `json:"tunnel"`
	Rules   []string        `json:"rules"`
	Apps    []Rule          `json:"apps"`
	App     string          `json:"app"`
	Conn    int64           `json:"conn"`
	Level   int             `json:"level"`
	Access  bool            `json:"access"`
	After   int64           `json:"after"`
}

type Tunnel struct {
	MTU int      `json:"mtu"`
	DNS []string `json:"dns"`
	Ads bool     `json:"ads"`
	// Windows: nothing but this program leaves outside the tunnel, except to the local network.
	Strict bool `json:"strict"`
	// Whether the system has IPv6 at all. Without it an address cannot be given to the interface.
	IPv6 bool `json:"ipv6"`
	// Whether addresses of IPv6 wait until the server has shown that it reaches them.
	Auto6 bool `json:"auto6"`
}

type answer struct {
	ID    int64  `json:"id"`
	Error string `json:"error,omitempty"`
	Value any    `json:"value,omitempty"`
}

// Serve answers one JSON request a line with one JSON answer a line until the input ends.
func Serve(input io.Reader, output io.Writer, handle func(*Request) (any, error)) {
	out := json.NewEncoder(output)
	out.SetEscapeHTML(false)
	var writing sync.Mutex
	in := bufio.NewReaderSize(input, 64*1024)
	for {
		line, err := readLine(in, 4<<20)
		if err != nil {
			return
		}
		var r Request
		if json.Unmarshal(line, &r) != nil {
			return
		}
		go func() {
			value, err := careful(handle, &r)
			clear(line)
			reply := answer{ID: r.ID, Value: value}
			if err != nil {
				reply.Error = err.Error()
			}
			writing.Lock()
			defer writing.Unlock()
			out.Encode(reply)
		}()
	}
}

func careful(handle func(*Request) (any, error), r *Request) (value any, err error) {
	defer func() {
		if recover() != nil {
			value, err = nil, errors.New("внутренняя ошибка ядра")
		}
	}()
	return handle(r)
}

func readLine(in *bufio.Reader, limit int) ([]byte, error) {
	var line []byte
	for {
		part, err := in.ReadSlice('\n')
		line = append(line, part...)
		if err == nil {
			return line, nil
		}
		if !errors.Is(err, bufio.ErrBufferFull) || len(line) > limit {
			return nil, errors.New("no request")
		}
	}
}
