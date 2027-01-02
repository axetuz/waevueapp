//go:build waevue_desktop

package main

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"time"

	"github.com/xtls/xray-core/common"
	"github.com/xtls/xray-core/common/buf"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/outbound"
	"github.com/xtls/xray-core/transport"

	"waevue.cfd/kit"
)

// How the tracker of the connections is put into Xray: every way out of the tunnel (the exit, the direct
// one and the blocking one) is wrapped, so that a connection passes the tracker after it has been routed.

var (
	tracker    = kit.NewTracker(findProgram)
	ended      = make(chan struct{})
	background = context.Background()
	routeTags  = map[kit.Route]string{kit.Proxy: exitTag, kit.Direct: directTag, kit.Block: blockTag}
)

func findProgram(f kit.Flow) string {
	_, _, path, err := xnet.FindProcess(f.Network, f.Source.Addr().String(), f.Source.Port(), f.Target.Addr().String(), f.Target.Port())
	if err != nil {
		return ""
	}
	return path
}

// addExits makes sure that there are a direct and a blocking exit: the rules of the programs may need them
// at any time.
func addExits(safe object) {
	outs := safe["outbounds"].([]any)
	have := map[any]bool{}
	for _, out := range outs {
		have[out.(object)["tag"]] = true
	}
	if !have[blockTag] {
		outs = append(outs, object{"protocol": "blackhole", "tag": blockTag})
	}
	if !have[directTag] {
		outs = append(outs, object{"protocol": "freedom", "tag": directTag, "settings": object{}})
	}
	safe["outbounds"] = outs
}

func exits(instance *core.Instance) outbound.Manager {
	return instance.GetFeature(outbound.ManagerType()).(outbound.Manager)
}

// watchExits puts the wrapped exits in place of those that Xray has made. The exit of the profile goes
// first, to become the default again.
func watchExits(instance *core.Instance) error {
	manager := exits(instance)
	for _, route := range []kit.Route{kit.Proxy, kit.Direct, kit.Block} {
		handler := manager.GetHandler(routeTags[route])
		if handler == nil {
			return errors.New("нет выхода " + routeTags[route])
		}
		if err := manager.RemoveHandler(background, handler.Tag()); err != nil {
			return err
		}
		if err := manager.AddHandler(background, &watched{handler, route, manager}); err != nil {
			return err
		}
	}
	return nil
}

func addExit(instance *core.Instance, config *core.OutboundHandlerConfig) error {
	made, err := core.CreateObject(instance, config)
	if err != nil {
		return err
	}
	handler, manager := made.(outbound.Handler), exits(instance)
	if config.Tag == exitTag {
		handler = &watched{handler, kit.Proxy, manager}
	}
	if err := shareHop(handler); err != nil {
		return err
	}
	return manager.AddHandler(background, handler)
}

type watched struct {
	outbound.Handler
	route   kit.Route
	manager outbound.Manager
}

// Close is not among the methods of the interface that Xray asks for by name.
func (w *watched) Close() error { return common.Close(w.Handler) }

func (w *watched) Dispatch(ctx context.Context, link *transport.Link) {
	inbound, outs := session.InboundFromContext(ctx), session.OutboundsFromContext(ctx)
	if inbound == nil || inbound.Tag != "vpn" || len(outs) == 0 {
		// Of the core itself: a ping or the question for the address of the exit.
		w.Handler.Dispatch(ctx, link)
		return
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	out := outs[len(outs)-1]
	flow := kit.Flow{Network: out.Target.Network.SystemString(), Source: addrPort(inbound.Source), Target: addrPort(out.Target)}
	if out.RouteTarget.Address != nil && out.RouteTarget.Address.Family().IsDomain() {
		flow.Host = out.RouteTarget.Address.Domain()
	}
	conn := tracker.Open(flow, w.route, func() {
		cancel()
		common.Interrupt(link.Reader)
		common.Interrupt(link.Writer)
	})
	defer conn.Ended()
	handler := w.Handler
	if conn.Route != w.route {
		out.Tag = routeTags[conn.Route]
		// While the server is being changed there may be no exit.
		other, _ := w.manager.GetHandler(out.Tag).(*watched)
		if other == nil {
			common.Interrupt(link.Reader)
			common.Interrupt(link.Writer)
			return
		}
		handler = other.Handler
	}
	reader := &countedReader{link.Reader, conn}
	if conn.Route == kit.Block && out.Target.Network == xnet.Network_TCP {
		// What the program wanted to send, as much of it as there is. The blackhole does not read it.
		if data, err := reader.ReadMultiBufferTimeout(50 * time.Millisecond); err == nil {
			buf.ReleaseMulti(data)
		}
	}
	handler.Dispatch(ctx, &transport.Link{Reader: reader, Writer: &countedWriter{link.Writer, conn}})
}

func addrPort(d xnet.Destination) netip.AddrPort {
	if d.Address == nil || !d.Address.Family().IsIP() {
		return netip.AddrPort{}
	}
	ip, _ := netip.AddrFromSlice(d.Address.IP())
	return netip.AddrPortFrom(ip.Unmap(), uint16(d.Port))
}

// The protocols look for the timeout, and for ways to close and interrupt what they were given.
type countedReader struct {
	buf.Reader
	conn *kit.Conn
}

func (r *countedReader) ReadMultiBuffer() (buf.MultiBuffer, error) {
	data, err := r.Reader.ReadMultiBuffer()
	r.conn.Up(int(data.Len()))
	return data, err
}

func (r *countedReader) ReadMultiBufferTimeout(limit time.Duration) (buf.MultiBuffer, error) {
	inner, ok := r.Reader.(buf.TimeoutReader)
	if !ok {
		return nil, buf.ErrReadTimeout
	}
	data, err := inner.ReadMultiBufferTimeout(limit)
	r.conn.Up(int(data.Len()))
	return data, err
}

func (r *countedReader) Interrupt() { common.Interrupt(r.Reader) }

type countedWriter struct {
	buf.Writer
	conn *kit.Conn
}

func (w *countedWriter) WriteMultiBuffer(data buf.MultiBuffer) error {
	w.conn.Down(int(data.Len()))
	return w.Writer.WriteMultiBuffer(data)
}

func (w *countedWriter) Close() error { return common.Close(w.Writer) }
func (w *countedWriter) Interrupt()   { common.Interrupt(w.Writer) }

// Connections to the proxy server, to close them when another one takes over.
var sockets kit.Sockets

func track(conn net.Conn) {
	switch c := conn.(type) {
	case *net.TCPConn:
		kit.Keep(&sockets, c, func(c *net.TCPConn) { c.Close() })
	case *xnet.PacketConnWrapper:
		kit.Keep(&sockets, c, func(c *xnet.PacketConnWrapper) { c.Close() })
	}
}
