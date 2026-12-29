//go:build ios || waevue_noprotect

package main

import (
	"runtime/debug"
	"syscall"
)

// A packet tunnel provider's own sockets never enter its tunnel, so nothing needs protecting.
func protectControl(_, _ string, _ syscall.RawConn) error { return nil }

// iOS limits a Network Extension to about 50 MB. Collect garbage early instead of growing.
func init() {
	debug.SetGCPercent(25)
	debug.SetMemoryLimit(32 << 20)
}
