//go:build !darwin

package kit

// AnnounceIPv6 has nothing to tell: for other systems the addresses and the routes of the tunnel are enough.
func AnnounceIPv6(bool) error { return nil }
