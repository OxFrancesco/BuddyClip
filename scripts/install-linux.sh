#!/usr/bin/env bash
# Builds BuddyClip for this computer and installs it. Needs Blood: https://github.com/anomalyco/blood
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v blood >/dev/null || export PATH="$HOME/.blood/bin:$PATH"

mkdir -p "$HOME/.local/bin"
cd "$ROOT_DIR/blood"
blood build linux -o "$HOME/.local/bin/buddyclip"
echo "==> Installed $HOME/.local/bin/buddyclip"
echo "Now run: buddyclip pair"
