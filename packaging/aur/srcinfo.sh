#!/usr/bin/env bash
# Prints the .SRCINFO for a PKGBUILD, as `makepkg --printsrcinfo` would, without needing Arch.
# Usage: packaging/aur/srcinfo.sh path/to/PKGBUILD > .SRCINFO
set -euo pipefail
# shellcheck disable=SC1090
source "$1"
line() { printf '\t%s = %s\n' "$1" "$2"; }
many() { local key=$1; shift; local v; for v in "$@"; do line "$key" "$v"; done; }
printf 'pkgbase = %s\n' "$pkgname"
line pkgdesc "$pkgdesc"
line pkgver "$pkgver"
line pkgrel "$pkgrel"
line url "$url"
many arch "${arch[@]}"
many license "${license[@]}"
many depends "${depends[@]}"
many optdepends "${optdepends[@]}"
many provides "${provides[@]}"
many conflicts "${conflicts[@]}"
many noextract "${noextract[@]}"
many source "${source[@]}"
many sha256sums "${sha256sums[@]}"
printf '\npkgname = %s\n' "$pkgname"
