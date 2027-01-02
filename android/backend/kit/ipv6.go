package kit

import (
	"context"
	"encoding/json"
	"sync"
	"time"
)

// IPv6 lets addresses of IPv6 into the tunnel. Left to itself it does so only when the server has shown
// that it reaches them: a program that gets no answer over IPv6 waits for long before it takes IPv4, while one
// that is refused takes it at once.
type IPv6 struct {
	Tracker *Tracker
	Log     func(string)
	// Announce tells the system whether its programs can use IPv6, see AnnounceIPv6.
	Announce func(works bool) error

	mu        sync.Mutex
	auto, off bool
	turn      int
	works     bool
	announced bool
}

// Start takes what the user has chosen for a new tunnel.
func (s *IPv6) Start(tunnel Tunnel, routes json.RawMessage, dial Dial) {
	var chosen struct {
		IPv6 *bool `json:"ipv6"`
	}
	_ = json.Unmarshal(routes, &chosen)
	s.mu.Lock()
	s.auto, s.off = tunnel.Auto6, !tunnel.IPv6 || chosen.IPv6 != nil && !*chosen.IPv6
	// A core that was killed may have left its word.
	s.announced = true
	s.announce(false)
	s.mu.Unlock()
	s.Look(dial)
}

// Stop belongs to the end of the tunnel.
func (s *IPv6) Stop() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.turn++
	s.works = false
	s.announce(false)
}

// Look finds out whether the server behind dial reaches IPv6. When IPv6 is always on that is only for the user
// to know, and the addresses go to the server in any case.
func (s *IPv6) Look(dial Dial) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.turn++
	turn := s.turn
	s.works = false
	if s.off {
		return
	}
	s.Tracker.RefuseIPv6(s.auto)
	if !s.auto {
		s.announce(true)
	}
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
		} else {
			s.giveUp(turn)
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
		s.announce(true)
		s.Log("сервер поддерживает IPv6")
	}
}

func (s *IPv6) giveUp(turn int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.turn == turn && s.auto {
		s.announce(false)
		s.Log("сервер не поддерживает IPv6, в туннеле остаётся IPv4")
	}
}

// announce is called under the lock, and only for news: programs may take it for another network.
func (s *IPv6) announce(works bool) {
	if s.Announce == nil || works == s.announced {
		return
	}
	s.announced = works
	if err := s.Announce(works); err != nil {
		s.Log("системе не сообщено об IPv6: " + err.Error())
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
