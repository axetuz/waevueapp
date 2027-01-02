package kit

import (
	"runtime"
	"sync"
	"sync/atomic"
	"weak"
)

// Sockets are the connections to the proxy server, to close them when another one takes over. Weak
// pointers: the list does not keep a connection that the core has dropped, and the core gets its connection
// as it is, not wrapped.
type Sockets struct {
	list sync.Map
	last atomic.Int64
}

// Keep adds a connection. end has to close it.
func Keep[T any](s *Sockets, conn *T, end func(*T)) {
	key, pointer := s.last.Add(1), weak.Make(conn)
	s.list.Store(key, func() {
		if c := pointer.Value(); c != nil {
			end(c)
		}
	})
	runtime.AddCleanup(conn, func(key int64) { s.list.Delete(key) }, key)
}

func (s *Sockets) Close() {
	s.list.Range(func(key, end any) bool {
		s.list.Delete(key)
		end.(func())()
		return true
	})
}
