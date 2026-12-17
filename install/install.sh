#!/usr/bin/env bash
# HomelabInv: build the desktop app from source and install it for this user (Linux, macOS).
# No prebuilt release needed. One line:
#   gh api -H "Accept: application/vnd.github.raw" /repos/buba0/homelabinv/contents/install/install.sh | bash
# (public repo: curl -fsSL https://raw.githubusercontent.com/buba0/homelabinv/main/install/install.sh | bash)
# Needs git and curl. JDK 21 is downloaded (Eclipse Temurin) if none is found. Options via env:
#   HOMELABINV_REF=<branch|tag>   (default main)    HOMELABINV_REPO=<owner/repo>
set -euo pipefail

REPO="${HOMELABINV_REPO:-buba0/homelabinv}"
REF="${HOMELABINV_REF:-main}"
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/homelabinv"

say() { printf '\033[1m==> %s\033[0m\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }
have() { command -v "$1" >/dev/null 2>&1; }

case "$(uname -s)" in
  Linux) OS=linux ;;
  Darwin) OS=mac ;;
  *) die "this installer is for Linux and macOS; on Windows use install.ps1" ;;
esac
case "$(uname -m)" in
  x86_64 | amd64) ARCH=x64 ;;
  arm64 | aarch64) ARCH=aarch64 ;;
  *) die "unsupported CPU: $(uname -m)" ;;
esac
have git || die "git is needed (Linux: sudo apt install git; macOS: xcode-select --install)"
have curl || die "curl is needed"

WORK="$(mktemp -d "${TMPDIR:-/tmp}/homelabinv-build.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT

# ---- JDK 21 with jpackage -------------------------------------------------------------
jdk_ok() { [ -x "$1/bin/jpackage" ] && "$1/bin/java" -version 2>&1 | grep -q 'version "21'; }
JDK=""
for c in "${JAVA_HOME:-}" "$CACHE/jdk-21"; do
  if [ -n "$c" ] && jdk_ok "$c"; then JDK="$c"; break; fi
done
if [ -z "$JDK" ]; then
  say "Downloading JDK 21 (Eclipse Temurin, $OS/$ARCH) into $CACHE/jdk-21"
  mkdir -p "$CACHE"
  curl -fsSL "https://api.adoptium.net/v3/binary/latest/21/ga/$OS/$ARCH/jdk/hotspot/normal/eclipse" \
    -o "$WORK/jdk.tar.gz"
  rm -rf "$CACHE/jdk-21.tmp" && mkdir -p "$CACHE/jdk-21.tmp"
  tar -xzf "$WORK/jdk.tar.gz" -C "$CACHE/jdk-21.tmp" --strip-components 1
  rm -rf "$CACHE/jdk-21"
  if [ "$OS" = mac ]; then
    mv "$CACHE/jdk-21.tmp/Contents/Home" "$CACHE/jdk-21" && rm -rf "$CACHE/jdk-21.tmp"
  else
    mv "$CACHE/jdk-21.tmp" "$CACHE/jdk-21"
  fi
  JDK="$CACHE/jdk-21"
  jdk_ok "$JDK" || die "the downloaded JDK doesn't work"
fi
export JAVA_HOME="$JDK" PATH="$JDK/bin:$PATH"

# ---- source ---------------------------------------------------------------------------
say "Getting the source ($REPO @ $REF)"
if have gh && gh auth status >/dev/null 2>&1; then
  gh repo clone "$REPO" "$WORK/src" -- --depth 1 --branch "$REF" -q
else
  git clone -q --depth 1 --branch "$REF" "https://github.com/$REPO.git" "$WORK/src" \
    || die "can't clone $REPO (private repo: run 'gh auth login' first)"
fi
cd "$WORK/src"
VERSION="$(sed -n 's/^## \[\{0,1\}v\{0,1\}\([0-9][0-9.]*\).*/\1/p' CHANGELOG.md | head -1)"
[ -n "$VERSION" ] || VERSION=1.0.0

# ---- build and install ----------------------------------------------------------------
say "Building HomelabInv $VERSION (a few minutes the first time)"
chmod +x gradlew
./gradlew --no-daemon -q :desktop:desktopArchive -PappVersion="$VERSION"
# absolute: the zip is unpacked from inside $WORK/pkg
ARCHIVE="$(ls "$PWD"/desktop/build/dist/homelabinv-desktop-* | head -1)"
[ -f "$ARCHIVE" ] || die "the build made no archive"
mkdir -p "$WORK/pkg"
case "$ARCHIVE" in
  *.tar.gz) tar -xzf "$ARCHIVE" -C "$WORK/pkg" ;;
  *.zip) (cd "$WORK/pkg" && unzip -q "$ARCHIVE") ;;
esac
say "Installing"
if [ "$OS" = mac ]; then sh "$WORK/pkg/install-macos.sh"; else sh "$WORK/pkg/install.sh"; fi
say "Done. HomelabInv $VERSION is installed."
