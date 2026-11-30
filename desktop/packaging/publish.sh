#!/bin/bash
# Publishes the desktop builds on a server (download page behind the login and
# the in-app updater):  packaging/publish.sh <ssh-host> [notes]
# Copies build/release/TVProxy-Setup-<v>.exe and tvproxy_<v>_amd64.deb to
# /var/lib/tv-proxy/app/desktop and writes latest-windows.json / latest-linux.json.
set -euo pipefail
HOST=$1; NOTES=${2:-}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
VERSION=$(sed -nE 's/^version = "([^"]+)"/\1/p' "$ROOT/build.gradle.kts")
T=$(mktemp -d)
for pair in "windows:TVProxy-Setup-$VERSION.exe" "linux:tvproxy_${VERSION}_amd64.deb"; do
  platform=${pair%%:*}; file=${pair#*:}
  f="$ROOT/build/release/$file"
  [ -f "$f" ] || { echo "skip $platform: $file not built"; continue; }
  sha=$(sha256sum "$f" | cut -d' ' -f1)
  python3 -c 'import json,sys; print(json.dumps({"version": sys.argv[1], "file": sys.argv[2], "sha256": sys.argv[3], "notes": sys.argv[4]}, indent=1))' \
    "$VERSION" "$file" "$sha" "$NOTES" > "$T/latest-$platform.json"
  cp "$f" "$T/"
done
ls "$T"/*.json >/dev/null 2>&1 || { echo "nothing to publish"; exit 1; }
scp -q "$T"/* "$HOST:/tmp/"
files=$(cd "$T" && ls | tr '\n' ' ')
echo "on $HOST, as root: install -d -o tvproxy -g tvproxy /var/lib/tv-proxy/app/desktop && cd /tmp && install -o tvproxy -g tvproxy -m 644 $files /var/lib/tv-proxy/app/desktop/ && rm -f $files"
rm -rf "$T"
