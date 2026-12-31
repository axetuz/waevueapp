#!/bin/bash
# Build, install or update and launch Waevue for iOS in the simulator or on a connected iPhone.
#
#   scripts/ios.sh sim                       pick an iOS version and a simulator from a menu
#   scripts/ios.sh sim --ios 26.2 --device "iPhone 17 Pro"
#   scripts/ios.sh device                    pick a connected iPhone or iPad from a menu
#   scripts/ios.sh device --device "iPhone axetuz" --team ABCDE12345
#   scripts/ios.sh list                      show iOS versions, simulators and devices
#
# Options:
#   --ios <version>      simulator iOS version (26.2, 18.6 …); a menu when left out
#   --device <name|id>   simulator or device name or identifier; a menu when left out
#   --team <id>          Apple team id for signing on a device (or DEVELOPMENT_TEAM in Config/Local.xcconfig)
#   --release            Release configuration instead of Debug
#   --no-vpn             device only: build without the VPN tunnel, for a free Apple ID (Personal Team).
#                        The interface works, connecting does not; its own bundle id, lives 7 days.
#   --core               rebuild the Go core (WaevueCore.xcframework) first
#   --no-build           install the last build again without building
#   --fresh              remove the app first (clears its data) before installing
#   --logs               stream the app's log after launch (Ctrl-C to stop)
#   --open <screen>      Debug only: open a screen at launch (settings, dev, live, update, protection, ondemand, login, forgot, register)
#
# Installing over an existing copy keeps its data, so the same command updates the app.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
IOS="$ROOT/ios"
DERIVED="$IOS/build/DerivedData"
BUNDLE_ID=$(sed -n 's/^APP_BUNDLE_ID *= *//p' "$IOS/Config/Waevue.xcconfig" | head -1)
[ -f "$IOS/Config/Local.xcconfig" ] && LOCAL_ID=$(sed -n 's/^APP_BUNDLE_ID *= *//p' "$IOS/Config/Local.xcconfig" | head -1) && [ -n "$LOCAL_ID" ] && BUNDLE_ID=$LOCAL_ID
BUNDLE_ID=${BUNDLE_ID:-app.waevue.ios}

bold() { printf '\033[1m%s\033[0m\n' "$*"; }
fail() { printf '\033[31m%s\033[0m\n' "$*" >&2; exit 1; }

# xcodebuild needs Xcode, not the Command Line Tools; no sudo needed for this.
if ! xcodebuild -version >/dev/null 2>&1; then
	XCODE=$(ls -d /Applications/Xcode*.app 2>/dev/null | sort | tail -1)
	[ -n "$XCODE" ] || fail "Xcode не найден в /Applications"
	export DEVELOPER_DIR="$XCODE/Contents/Developer"
fi

MODE=${1:-}
[ -n "$MODE" ] && shift || true
NOVPN=0 RUNTIME="" DEVICE="" TEAM="" CONFIG=Debug CORE=0 BUILD=1 FRESH=0 LOGS=0 OPEN=""
while [ $# -gt 0 ]; do
	case "$1" in
		--ios) RUNTIME=$2; shift 2 ;;
		--device) DEVICE=$2; shift 2 ;;
		--team) TEAM=$2; shift 2 ;;
		--release) CONFIG=Release; shift ;;
		--no-vpn) NOVPN=1; shift ;;
		--core) CORE=1; shift ;;
		--no-build) BUILD=0; shift ;;
		--fresh) FRESH=1; shift ;;
		--logs) LOGS=1; shift ;;
		--open) OPEN=$2; shift 2 ;;
		-h|--help) sed -n '2,25p' "$0"; exit 0 ;;
		*) fail "Неизвестный параметр: $1" ;;
	esac
done

# Reads JSON from stdin and prints rows "id<TAB>label"; the program is the Python expression for one source.
json_rows() { python3 -I -c "import json,sys; d=json.load(sys.stdin)
$1"; }

# Shows a numbered menu of "id<TAB>label" rows and prints the chosen id.
choose() {
	local title=$1 rows=$2 count i=1 answer
	count=$(printf '%s\n' "$rows" | grep -c . || true)
	[ "$count" -gt 0 ] || fail "$title: ничего не найдено"
	if [ "$count" -eq 1 ]; then printf '%s\n' "$rows" | cut -f1; return; fi
	bold "$title" >&2
	printf '%s\n' "$rows" | while IFS=$'\t' read -r _ label; do printf '  %2d) %s\n' "$i" "$label" >&2; i=$((i + 1)); done
	while :; do
		printf 'Номер [1]: ' >&2
		read -r answer </dev/tty || true
		answer=${answer:-1}
		if [ "$answer" -ge 1 ] 2>/dev/null && [ "$answer" -le "$count" ]; then
			printf '%s\n' "$rows" | sed -n "${answer}p" | cut -f1
			return
		fi
	done
}

runtimes() {
	xcrun simctl list runtimes available -j | json_rows '
for r in d["runtimes"]:
    if r.get("platform") == "iOS" and r.get("isAvailable", True):
        print(r["identifier"] + "\t" + r["name"])'
}

simulators() { # runtime identifier
	xcrun simctl list devices available -j | RT="$1" json_rows '
import os
for d in d["devices"].get(os.environ["RT"], []):
    print(d["udid"] + "\t" + d["name"] + ("  (запущен)" if d["state"] == "Booted" else ""))'
}

devices() {
	local out
	out=$(mktemp)
	xcrun devicectl list devices --json-output "$out" >/dev/null 2>&1 || true
	json_rows '
for x in d.get("result", {}).get("devices", []):
    h = x.get("hardwareProperties", {}); p = x.get("deviceProperties", {}); c = x.get("connectionProperties", {})
    if h.get("platform") != "iOS": continue
    state = "подключён" if c.get("tunnelState") in ("connected", "disconnected") or c.get("pairingState") == "paired" else c.get("pairingState", "?")
    print(x["identifier"] + "\t" + p.get("name", "?") + " · " + h.get("marketingName", h.get("productType", "")) + " · iOS " + p.get("osVersionNumber", "?") + " · " + state)' <"$out"
	rm -f "$out"
}

prepare() {
	if [ "$CORE" = 1 ] || [ ! -d "$IOS/Frameworks/WaevueCore.xcframework" ]; then
		bold "Сборка ядра Go…"
		sh "$ROOT/android/backend/build-ios.sh"
	fi
	if [ ! -d "$IOS/Waevue.xcodeproj" ] || [ "$IOS/project.yml" -nt "$IOS/Waevue.xcodeproj/project.pbxproj" ] \
		|| [ -n "$(find "$IOS/App" "$IOS/Shared" "$IOS/Tunnel" "$IOS/Widgets" "$IOS/Activity" -newer "$IOS/Waevue.xcodeproj/project.pbxproj" \( -name '*.swift' -o -name '*.h' \) -print -quit 2>/dev/null)" ]; then
		command -v xcodegen >/dev/null || fail "Нужен XcodeGen: brew install xcodegen"
		bold "Генерация проекта…"
		(cd "$IOS" && xcodegen generate --quiet)
	fi
}

# A separate project without the tunnel extension and the capabilities a free Apple ID lacks
# (Network Extensions, App Groups). Generated as WaevueNoVpn.xcodeproj, so the real project stays as it is.
NOVPN_DIR="$IOS/build/novpn"
prepare_novpn() {
	command -v xcodegen >/dev/null || fail "Нужен XcodeGen: brew install xcodegen"
	mkdir -p "$NOVPN_DIR"
	python3 - "$IOS/project.yml" "$NOVPN_DIR/project.yml" <<'PY'
import re, sys
text = open(sys.argv[1]).read()
# Drop the tunnel target (from its key to the next target) and its embedding.
text = re.sub(r"\n  WaevueTunnel:\n.*?(?=\n  WaevueWidgets:)", "\n", text, flags=re.S)
text = text.replace("      - target: WaevueTunnel\n        embed: true\n", "")
text = text.replace("        com.apple.security.application-groups: [$(APP_GROUP)]\n", "")
text = text.replace("        com.apple.developer.networking.networkextension: [packet-tunnel-provider]\n", "")
text = text.replace("path: App/Waevue.entitlements", "path: build/novpn/Waevue.entitlements")
text = text.replace("        NSSupportsLiveActivities: true\n", "        NSSupportsLiveActivities: true\n        WaevueNoVpn: true\n")
text = text.replace("name: Waevue\n", "name: WaevueNoVpn\n", 1)
# The geo files usually come with the tunnel.
text = text.replace("      - path: Activity\n    dependencies:\n      - framework",
                    "      - path: Activity\n      - path: Resources/geo\n        type: folder\n        buildPhase: resources\n"
                    "    dependencies:\n      - framework", 1)
assert "Resources/geo" in text
assert "WaevueTunnel:" not in text and "networkextension" not in text and "WaevueNoVpn" in text
open(sys.argv[2], "w").write(text)
PY
	(cd "$IOS" && xcodegen generate --quiet --spec "$NOVPN_DIR/project.yml" --project-root "$IOS" --project "$IOS")
}

build() { # destination, extra settings…
	local destination=$1; shift
	local project="$IOS/Waevue.xcodeproj"
	[ "$NOVPN" = 1 ] && project="$IOS/WaevueNoVpn.xcodeproj"
	bold "Сборка ${CONFIG}…"
	set +e
	xcodebuild -project "$project" -scheme Waevue -configuration "$CONFIG" \
		-destination "$destination" -derivedDataPath "$DERIVED" "$@" build 2>&1 \
		| grep -E "error:|\*\* BUILD" | tail -40
	local status=${PIPESTATUS[0]}
	set -e
	[ "$status" = 0 ] || fail "Сборка не удалась"
}

simulator() {
	local runtime_id device_id app
	if [ -n "$RUNTIME" ]; then
		# Exactly "iOS 26.2" first, then the newest that starts with it ("26" → "iOS 26.2").
		runtime_id=$(runtimes | awk -F'\t' -v v="iOS $RUNTIME" '$2 == v {print $1; exit}')
		[ -n "$runtime_id" ] || runtime_id=$(runtimes | sort -t$'\t' -k2 -rV | awk -F'\t' -v v="iOS $RUNTIME" 'index($2, v) == 1 {print $1; exit}')
		[ -n "$runtime_id" ] || fail "Нет симулятора iOS $RUNTIME. Установите его: Xcode → Settings → Components"
	else
		runtime_id=$(choose "Версия iOS" "$(runtimes | sort -t$'\t' -k2 -rV)")
	fi
	if [ -n "$DEVICE" ]; then
		device_id=$(simulators "$runtime_id" | awk -F'\t' -v n="$DEVICE" '$1 == n || $2 == n || index($2, n" ") == 1 {print $1; exit}')
		if [ -z "$device_id" ]; then
			local type
			type=$(xcrun simctl list devicetypes -j | N="$DEVICE" json_rows '
import os
for t in d["devicetypes"]:
    if t["name"] == os.environ["N"]: print(t["identifier"])')
			[ -n "$type" ] || fail "Нет симулятора «${DEVICE}» для этой версии iOS"
			bold "Создаю симулятор ${DEVICE}…"
			device_id=$(xcrun simctl create "$DEVICE" "$type" "$runtime_id")
		fi
	else
		device_id=$(choose "Симулятор" "$(simulators "$runtime_id")")
	fi

	prepare
	# Signed locally by the project settings: an unsigned app gets no keychain in the simulator.
	[ "$BUILD" = 1 ] && build "id=$device_id"
	app="$DERIVED/Build/Products/$CONFIG-iphonesimulator/Waevue.app"
	[ -d "$app" ] || fail "Нет сборки $app. Запустите без --no-build"

	xcrun simctl boot "$device_id" 2>/dev/null || true
	open -a Simulator --args -CurrentDeviceUDID "$device_id"
	xcrun simctl bootstatus "$device_id" -b >/dev/null
	xcrun simctl terminate "$device_id" "$BUNDLE_ID" 2>/dev/null || true
	[ "$FRESH" = 1 ] && xcrun simctl uninstall "$device_id" "$BUNDLE_ID" 2>/dev/null || true
	bold "Установка…"
	xcrun simctl install "$device_id" "$app"
	if [ -n "$OPEN" ]; then xcrun simctl launch "$device_id" "$BUNDLE_ID" -open "$OPEN" >/dev/null
	else xcrun simctl launch "$device_id" "$BUNDLE_ID" >/dev/null; fi
	bold "Waevue запущен в симуляторе. VPN в симуляторе не работает: проверяйте его на iPhone."
	[ "$LOGS" = 1 ] && xcrun simctl spawn "$device_id" log stream --style compact --predicate "subsystem BEGINSWITH \"app.waevue\" OR process == \"Waevue\""
	return 0
}

device() {
	local device_id app team=$TEAM
	if [ -z "$team" ]; then
		team=$(sed -n 's/^DEVELOPMENT_TEAM *= *//p' "$IOS/Config/Local.xcconfig" "$IOS/Config/Waevue.xcconfig" 2>/dev/null | grep -v '^$' | head -1 || true)
	fi
	[ -n "$team" ] || fail "Укажите команду: --team ABCDE12345 или DEVELOPMENT_TEAM в ios/Config/Local.xcconfig (Xcode → Settings → Accounts)"

	local list
	list=$(devices)
	[ -n "$list" ] || fail "Нет подключённых устройств. Подключите iPhone кабелем, разблокируйте его и нажмите «Доверять». Включите «Режим разработчика» в Настройки → Конфиденциальность и безопасность."
	if [ -n "$DEVICE" ]; then
		device_id=$(printf '%s\n' "$list" | awk -F'\t' -v n="$DEVICE" '$1 == n || index($2, n" ·") == 1 {print $1; exit}')
		[ -n "$device_id" ] || fail "Устройство «${DEVICE}» не найдено. Список: scripts/ios.sh list"
	else
		device_id=$(choose "Устройство" "$list")
	fi

	prepare
	local derived=$DERIVED
	if [ "$NOVPN" = 1 ]; then
		# Bundle ids must be unique across Apple: a free team gets its own, so the real ids stay free.
		BUNDLE_ID="app.waevue.ios.$(printf '%s' "$team" | tr 'A-Z' 'a-z')"
		DERIVED="$NOVPN_DIR/DerivedData"
		bold "Сборка без VPN (${BUNDLE_ID})…"
		prepare_novpn
		[ "$BUILD" = 1 ] && build "generic/platform=iOS" DEVELOPMENT_TEAM="$team" APP_BUNDLE_ID="$BUNDLE_ID" -allowProvisioningUpdates
	else
		[ "$BUILD" = 1 ] && build "generic/platform=iOS" DEVELOPMENT_TEAM="$team" -allowProvisioningUpdates
	fi
	app="$DERIVED/Build/Products/$CONFIG-iphoneos/Waevue.app"
	DERIVED=$derived
	[ -d "$app" ] || fail "Нет сборки $app. Запустите без --no-build"

	[ "$FRESH" = 1 ] && xcrun devicectl device uninstall app --device "$device_id" "$BUNDLE_ID" >/dev/null 2>&1 || true
	bold "Установка на устройство…"
	xcrun devicectl device install app --device "$device_id" "$app" >/dev/null
	bold "Запуск…"
	if ! xcrun devicectl device process launch --terminate-existing --device "$device_id" "$BUNDLE_ID" >/dev/null 2>&1; then
		echo "Приложение установлено. Если iOS не дал запустить его, откройте Настройки → Основные → VPN и управление устройством и доверьте сертификату разработчика."
	fi
	bold "Готово."
	if [ "$LOGS" = 1 ]; then
		xcrun devicectl device process launch --console --terminate-existing --device "$device_id" "$BUNDLE_ID"
	fi
}

list() {
	bold "Версии iOS в симуляторе"
	runtimes | cut -f2 | sed 's/^/  /'
	bold "Симуляторы"
	runtimes | while IFS=$'\t' read -r id name; do
		simulators "$id" | cut -f2 | sed "s/^/  $name · /"
	done
	bold "Устройства"
	devices | cut -f2 | sed 's/^/  /' | grep . || echo "  нет подключённых"
}

case "$MODE" in
	sim|simulator) simulator ;;
	device|phone) device ;;
	list) list ;;
	*) sed -n '2,25p' "$0"; exit 1 ;;
esac
