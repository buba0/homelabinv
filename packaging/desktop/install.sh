#!/bin/sh
# HomelabInv desktop, per-user install for Linux (SPEC-UPDATE 4.2). Run from the unpacked tar.gz:
#   ./install.sh
# Puts the app in ~/.local/share/homelabinv/app, a menu entry and ~/.local/bin/homelabinv.
# The app then updates itself in that folder. Run again to repair.
set -e
HERE="$(cd "$(dirname "$0")" && pwd -P)"
BASE="${XDG_DATA_HOME:-$HOME/.local/share}/homelabinv"
[ -x "$HERE/app/bin/HomelabInv" ] || { echo "run this from the unpacked homelabinv-desktop tar.gz" >&2; exit 2; }
mkdir -p "$BASE"
if [ "$HERE" != "$BASE" ]; then
  rm -rf "$BASE/app.install"
  cp -a "$HERE/app" "$BASE/app.install"
  rm -rf "$BASE/app"
  mv "$BASE/app.install" "$BASE/app"
fi
mkdir -p "$HOME/.local/share/applications" "$HOME/.local/bin"
ICON="$BASE/app/lib/HomelabInv.png"
# FIXES F-19: the icon set into the hicolor theme, so menus pick the sharpest size
if [ -d "$HERE/icons" ]; then
  for f in "$HERE"/icons/homelabinv-*.png; do
    s="${f##*-}"; s="${s%.png}"
    case "$s" in 16|24|32|48|64|128|256|512)
      mkdir -p "$HOME/.local/share/icons/hicolor/${s}x${s}/apps"
      cp "$f" "$HOME/.local/share/icons/hicolor/${s}x${s}/apps/homelabinv.png" ;;
    esac
  done
  ICON=homelabinv
  command -v gtk-update-icon-cache >/dev/null 2>&1 && gtk-update-icon-cache -q "$HOME/.local/share/icons/hicolor" 2>/dev/null || true
fi
cat > "$HOME/.local/share/applications/homelabinv.desktop" <<DESKTOP
[Desktop Entry]
Type=Application
Name=HomelabInv
Comment=Homelab inventory
Exec=$BASE/app/bin/HomelabInv
Icon=$ICON
Terminal=false
Categories=Utility;
DESKTOP
ln -sf "$BASE/app/bin/HomelabInv" "$HOME/.local/bin/homelabinv"
command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$HOME/.local/share/applications" || true
echo "Installed in $BASE. Start it from the menu or with: homelabinv"
