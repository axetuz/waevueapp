package kit

import (
	"context"
	"sync"
	"time"
)

// IPv6 lets addresses of IPv6 into the tunnel. Left to itself it does so only when the server has shown
// that it reaches them: a program that gets no answer over IPv6 waits for long before it takes IPv4, while one
// that is refused takes it at once.
type IPv6 struct {
	Tracker *Tracker
	Log     func(string)

	mu    sync.Mutex
	turn  int
	works bool
}

// Look finds out whether the server behind dial reaches IPv6. Without auto that is only for the user to
// know, and the addresses go to the server in any case.
func (s *IPv6) Look(dial Dial, auto bool) {
	s.mu.Lock()
	s.turn++
	turn := s.turn
	s.works = false
	s.Tracker.RefuseIPv6(auto)
	s.mu.Unlock()
	go func() {
		// A server that does not answer at all says nothing about IPv6.
		for silent := 0; silent < 20; silent++ {
			if ReachesIPv6(dial) {
				s.settle(turn)
				return
			}
			if ms, _ := Latency(dial, 4*time.Second); ms > 0 {
				break
			}
			if time.Sleep(time.Second); !s.isLast(turn) {
				return
			}
		}
		// Once more: one lost packet must not turn IPv6 off until the next connection.
		if ReachesIPv6(dial) {
			s.settle(turn)
		} else if s.isLast(turn) && auto {
			s.Log("сервер не поддерживает IPv6, в туннеле остаётся IPv4")
		}
	}()
}

// Works tells whether the last look has found IPv6.
func (s *IPv6) Works() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.works
}

func (s *IPv6) isLast(turn int) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.turn == turn
}

func (s *IPv6) settle(turn int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.turn == turn {
		s.works = true
		s.Tracker.RefuseIPv6(false)
		s.Log("сервер поддерживает IPv6")
	}
}

// ReachesIPv6 tells whether a server opens addresses of IPv6. Some networks miss a route to one of the two.
func ReachesIPv6(dial Dial) bool {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	found := make(chan bool, len(targets6))
	for _, target := range targets6 {
		go func() {
			conn, err := handshake(ctx, dial, target)
			if err == nil {
				conn.Close()
			}
			found <- err == nil
		}()
	}
	for range targets6 {
		if <-found {
			return true
		}
	}
	return false
}
