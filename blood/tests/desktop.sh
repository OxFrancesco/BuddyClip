#!/usr/bin/env bash
# The whole Linux app on a real but invisible Wayland desktop: clipboard both ways, privacy,
# files, and a beam with screenshots.
#
# Usage: desktop.sh BINARY OUTPUT_DIR
# Needs sway, grim, wl-clipboard, ffmpeg, and sudo once for two Tailscale-range loopback addresses.
set -u
HERE=$(realpath "$(dirname "$0")"); BIN=$(realpath "$1"); mkdir -p "$2"; OUT=$(realpath "$2"); WORK=$(mktemp -d); FAILED=0
trap 'pkill -f "^$BIN daemon"; pkill -f "$WORK/sway.conf"; pkill -f "wl-paste --watch $BIN"; rm -rf "$WORK"' EXIT
for n in 1 2; do sudo ip addr add 100.64.0.$n/32 dev lo 2>/dev/null; done
KEY=$(head -c 32 /dev/urandom | base64 | tr '+/' '-_' | tr -d '=')
check() { if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1: wanted '$3', got '$2'"; FAILED=1; fi; }
until_is() { for _ in $(seq 40); do [ "$(eval "$1" 2>/dev/null)" = "$2" ] && break; sleep 0.1; done; eval "$1" 2>/dev/null; }
as() { local who=$1; shift; env HOME="$WORK/$who" XDG_CONFIG_HOME= XDG_RUNTIME_DIR="$WORK/$who/run" "$@"; }
for who in laptop other; do
  n=1; [ $who = other ] && n=2
  mkdir -p "$WORK/$who/.config/buddyclip" "$WORK/$who/run"; chmod 700 "$WORK/$who/run"
  peers='[]'; [ $who = other ] && peers='["100.64.0.1:9455"]'
  printf 'device_id = "%s-id"\ndevice_name = "%s"\nmaster_key = "%s"\nport = 9455\nbind_ip = "100.64.0.%s"\npeers = %s\nnotifications = false\n' $who $who "$KEY" $n "$peers" > "$WORK/$who/.config/buddyclip/config.toml"
done

printf 'output HEADLESS-1 resolution 3024x1964 scale 2\noutput * bg #111214 solid_color\ndefault_border none\n' > "$WORK/sway.conf"
as laptop WLR_BACKENDS=headless WLR_LIBINPUT_NO_DEVICES=1 WLR_RENDERER=pixman sway -c "$WORK/sway.conf" > "$WORK/sway.log" 2>&1 &
for _ in $(seq 50); do W=$(basename "$(ls "$WORK"/laptop/run/wayland-? 2>/dev/null | head -1)" 2>/dev/null); [ -n "$W" ] && break; sleep 0.1; done
desk() { as laptop WAYLAND_DISPLAY="$W" "$@"; }
desk "$BIN" daemon > "$OUT/laptop.log" 2>&1 & SHELL_PID=$!
as other "$BIN" daemon > "$OUT/other.log" 2>&1 &
check "devices connect" "$(until_is 'as other "$BIN" status | grep -c "Connected: laptop"' 1)" 1
sleep 1.6

desk wl-copy "copied on the laptop"
check "a copy reaches the other device" "$(until_is 'as other "$BIN" paste' 'copied on the laptop')" "copied on the laptop"
as other "$BIN" copy "è arrivato" > /dev/null
check "and one comes back to the clipboard" "$(until_is 'desk wl-paste -n' 'è arrivato')" "è arrivato"
desk sh -c 'printf hunter2 | wl-copy --type x-kde-passwordManagerHint'; sleep 0.6
check "a password is never shared" "$(as other "$BIN" paste)" "è arrivato"
printf 'conti di casa' > "$WORK/conti è.pdf"
as other "$BIN" beam "$WORK/conti è.pdf" > /dev/null
check "a beamed file lands in Downloads" "$(until_is 'cat "$WORK/laptop/Downloads/conti è.pdf"' 'conti di casa')" "conti di casa"
sleep 3

"$BIN" phone 100.64.0.1:9455 "$KEY" > "$OUT/phone.log" 2>&1 & PHONE=$!
for i in $(seq -w 0 27); do desk grim -s 0.5 "$OUT/beam-$i.png"; sleep 0.03; done
wait $PHONE; check "the beam lands" "$(cat "$OUT/phone.log")" "landed"
check "and is on the clipboard as a picture" "$(desk wl-paste --list-types | head -1)" "image/png"
sleep 3
cp "$HERE/photo.jpg" "$WORK/photo.jpg"
desk wl-copy "something else"; sleep 0.6
as other "$BIN" beam "$WORK/photo.jpg" > /dev/null
check "a JPEG photo is offered as PNG" "$(until_is 'desk wl-paste --list-types | head -1' image/png)" image/png
check "and it is a real one" "$(desk wl-paste --type image/png | head -c 8 | tail -c 7 | tr -d '\r\n\032')" PNG
check "and doesn't bounce back" "$(as other "$BIN" history | grep -c "^laptop: Image")" 0
# While a big photo turns into PNG, something private is copied.
ffmpeg -v error -y -f lavfi -i "testsrc2=size=2048x1536,noise=alls=40" -frames:v 1 -q:v 3 "$WORK/big.jpg"
desk wl-copy "before"; sleep 0.6
as other "$BIN" beam "$WORK/big.jpg" > /dev/null; until_is 'desk wl-paste --list-types | grep -c "^image/"' 1 > /dev/null
desk sh -c 'printf hunter2 | wl-copy --type x-kde-passwordManagerHint'; sleep 3
check "a photo doesn't replace a password copied after it" "$(desk wl-paste --list-types | head -1)" x-kde-passwordManagerHint
as other "$BIN" beam "$WORK/big.jpg" > /dev/null
check "a big photo becomes PNG" "$(until_is 'desk wl-paste --list-types | head -1' image/png)" image/png
sleep 2.5; check "nothing we wrote is sent back" "$(as other "$BIN" history | grep -c "^laptop: Image")" 0
check "no helper is left behind" "$(pgrep -fc "$BIN convert"; ps -o stat= --ppid "$(pgrep -P $SHELL_PID)" | grep -c Z)" "0
0"
LAPTOP=$(pgrep -P $SHELL_PID)
grep -E "VmHWM|VmRSS" "/proc/$LAPTOP/status"
kill -TERM "$LAPTOP"; wait $SHELL_PID; check "it stops cleanly" "$?" 0
check "and leaves no clipboard watcher behind" "$(pgrep -fc "wl-paste --watch $BIN")" 0
exit $FAILED
