#!/bin/sh
# Runs tunnel.py in Docker, for every core at the same time: one container has two VPN servers, another one
# for each core the service with a real tunnel. The network of this computer is not touched.
#
#   sh desktop/tests/tunnel.sh FOLDER [CORE...]
#
# FOLDER has the Linux programs waevue-service, waevue-engine, waevue-mihomo and tunneltest
# (android/backend/cmd/tunneltest), geoip.dat and geosite.dat. With waevue-app-test, the tests of waevue-app
# built for Linux, the app itself connects as well.
set -eu
folder=$(cd "$1" && (pwd -W 2>/dev/null || pwd))
shift
[ $# -gt 0 ] || set -- xray mihomo
cd "$(dirname "$0")"
tests=$(pwd -W 2>/dev/null || pwd)
export MSYS_NO_PATHCONV=1

docker build -q -t waevue-tunnel-test - >/dev/null <<'IMAGE'
FROM ubuntu:24.04
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends ca-certificates curl iproute2 procps python3 \
    libwebkit2gtk-4.1-0 >/dev/null
IMAGE

server=$(docker run -d -v "$folder:/w:ro" waevue-tunnel-test \
	sh -c 'exec /w/tunneltest -json -listen 0.0.0.0 -host "$(hostname -i | cut -d" " -f1)"')
results=$(mktemp -d)
trap 'docker rm -f "$server" >/dev/null; rm -r "$results"' EXIT
for _ in 1 2 3 4 5 6 7 8 9 10; do
	profiles=$(docker logs "$server" 2>/dev/null | grep '^\[{' || true)
	[ -n "$profiles" ] && break
	sleep 1
done

one() {
	docker run --rm --cap-add NET_ADMIN --sysctl net.ipv6.conf.all.disable_ipv6=0 --device /dev/net/tun -e PROFILES="$profiles" -e CORE="$1" \
		-v "$folder:/w:ro" -v "$tests:/tests:ro" waevue-tunnel-test sh -euc '
	# The service trusts only a folder of root.
	mkdir /opt/waevue
	cp /w/waevue-service /w/waevue-engine /w/waevue-mihomo /w/geoip.dat /w/geosite.dat /opt/waevue/
	chmod 755 /opt/waevue/waevue-*
	printf %s "$PROFILES" > /tmp/profiles.json
	python3 /tests/tunnel.py /opt/waevue /tmp/profiles.json "$CORE"
	if [ -f /w/waevue-app-test ]; then
		/opt/waevue/waevue-service run &
		sleep 1
		cp /w/waevue-app-test /tmp/app && chmod 755 /tmp/app
		WAEVUE_TEST_PROFILES=/tmp/profiles.json WAEVUE_TEST_CORE="$CORE" /tmp/app --ignored tunnel
	fi' >"$results/$1" 2>&1 || echo "$1" >>"$results/failed"
}
for core in "$@"; do one "$core" & done
wait
for core in "$@"; do echo "--- $core"; cat "$results/$core"; done
[ ! -f "$results/failed" ]
