#!/usr/bin/env bash
# A photo over bad Wi-Fi: 200 KB/s, 150 ms late each way, and once with the connection dead halfway.
#
# Usage: slow.sh BINARY
# Needs python3, iptables, and sudo for Tailscale-range loopback addresses.
set -u
HERE=$(realpath "$(dirname "$0")"); BIN=$(realpath "$1"); WORK=$(mktemp -d); FAILED=0
RULE=(OUTPUT -p tcp -s 100.64.0.2 -d 100.64.0.1 -j REJECT); BACK=(OUTPUT -p tcp -s 100.64.0.1 -d 100.64.0.2 --syn -j REJECT)
trap 'sudo iptables -D "${RULE[@]}"; sudo iptables -D "${BACK[@]}"; pkill -f "^$BIN daemon"; pkill -f slow_link.py; rm -rf "$WORK"' EXIT
for n in 1 2 3; do sudo ip addr add 100.64.0.$n/32 dev lo 2>/dev/null; done
# The devices can only reach each other through the bad network.
sudo iptables -I "${RULE[@]}"; sudo iptables -I "${BACK[@]}"
python3 "$HERE/slow_link.py" 100.64.0.3:9455 100.64.0.1:9455 200000 150 & LINK=$!
KEY=$(head -c 32 /dev/urandom | base64 | tr '+/' '-_' | tr -d '=')
check() { if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1: wanted '$3', got '$2'"; FAILED=1; fi; }
as() { local who=$1; shift; env -u WAYLAND_DISPLAY HOME="$WORK/$who" XDG_CONFIG_HOME= XDG_RUNTIME_DIR="$WORK/$who/run" "$@"; }
for who in laptop phone; do
  n=1; [ $who = phone ] && n=2
  mkdir -p "$WORK/$who/.config/buddyclip" "$WORK/$who/run"; chmod 700 "$WORK/$who/run"
  peers='[]'; [ $who = phone ] && peers='["100.64.0.3:9455"]'
  printf 'device_id = "%s-id"\ndevice_name = "%s"\nmaster_key = "%s"\nport = 9455\nbind_ip = "100.64.0.%s"\npeers = %s\nbluetooth = false\n' $who $who "$KEY" $n "$peers" > "$WORK/$who/.config/buddyclip/config.toml"
  as $who "$BIN" daemon > "$WORK/$who.log" 2>&1 &
done
for _ in $(seq 80); do as phone "$BIN" status | grep -q "Connected: laptop" && break; sleep 0.1; done

# Tenths of a second until $1 bytes have arrived whole, or "never". $2 runs meanwhile.
send() {
  head -c "$1" /dev/urandom > "$WORK/photo.bin"; rm -rf "$WORK/laptop/Downloads"
  local t=$(date +%s%N); as phone "$BIN" beam "$WORK/photo.bin" > /dev/null; [ -n "${2:-}" ] && $2 &
  for _ in $(seq 300); do cmp -s "$WORK/photo.bin" "$WORK/laptop/Downloads/photo.bin" && { echo $(( ($(date +%s%N) - t) / 100000000 )); return; }; sleep 0.1; done; echo never
}
quick() { [ "$1" != never ] && [ "$1" -le "$2" ] && echo yes || echo "no, $1 tenths"; }
die() { sleep 2.5; kill -USR1 $LINK; }

S=$(send 500000); echo "      0.5 MB took $S tenths"; check "a photo needs little more than the network does" "$(quick "$S" 40)" yes
head -c 1500000 /dev/urandom > "$WORK/big.bin"; as phone "$BIN" beam "$WORK/big.bin" > /dev/null; sleep 1.5
T=$(date +%s%N); as phone "$BIN" copy "still here" > /dev/null
for _ in $(seq 120); do [ "$(as laptop "$BIN" paste | tr -d '\0')" = "still here" ] && break; sleep 0.1; done
S=$(( ($(date +%s%N) - T) / 100000000 )); echo "      text took $S tenths behind a big file"; check "text doesn't wait for a big file" "$(quick "$S" 20)" yes
for _ in $(seq 150); do cmp -s "$WORK/big.bin" "$WORK/laptop/Downloads/big.bin" && break; sleep 0.1; done
S=$(send 1000000 die); echo "      1 MB took $S tenths with the network dead for 5 seconds"; check "it continues after the connection dies" "$(quick "$S" 170)" yes
exit $FAILED
