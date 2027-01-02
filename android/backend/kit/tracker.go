package kit

import (
	"cmp"
	"net/netip"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Route is where a connection goes.
type Route int

const (
	Proxy Route = iota
	Direct
	Block
)

const (
	keptSamples = 1800 // half an hour, one a second
	keptApps    = 200
	keptEnded   = 20 // of one program
	shownConns  = 400
)

// Rule is what the user has decided for a program. Speeds are in bytes a second, 0 is no limit.
type Rule struct {
	App   string `json:"app"`
	Route string `json:"route"` // "", "vpn", "direct" or "block"
	Down  int64  `json:"down"`
	Up    int64  `json:"up"`
}

// Flow is a connection as it comes out of the tunnel.
type Flow struct {
	Network string // "tcp" or "udp"
	Source  netip.AddrPort
	Target  netip.AddrPort
	Host    string // the site, when it is known
}

// Tracker knows every connection in the tunnel and the program it belongs to.
type Tracker struct {
	// Find returns the path of the program behind a connection, "" when it is not known.
	Find func(Flow) string

	mu      sync.Mutex
	last    int64
	apps    map[string]*app
	conns   map[int64]*Conn
	rules   map[string]Rule
	total   [3][2]atomic.Int64
	blocked atomic.Int64
	no6     atomic.Bool

	samples []Sample
	seq     int64
	before  Sample
	places  chan struct{}
}

// Sample is one second: bytes down and up through the proxy, directly and blocked, then the number of
// blocked connections.
type Sample [7]int64

type app struct {
	id       string
	down, up bucket
	ended    [3][2]int64
	speed    [2]int64
	blocked  int64
	recent   []Connection
	seen     time.Time
}

// Conn is an open connection.
type Conn struct {
	Route Route

	id      int64
	flow    Flow
	tracker *Tracker
	app     atomic.Pointer[app]
	count   [2]atomic.Int64
	before  [2]int64
	speed   [2]int64
	since   time.Time
	end     func()
	over    chan struct{}
	once    sync.Once
	// Under the lock of the tracker.
	known, ended bool
}

func NewTracker(find func(Flow) string) *Tracker {
	return &Tracker{Find: find, apps: map[string]*app{}, conns: map[int64]*Conn{}, rules: map[string]Rule{},
		places: make(chan struct{}, 4)}
}

// Program is the name a program goes by here: its path, on macOS that of the whole application.
func Program(path string) string {
	path = strings.TrimSuffix(path, " (deleted)")
	if runtime.GOOS == "darwin" {
		if name, _, inside := strings.Cut(path, ".app/"); inside {
			return name + ".app"
		}
	}
	return filepath.FromSlash(path)
}

func key(id string) string {
	if runtime.GOOS == "windows" {
		return strings.ToLower(id)
	}
	return id
}

// Open registers a connection. The rule of its program may change where it goes, see Conn.Route. end has to
// close it; it is called when the user wants that.
func (t *Tracker) Open(flow Flow, route Route, end func()) *Conn {
	route = t.within(flow, route)
	c := &Conn{Route: route, flow: flow, tracker: t, since: time.Now(), end: end, over: make(chan struct{})}
	t.mu.Lock()
	t.last++
	c.id = t.last
	t.conns[c.id] = c
	c.app.Store(t.program(""))
	ruled := len(t.rules) > 0
	t.mu.Unlock()
	if ruled {
		// Looking a program up takes a moment. Only its rule makes it worth waiting for.
		c.Route = t.identify(c)
	} else {
		go func() {
			// A rule may have come meanwhile.
			if t.identify(c) != route {
				end()
			}
		}()
	}
	return c
}

// identify finds the program of a connection and returns where its rule sends it.
func (t *Tracker) identify(c *Conn) Route {
	t.places <- struct{}{}
	id := Program(t.Find(c.flow))
	<-t.places
	t.mu.Lock()
	defer t.mu.Unlock()
	program := t.program(id)
	c.app.Store(program)
	c.known = true
	if c.ended {
		t.settle(c)
	}
	return t.within(c.flow, t.rules[key(id)].route(c.flow, c.Route))
}

// RefuseIPv6 keeps addresses of IPv6 from the proxy, for a server that does not reach them.
func (t *Tracker) RefuseIPv6(yes bool) { t.no6.Store(yes) }

func (t *Tracker) within(flow Flow, route Route) Route {
	if route == Proxy && flow.Target.Addr().Is6() && t.no6.Load() {
		return Block
	}
	return route
}

// route applies the rule of a program. What the user or a list blocks stays blocked. Names are always asked
// for through the VPN, and the local network is never looked for behind it.
func (r Rule) route(flow Flow, route Route) Route {
	switch {
	case r.Route == "block":
		return Block
	case route == Block || r.Route == "" || flow.Target.Port() == 53:
		return route
	case r.Route == "direct":
		return Direct
	case flow.Target.Addr().IsPrivate() || flow.Target.Addr().IsLinkLocalUnicast():
		return route
	}
	return Proxy
}

// program finds or adds a program. The lock is held.
func (t *Tracker) program(id string) *app {
	p := t.apps[key(id)]
	if p == nil {
		if len(t.apps) >= keptApps {
			t.forget()
		}
		p = &app{id: id}
		rule := t.rules[key(id)]
		p.down.set(rule.Down)
		p.up.set(rule.Up)
		t.apps[key(id)] = p
	}
	p.seen = time.Now()
	return p
}

// forget drops the program without connections that has been quiet for the longest time.
func (t *Tracker) forget() {
	busy := map[*app]bool{}
	for _, c := range t.conns {
		busy[c.app.Load()] = true
	}
	oldest := ""
	for id, p := range t.apps {
		if !busy[p] && (oldest == "" || p.seen.Before(t.apps[oldest].seen)) {
			oldest = id
		}
	}
	delete(t.apps, oldest)
}

// Down counts received bytes and holds them back while the program is over its limit.
func (c *Conn) Down(n int) { c.pass(0, n) }

// Up does the same for sent ones.
func (c *Conn) Up(n int) { c.pass(1, n) }

func (c *Conn) pass(direction, n int) {
	if n <= 0 {
		return
	}
	c.count[direction].Add(int64(n))
	c.tracker.total[c.Route][direction].Add(int64(n))
	program := c.app.Load()
	limit := &program.down
	if direction == 1 {
		limit = &program.up
	}
	limit.take(n, c.over)
}

// Ended has to be called once the connection is over, however it came to that.
func (c *Conn) Ended() {
	c.once.Do(func() {
		close(c.over)
		t := c.tracker
		if c.Route == Block {
			t.blocked.Add(1)
		}
		t.mu.Lock()
		defer t.mu.Unlock()
		c.ended = true
		if c.known {
			t.settle(c)
		}
	})
}

// settle moves an ended connection into the totals of its program.
func (t *Tracker) settle(c *Conn) {
	delete(t.conns, c.id)
	p := c.app.Load()
	for i := range c.count {
		p.ended[c.Route][i] += c.count[i].Load()
	}
	if c.Route == Block {
		p.blocked++
	}
	c.speed = [2]int64{}
	p.recent = append(p.recent, c.show())
	if len(p.recent) > keptEnded {
		p.recent = slices.Delete(p.recent, 0, len(p.recent)-keptEnded)
	}
}

// SetRules replaces all rules. Connections that would go another way now are closed: programs open new ones.
func (t *Tracker) SetRules(rules []Rule) {
	t.mu.Lock()
	old := t.rules
	t.rules = make(map[string]Rule, len(rules))
	for _, rule := range rules {
		t.rules[key(rule.App)] = rule
	}
	for id, p := range t.apps {
		rule := t.rules[id]
		p.down.set(rule.Down)
		p.up.set(rule.Up)
	}
	var changed []*Conn
	for _, c := range t.conns {
		id := key(c.app.Load().id)
		if c.known && t.rules[id].Route != old[id].Route {
			changed = append(changed, c)
		}
	}
	t.mu.Unlock()
	for _, c := range changed {
		c.end()
	}
}

// Close ends one connection, or with 0 all of a program, or with everything all there are.
func (t *Tracker) Close(program string, id int64, everything bool) {
	t.mu.Lock()
	var list []*Conn
	for _, c := range t.conns {
		if everything || key(c.app.Load().id) == key(program) && (id == 0 || c.id == id) {
			list = append(list, c)
		}
	}
	t.mu.Unlock()
	for _, c := range list {
		c.end()
	}
}

// Sampling measures the speeds once a second until stop is closed.
func (t *Tracker) Sampling(stop <-chan struct{}) {
	tick := time.NewTicker(time.Second)
	defer tick.Stop()
	for {
		select {
		case <-stop:
			return
		case <-tick.C:
			t.sample()
		}
	}
}

func (t *Tracker) sample() {
	t.mu.Lock()
	defer t.mu.Unlock()
	for _, p := range t.apps {
		p.speed = [2]int64{}
	}
	for _, c := range t.conns {
		p := c.app.Load()
		for i := range c.count {
			now := c.count[i].Load()
			c.speed[i] = now - c.before[i]
			c.before[i] = now
			p.speed[i] += c.speed[i]
		}
	}
	var now, delta Sample
	for route := range t.total {
		for i := range t.total[route] {
			now[route*2+i] = t.total[route][i].Load()
		}
	}
	now[6] = t.blocked.Load()
	for i := range now {
		delta[i] = now[i] - t.before[i]
	}
	t.before = now
	t.seq++
	if len(t.samples) >= keptSamples {
		copy(t.samples, t.samples[1:])
		t.samples = t.samples[:keptSamples-1]
	}
	t.samples = append(t.samples, delta)
}

// Traffic is the answer to "traffic".
type Traffic struct {
	Seq     int64    `json:"seq"`
	Total   Sample   `json:"total"`
	Samples []Sample `json:"samples"`
}

// Traffic returns the totals and the seconds after a number that an earlier answer gave.
func (t *Tracker) Traffic(after int64) Traffic {
	t.mu.Lock()
	defer t.mu.Unlock()
	fresh := min(max(t.seq-after, 0), int64(len(t.samples)))
	return Traffic{t.seq, t.before, append([]Sample{}, t.samples[int64(len(t.samples))-fresh:]...)}
}

// Totals are the bytes that went through the tunnel, down and up. Blocked ones went nowhere.
func (t *Tracker) Totals() [2]int64 {
	var sum [2]int64
	for i := range sum {
		sum[i] = t.total[Proxy][i].Load() + t.total[Direct][i].Load()
	}
	return sum
}

// App is a line of the answer to "apps".
type App struct {
	ID      string      `json:"id"`
	Down    int64       `json:"down"`
	Up      int64       `json:"up"`
	Speed   [2]int64    `json:"speed"`
	Open    int         `json:"open"`
	Blocked int64       `json:"blocked"`
	Routes  [3][2]int64 `json:"routes"`
}

func (t *Tracker) Apps() []App {
	t.mu.Lock()
	defer t.mu.Unlock()
	index := make(map[*app]*App, len(t.apps))
	for _, p := range t.apps {
		index[p] = &App{ID: p.id, Speed: p.speed, Blocked: p.blocked, Routes: p.ended}
	}
	for _, c := range t.conns {
		line := index[c.app.Load()]
		// Unknown for a moment: not yet a line of its own.
		if line == nil || !c.known {
			continue
		}
		if !c.ended {
			line.Open++
		}
		for i := range c.count {
			line.Routes[c.Route][i] += c.count[i].Load()
		}
	}
	list := make([]App, 0, len(index))
	for _, line := range index {
		for route := range line.Routes {
			line.Down += line.Routes[route][0]
			line.Up += line.Routes[route][1]
		}
		if line.ID != "" || line.Open > 0 || line.Down+line.Up+line.Blocked > 0 {
			list = append(list, *line)
		}
	}
	slices.SortFunc(list, func(a, b App) int { return strings.Compare(a.ID, b.ID) })
	return list
}

// Connection is a line of the answer to "connections".
type Connection struct {
	ID      int64    `json:"id"`
	Network string   `json:"network"`
	Host    string   `json:"host"`
	Address string   `json:"address"`
	Route   Route    `json:"route"`
	Down    int64    `json:"down"`
	Up      int64    `json:"up"`
	Speed   [2]int64 `json:"speed"`
	Seconds int64    `json:"seconds"`
	Ended   bool     `json:"ended"`
}

func (c *Conn) show() Connection {
	return Connection{c.id, c.flow.Network, c.flow.Host, c.flow.Target.String(), c.Route, c.count[0].Load(),
		c.count[1].Load(), c.speed, int64(time.Since(c.since).Seconds()), c.ended}
}

// Connections lists those of a program, the latest first, and then some that have ended.
func (t *Tracker) Connections(program string) []Connection {
	t.mu.Lock()
	defer t.mu.Unlock()
	list := []Connection{}
	for _, c := range t.conns {
		if c.known && !c.ended && key(c.app.Load().id) == key(program) {
			list = append(list, c.show())
		}
	}
	slices.SortFunc(list, func(a, b Connection) int { return cmp.Compare(b.ID, a.ID) })
	if len(list) > shownConns {
		list = list[:shownConns]
	}
	if p := t.apps[key(program)]; p != nil {
		for _, c := range slices.Backward(p.recent) {
			list = append(list, c)
		}
	}
	return list
}

// bucket lets bytes pass at a rate. The next ones wait until the earlier ones are paid for.
type bucket struct {
	rate atomic.Int64
	mu   sync.Mutex
	next time.Time
}

const burst = 100 * time.Millisecond

func (b *bucket) set(rate int64) {
	if b.rate.Swap(max(rate, 0)) != rate {
		b.mu.Lock()
		b.next = time.Time{}
		b.mu.Unlock()
	}
}

func (b *bucket) take(n int, over <-chan struct{}) {
	rate := b.rate.Load()
	if rate <= 0 {
		return
	}
	b.mu.Lock()
	if first := time.Now().Add(-burst); b.next.Before(first) {
		b.next = first
	}
	b.next = b.next.Add(time.Duration(float64(n) / float64(rate) * float64(time.Second)))
	until := b.next
	b.mu.Unlock()
	// In steps, to notice when the limit changes.
	for wait := time.Until(until); wait > 0 && b.rate.Load() == rate; wait = time.Until(until) {
		select {
		case <-over:
			return
		case <-time.After(min(wait, 200*time.Millisecond)):
		}
	}
}
