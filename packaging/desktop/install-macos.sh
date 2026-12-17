#!/bin/sh
# HomelabInv desktop, per-user install for macOS (SPEC-UPDATE 4.2). From the unpacked zip:
#   ./install-macos.sh
# Puts HomelabInv.app in ~/Applications/HomelabInv/, where it can update itself.
set -e
HERE="$(cd "$(dirname "$0")" && pwd -P)"
BASE="$HOME/Applications/HomelabInv"
[ -d "$HERE/HomelabInv.app" ] || { echo "run this from the unpacked homelabinv-desktop zip" >&2; exit 2; }
mkdir -p "$BASE"
rm -rf "$BASE/HomelabInv.app.install"
cp -R "$HERE/HomelabInv.app" "$BASE/HomelabInv.app.install"
rm -rf "$BASE/HomelabInv.app"
mv "$BASE/HomelabInv.app.install" "$BASE/HomelabInv.app"
xattr -dr com.apple.quarantine "$BASE/HomelabInv.app" 2>/dev/null || true
echo "Installed in $BASE. Open HomelabInv from there (or drag it to the Dock)."
