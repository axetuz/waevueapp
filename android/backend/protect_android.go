//go:build android && !waevue_noprotect

package main

// int protectSocket(int fd);
import "C"

import "syscall"

// Android routes the app's own sockets into the VPN unless VpnService.protect excludes them.
func protectControl(_, _ string, c syscall.RawConn) error {
	ok := false
	if e := c.Control(func(fd uintptr) { ok = C.protectSocket(C.int(fd)) != 0 }); e != nil {
		return e
	}
	if !ok {
		return invalid
	}
	return nil
}
