#!/usr/bin/env bash
# The released Rust BuddyClip 0.1.4 against the Blood build, on a Tailscale-range address.
#
# Usage: old_version.sh BLOOD_BINARY DIR_WITH_OLD_BINARY
# Needs sudo once, to put a Tailscale-range address on the loopback interface. The keys below
# are fixed test values.
set -u
NEW=$(realpath "$1"); cd "$2" || exit 2; IP=100.64.0.1
sudo ip addr add $IP/32 dev lo 2>/dev/null
K=$(python3 -c "import base64;print(base64.urlsafe_b64encode(bytes(range(32))).decode().rstrip('='))")
W=$(python3 -c "import base64;print(base64.urlsafe_b64encode(bytes(range(1,33))).decode().rstrip('='))")
printf 'device_id = "old-pc"\ndevice_name = "Old PC"\nmaster_key = "%s"\nport = 9455\nbind_ip = "%s"\n' "$K" "$IP" > c.toml
export XDG_RUNTIME_DIR=$PWD; unset DISPLAY WAYLAND_DISPLAY
./buddyclip --config c.toml daemon > daemon.log 2>&1 & D=$!
for i in $(seq 50); do ./buddyclip --config c.toml status >/dev/null 2>&1 && break; sleep 0.1; done
./buddyclip --config c.toml copy "copied on the old PC"
echo "-- Blood calls the old version"; "$NEW" call $IP:9455 "$K" "ciao from Blood, perché no"; echo "exit $?"
echo "-- wrong key"; "$NEW" call $IP:9455 "$W" "x"; echo "exit $?"
echo "-- what the old version received"; ./buddyclip --config c.toml history
kill $D; wait $D 2>/dev/null
