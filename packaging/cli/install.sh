#!/bin/sh
# Installs the HomelabInv CLI in the self-updating jar layout (SPEC-UPDATE 5.1):
#   <base>/inv, update-guard.sh, current.txt, lib/homelabinv-cli-<version>.jar
# Personal:  ./install.sh                     -> ~/.local/share/homelabinv-cli, ~/.local/bin/inv
# Agent:     sudo ./install.sh --system       -> /opt/homelabinv owned by the homelabinv user
# Run it again to repair. Needs Java 21.
set -e
HERE="$(cd "$(dirname "$0")" && pwd -P)"
JAR="$(ls "$HERE"/homelabinv-cli-*.jar 2>/dev/null | head -n 1)"
[ -n "$JAR" ] || { echo "no homelabinv-cli-<version>.jar next to install.sh" >&2; exit 2; }
if [ "$1" = "--system" ]; then
  BASE=/opt/homelabinv
  id homelabinv >/dev/null 2>&1 || useradd --system --groups plugdev --home "$BASE" --shell /usr/sbin/nologin homelabinv
else
  BASE="${HLINV_CLI_HOME:-$HOME/.local/share/homelabinv-cli}"
fi
mkdir -p "$BASE/lib"
cp "$JAR" "$BASE/lib/"
cp "$HERE/inv" "$HERE/update-guard.sh" "$BASE/"
[ -f "$HERE/inv.cmd" ] && cp "$HERE/inv.cmd" "$HERE/update-guard.cmd" "$BASE/" 2>/dev/null || true
chmod 755 "$BASE/inv" "$BASE/update-guard.sh"
basename "$JAR" > "$BASE/current.txt"
if [ "$1" = "--system" ]; then
  chown -R homelabinv: "$BASE"
  echo "Installed in $BASE (owner homelabinv). Agent unit: see agent/homelabinv-agent.service"
else
  mkdir -p "$HOME/.local/bin"
  ln -sf "$BASE/inv" "$HOME/.local/bin/inv"
  echo "Installed in $BASE; 'inv' is in ~/.local/bin"
fi
