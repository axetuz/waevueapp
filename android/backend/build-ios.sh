#!/bin/sh
# Builds ios/Frameworks/WaevueCore.xcframework from this Go module. Run on a Mac with Xcode and Go.
#   sh android/backend/build-ios.sh
set -eu
cd "$(dirname "$0")"
ROOT=$(cd ../.. && pwd)
WORK=$(mktemp -d)
OUT="$ROOT/ios/Frameworks/WaevueCore.xcframework"
MIN=15.0
trap 'rm -rf "$WORK"' EXIT

build() { # sdk goarch clang-target folder
	sdk=$(xcrun --sdk "$1" --show-sdk-path)
	mkdir -p "$WORK/$4"
	CGO_ENABLED=1 GOOS=ios GOARCH="$2" CC="$(xcrun --sdk "$1" --find clang)" \
	CGO_CFLAGS="-isysroot $sdk -target $3 -O2" CGO_LDFLAGS="-isysroot $sdk -target $3" \
	go build -mod=readonly -trimpath -buildmode=c-archive -ldflags '-s -w -checklinkname=0' \
		-o "$WORK/$4/libwaevue.a" .
}

build iphoneos arm64 "arm64-apple-ios$MIN" device
build iphonesimulator arm64 "arm64-apple-ios$MIN-simulator" sim-arm64
build iphonesimulator amd64 "x86_64-apple-ios$MIN-simulator" sim-x86_64

mkdir -p "$WORK/sim" "$WORK/headers"
lipo -create "$WORK/sim-arm64/libwaevue.a" "$WORK/sim-x86_64/libwaevue.a" -output "$WORK/sim/libwaevue.a"
cp "$WORK/device/libwaevue.h" "$WORK/headers/libwaevue.h"
cat > "$WORK/headers/module.modulemap" <<'EOF'
module WaevueCore {
    header "libwaevue.h"
    link "resolv"
    export *
}
EOF

rm -rf "$OUT"
mkdir -p "$(dirname "$OUT")"
xcodebuild -create-xcframework \
	-library "$WORK/device/libwaevue.a" -headers "$WORK/headers" \
	-library "$WORK/sim/libwaevue.a" -headers "$WORK/headers" \
	-output "$OUT"

# The extension gets about 50 MB: the largest countries are cut into parts.
go run ./cmd/geosplit -in ../src/main/assets -out "$ROOT/ios/Resources/geo"
echo "Built $OUT"
