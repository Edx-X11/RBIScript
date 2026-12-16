#!/bin/sh
# RBIScript installer for Linux and macOS.
#   curl -fsSL https://script.etworks.xyz/install.sh | sh
# Installs the latest rbis.jar and the rbis launcher into ~/.rbis/bin, checking every download against the release's
# SHA256SUMS. Set RBIS_INSTALL to use another folder. Re-run any time to update.
set -eu

REPO="Edx-X11/RBIScript"
DEST="${RBIS_INSTALL:-$HOME/.rbis/bin}"
BASE="${RBIS_DOWNLOAD_BASE:-https://github.com/$REPO/releases/latest/download}"

say() { printf '\033[38;2;231;163;173m%s\033[0m\n' "$*"; }
fail() { printf '\033[38;2;236;122;152m%s\033[0m\n' "$*" >&2; exit 1; }

command -v curl >/dev/null 2>&1 || fail "This installer needs curl."
if command -v sha256sum >/dev/null 2>&1; then SHA="sha256sum"
elif command -v shasum >/dev/null 2>&1; then SHA="shasum -a 256"
else fail "This installer needs sha256sum or shasum."; fi

say "RBIScript  ·  installing into $DEST"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT INT TERM

fetch() {  # fetch NAME: download from the release and check it against SHA256SUMS
  curl -fsSL "$BASE/$1" -o "$TMP/$1"
  want=$(grep "  $1\$" "$TMP/SHA256SUMS" | cut -d' ' -f1)
  [ -n "$want" ] || fail "$1 isn't listed in SHA256SUMS. Nothing was installed."
  got=$($SHA "$TMP/$1" | cut -d' ' -f1)
  [ "$want" = "$got" ] || fail "Checksum mismatch for $1: the download was damaged or changed. Nothing was installed."
}

curl -fsSL "$BASE/SHA256SUMS" -o "$TMP/SHA256SUMS"
fetch rbis.jar
fetch rbis

mkdir -p "$DEST"
mv -f "$TMP/rbis.jar" "$DEST/rbis.jar"
mv -f "$TMP/rbis" "$DEST/rbis"
chmod +x "$DEST/rbis"
say "Installed rbis. Checksums OK."

if ! command -v java >/dev/null 2>&1; then
  echo "Next: install Java 21 or newer (Arch: sudo pacman -S jre21-openjdk; others: https://adoptium.net/)"
fi
case ":$PATH:" in
  *":$DEST:"*) echo "Run: rbis" ;;
  *) echo "Add rbis to your PATH (then open a new terminal):"
     echo "  echo 'export PATH=\"$DEST:\$PATH\"' >> ~/.bashrc   # or ~/.zshrc"
     echo "Or run it directly: $DEST/rbis" ;;
esac
