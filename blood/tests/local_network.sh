#!/usr/bin/env bash
# Two devices with real networks of their own: a bad Tailscale link, and a Wi-Fi that comes and goes.
#
# Usage: local_network.sh BINARY
# Needs python3, iproute2, iptables, nftables, and sudo for network namespaces.
set -u
BIN=$(realpath "$1"); WORK=$(mktemp -d); FAILED=0; ME=$(id -un)
clean() { pkill -f "^$BIN daemon"; for w in laptop phone; do sudo ip netns del bc-$w 2>/dev/null; done; }
trap 'clean; rm -rf "$WORK"' EXIT
clean
KEY=$(head -c 32 /dev/urandom | base64 | tr '+/' '-_' | tr -d '=')
check() { if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1: wanted '$3', got '$2'"; FAILED=1; fi; }
net() { sudo ip netns exec bc-$1 "${@:2}"; }
as() { local w=$1; shift; net $w sudo -u "$ME" env -u WAYLAND_DISPLAY HOME="$WORK/$w" XDG_CONFIG_HOME= XDG_RUNTIME_DIR="$WORK/$w/run" "$@"; }
until_is() { for _ in $(seq "${3:-60}"); do [ "$(eval "$1" 2>/dev/null)" = "$2" ] && break; sleep 0.1; done; eval "$1" 2>/dev/null; }
way() { as $1 "$BIN" status | grep -oE "local network|Tailscale\)" | tr -d ')'; }
start() { as $1 "$BIN" daemon >> "$WORK/$1.log" 2>&1 & }

for w in laptop phone; do sudo ip netns add bc-$w; net $w ip link set lo up; done
for l in wifi tail; do
  sudo ip link add $l netns bc-laptop type veth peer name $l netns bc-phone
  for w in laptop phone; do net $w ip link set $l up; done
done
net laptop ip addr add 192.168.50.1/24 dev wifi; net phone ip addr add 192.168.50.2/24 dev wifi
net laptop ip addr add 100.64.0.1/24 dev tail;   net phone ip addr add 100.64.0.2/24 dev tail
# The computer's firewall lets nobody in from the Wi-Fi.
net laptop iptables -A INPUT -i wifi -m conntrack --ctstate NEW -j DROP
net phone nft 'add table ip slow; add chain ip slow out { type filter hook output priority 0; }'
# Drops what the phone sends above this many KB/s. 0 lets everything through.
at_most() { net phone nft flush chain ip slow out; [ "$2" = 0 ] || net phone nft add rule ip slow out oifname "$1" limit rate over "$2" kbytes/second burst 20 kbytes drop; }
for w in laptop phone; do
  mkdir -p "$WORK/$w/.config/buddyclip" "$WORK/$w/run"; chmod 700 "$WORK/$w/run"
  peers='[]'; [ $w = phone ] && peers='["100.64.0.1:9455"]'
  printf 'device_id = "%s-id"\ndevice_name = "%s"\nmaster_key = "%s"\nport = 9455\npeers = %s\nbluetooth = false\n' $w $w "$KEY" "$peers" > "$WORK/$w/.config/buddyclip/config.toml"
  start $w
done
# Tenths of a second until a file of $1 bytes has arrived whole, or "never". $2 runs meanwhile.
send() {
  head -c "$1" /dev/urandom > "$WORK/photo.bin"; rm -rf "$WORK/laptop/Downloads"
  local t=$(date +%s%N); as phone "$BIN" beam "$WORK/photo.bin" > /dev/null; [ -n "${2:-}" ] && $2
  for _ in $(seq 300); do cmp -s "$WORK/photo.bin" "$WORK/laptop/Downloads/photo.bin" && { echo $(( ($(date +%s%N) - t) / 100000000 )); return; }; sleep 0.05; done; echo never
}
quick() { [ "$1" != never ] && [ "$1" -le "$2" ] && echo yes || echo "no, $1 tenths"; }

check "they meet over Tailscale and move to the Wi-Fi, past the firewall" "$(until_is 'way phone' 'local network')" "local network"
check "the computer agrees" "$(way laptop)" "local network"
# Measured on a real phone: Tailscale loses most of what it sends.
at_most tail 20
S=$(send 1000000); echo "      1 MB took $S tenths while Tailscale barely works"; check "a bad Tailscale link doesn't matter" "$(quick "$S" 8)" yes
# Slow enough to be cut off halfway.
at_most wifi 4000
wifi_off() { until_is '[ "$(stat -c %s "$WORK/laptop/Downloads/photo.bin" 2>/dev/null)" ] && echo late' late 2 > "$WORK/late"; net phone ip link set wifi down; net phone ip addr flush dev wifi; }
S=$(send 15000000 wifi_off); echo "      15 MB took $S tenths with the Wi-Fi gone halfway"; check "the Wi-Fi went before it had arrived" "$(cat "$WORK/late")" ""
check "it continues over Tailscale" "$(quick "$S" 120)" yes
check "both use Tailscale now" "$(until_is 'echo $(way phone) $(way laptop)' 'Tailscale Tailscale' 100)" "Tailscale Tailscale"
as laptop "$BIN" copy "still here" > /dev/null
check "text arrives over Tailscale" "$(until_is 'as phone "$BIN" paste | tr -d "\0"' 'still here')" "still here"
at_most wifi 0; net phone ip addr add 192.168.50.77/24 dev wifi; net phone ip link set wifi up
check "back on the Wi-Fi with another address" "$(until_is 'way phone' 'local network' 120)" "local network"
pkill -f "^$BIN daemon"; sleep 0.5
for w in laptop phone; do net $w ip link set tail down; net $w ip addr flush dev tail; done
start laptop; start phone
check "after a restart it works without Tailscale" "$(until_is 'way phone' 'local network' 120)" "local network"
for w in laptop phone; do n=1; [ $w = phone ] && n=2; net $w ip addr add 100.64.0.$n/24 dev tail; net $w ip link set tail up; done
behind() { net phone ss -Htn state established | grep -c "100.64.0.1:9455"; }
check "Tailscale comes back behind the Wi-Fi" "$(until_is behind 1 150)" 1
check "which is still used first" "$(way phone)" "local network"

# Someone else on the same Wi-Fi, without the key.
net laptop ip addr add 192.168.50.3/24 dev wifi
cat > "$WORK/stranger.py" <<'P'
import os, socket, sys, time
def call():
    s = socket.create_connection(("192.168.50.77", 9455), 2, ("192.168.50.3", 0)); s.settimeout(3); return s
s = call(); s.sendall(os.urandom(4000))
try: print("answer" if s.recv(100) else "hung up", flush=True)
except ConnectionResetError: print("hung up", flush=True)
except TimeoutError: print("no reaction", flush=True)
end = time.time() + float(sys.argv[1]); held = []
while time.time() < end:
    try: held.append(call())
    except OSError: pass
    held = held[-200:]; time.sleep(0.005)
P
net laptop python3 "$WORK/stranger.py" 12 > "$WORK/answer" & sleep 1
check "a stranger is hung up on" "$(cat "$WORK/answer")" "hung up"
pkill -f "^$BIN daemon"; sleep 0.5; start laptop; start phone
check "devices still find each other while a stranger keeps calling" "$(until_is 'way phone' 'local network' 90)" "local network"
as phone "$BIN" copy "past the stranger" > /dev/null
check "and talk" "$(until_is 'as laptop "$BIN" paste | tr -d "\0"' 'past the stranger')" "past the stranger"
[ $FAILED = 0 ] || tail -n 12 "$WORK"/*.log
exit $FAILED
