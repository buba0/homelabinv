#!/usr/bin/env bash
# Builds HomelabInv.app (Apple Silicon) on any OS, without jpackage: the desktop jar plus a
# Temurin macOS JRE and a small launcher. For local test builds while GitHub release builds are
# paused; the release workflow's jpackage builds stay the real thing.
#
#   packaging/desktop/mac-local-bundle.sh <homelabinv-desktop.jar> <OpenJDK21U-jre_aarch64_mac_*.tar.gz> <out-dir> [version]
#
# The app is not signed: on the Mac, right-click → Open the first time, or run
#   xattr -dr com.apple.quarantine HomelabInv.app
set -euo pipefail
jar=$1 jre=$2 out=$3 version=${4:-0.0.0-dev}
app="$out/HomelabInv.app"
rm -rf "$app"
mkdir -p "$app/Contents/MacOS" "$app/Contents/app" "$app/Contents/runtime"
tar -xzf "$jre" -C "$app/Contents/runtime" --strip-components=1
cp "$jar" "$app/Contents/app/homelabinv-desktop.jar"
# the app icon (FIXES F-18a), drawn by the app itself; needs a local java
mkdir -p "$app/Contents/Resources"
icons=$(mktemp -d)
java -cp "$jar" dev.homelabinv.desktop.ui.AppIcon "$icons"
cp "$icons/homelabinv.icns" "$app/Contents/Resources/HomelabInv.icns"
rm -rf "$icons"
cat > "$app/Contents/MacOS/HomelabInv" <<'SH'
#!/bin/sh
here="$(cd "$(dirname "$0")/.." && pwd)"
exec "$here/runtime/Contents/Home/bin/java" \
  -Xmx512m -Dfile.encoding=UTF-8 \
  -Dapple.laf.useScreenMenuBar=true -Dapple.awt.application.name=HomelabInv \
  -Xdock:name=HomelabInv \
  -jar "$here/app/homelabinv-desktop.jar" "$@"
SH
chmod 755 "$app/Contents/MacOS/HomelabInv"
cat > "$app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleName</key><string>HomelabInv</string>
  <key>CFBundleDisplayName</key><string>HomelabInv</string>
  <key>CFBundleIdentifier</key><string>dev.homelabinv.desktop</string>
  <key>CFBundleExecutable</key><string>HomelabInv</string>
  <key>CFBundleIconFile</key><string>HomelabInv</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>${version%%[-+]*}</string>
  <key>CFBundleVersion</key><string>${version}</string>
  <key>LSMinimumSystemVersion</key><string>11.0</string>
  <key>LSArchitecturePriority</key><array><string>arm64</string></array>
  <key>NSHighResolutionCapable</key><true/>
</dict>
</plist>
PLIST
(cd "$out" && rm -f "HomelabInv-$version-macos-aarch64.zip" && zip -qry "HomelabInv-$version-macos-aarch64.zip" HomelabInv.app)
echo "$out/HomelabInv-$version-macos-aarch64.zip"
