//go:build android || ios

package main

import "C"

import "runtime/debug"

// TrimMemory runs a full collection and returns freed heap pages to the system at once.
// The scavenger would release them only gradually, so after a batch of profile checks or
// pings the app's footprint stayed high. Call it after such batches and when the app goes
// to the background; it pauses the calling thread for a few milliseconds.
//
//export TrimMemory
func TrimMemory() {
	debug.FreeOSMemory()
}
