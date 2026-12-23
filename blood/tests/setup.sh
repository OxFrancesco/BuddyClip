#!/usr/bin/env bash
# A first run on a new computer: `buddyclip pair` makes a key, starts the service and shows the code.
#
# Usage: setup.sh BINARY
# Needs sudo once for a Tailscale-range loopback address. systemctl is a stand-in that starts what the unit says.
set -u
WORK=$(mktemp -d); FAILED=0; mkdir -p "$WORK/my bin" "$WORK/home/run" "$WORK/tools"; chmod 700 "$WORK/home/run"
cp "$1" "$WORK/my bin/buddyclip"; BIN="$WORK/my bin/buddyclip"
trap 'pkill -f "^$BIN daemon"; rm -rf "$WORK"' EXIT
check() { if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1: wanted '$3', got '$2'"; FAILED=1; fi; }
run() { env -u WAYLAND_DISPLAY HOME="$WORK/home" XDG_CONFIG_HOME= XDG_RUNTIME_DIR="$WORK/home/run" PATH="$WORK/tools:$PATH" WORK="$WORK" "$BIN" "$@"; }
cat > "$WORK/tools/systemctl" <<'SH'
#!/usr/bin/env bash
echo "$*" >> "$WORK/systemctl.log"
if [ "$2" = restart ]; then
  eval "set -- $(sed -n 's/^ExecStart=//p' "$HOME/.config/systemd/user/buddyclip.service")"
  setsid "$@" > "$WORK/daemon.log" 2>&1 &
  sleep 0.5
fi
SH
chmod +x "$WORK/tools/systemctl"; CONF="$WORK/home/.config/buddyclip/config.toml"

sudo ip addr del 100.64.0.1/32 dev lo 2>/dev/null; sudo ip addr del 100.64.0.2/32 dev lo 2>/dev/null
check "without Tailscale it says so" "$(run pair 2>&1)" "buddyclip: Tailscale is off. Turn it on, then try again."
check "and leaves nothing behind" "$(ls -A "$WORK/home/.config" 2>/dev/null)" ""
sudo ip addr add 100.64.0.1/32 dev lo
run pair > "$WORK/first.txt" 2>&1; check "the first pair works" "$?" 0
check "it shows a code" "$(grep -c '^buddyclip://pair' "$WORK/first.txt")" 1
check "only this user can read the key" "$(stat -c %a "$CONF")" 600
check "systemd is asked in order" "$(cut -d' ' -f2 "$WORK/systemctl.log" | paste -sd' ')" "daemon-reload enable restart"
check "the service answers, from a folder with a space" "$(run status | grep -c '^Listening on 100.64.0.1:9455')" 1
command -v systemd-analyze >/dev/null && check "systemd accepts the unit" "$(systemd-analyze --user verify "$WORK/home/.config/systemd/user/buddyclip.service" 2>&1 | grep -c buddyclip)" 0
before=$(sha256sum < "$CONF"); run pair > "$WORK/second.txt" 2>&1
check "a second pair keeps the key" "$(sha256sum < "$CONF")" "$before"
check "and shows the same code" "$(grep '^buddyclip://' "$WORK/second.txt")" "$(grep '^buddyclip://' "$WORK/first.txt")"
check "and doesn't restart anything" "$(wc -l < "$WORK/systemctl.log")" 3
exit $FAILED
