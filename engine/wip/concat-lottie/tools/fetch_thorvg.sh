#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-or-later
# Downloads ThorVG v1.1.4 (MIT) and checks it, into $1 (default
# ./third_party/thorvg-1.1.4). Point THORVG_DIR at the result.
set -eu
DEST="${1:-third_party/thorvg-1.1.4}"
URL="https://github.com/thorvg/thorvg/archive/refs/tags/v1.1.4.tar.gz"
SHA256="efd8162187992d2ab33851a6da1668f05e2b5e725b307b344d2c1bdff44d7b0d"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
curl -fsSL "$URL" -o "$TMP/thorvg.tar.gz"
echo "$SHA256  $TMP/thorvg.tar.gz" | sha256sum -c -
mkdir -p "$DEST"
tar xzf "$TMP/thorvg.tar.gz" -C "$DEST" --strip-components=1
echo "ThorVG 1.1.4 in $DEST"
