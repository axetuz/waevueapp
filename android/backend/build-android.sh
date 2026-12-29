#!/bin/sh
# Builds src/main/jniLibs/*/libwaevue.so from this Go module on macOS or Linux (build.ps1 does the same on Windows).
#   ANDROID_NDK_HOME=/path/to/android-ndk-r28c sh android/backend/build-android.sh
set -eu
cd "$(dirname "$0")"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK r28c}"
BIN=$(echo "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin)

build() { # goarch abi triple
	mkdir -p "../src/main/jniLibs/$2"
	# Xray's Android dependency anet uses go:linkname to access net.zoneCache.
	CGO_ENABLED=1 GOOS=android GOARCH="$1" CC="$BIN/$3-linux-android26-clang" \
	go build -mod=readonly -trimpath -buildmode=c-shared \
		-ldflags '-s -w -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384' \
		-o "../src/main/jniLibs/$2/libwaevue.so" .
	ls -l "../src/main/jniLibs/$2/libwaevue.so"
}

build arm64 arm64-v8a aarch64
build amd64 x86_64 x86_64
