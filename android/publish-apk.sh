#!/bin/bash
# Publish a built APK for the in-app updater (GET /api/app/v1/app/latest).
#   android/publish-apk.sh <apk> <ssh-host> [notes]
# Copies the APK to TVPROXY_APP_DIR (/var/lib/tv-proxy/app) on the host and
# writes latest.json with version, code and SHA-256 read from the APK.
set -euo pipefail
APK=$1; HOST=$2; NOTES=${3:-}
AAPT=$(ls -d "${ANDROID_HOME:-$HOME/Android/sdk}"/build-tools/*/ | sort -V | tail -1)aapt2
badging=$("$AAPT" dump badging "$APK" | head -1)
CODE=$(sed -E "s/.*versionCode='([0-9]+)'.*/\1/" <<<"$badging")
VERSION=$(sed -E "s/.*versionName='([^']+)'.*/\1/" <<<"$badging")
FILE="tvproxy-$VERSION.apk"
SHA=$(sha256sum "$APK" | cut -d' ' -f1)
python3 - "$VERSION" "$CODE" "$FILE" "$SHA" "$NOTES" > /tmp/latest.json.$$ <<'PY'
import json, sys
v, code, f, sha, notes = sys.argv[1:]
print(json.dumps({"version": v, "code": int(code), "file": f, "sha256": sha, "min_code": 1, "notes": notes}, indent=1))
PY
scp -q "$APK" "$HOST:/tmp/$FILE"; scp -q /tmp/latest.json.$$ "$HOST:/tmp/latest.json"; rm -f /tmp/latest.json.$$
ssh -t "$HOST" "sudo install -d -o tvproxy -g tvproxy -m 755 /var/lib/tv-proxy/app && \
  sudo install -o tvproxy -g tvproxy -m 644 /tmp/$FILE /var/lib/tv-proxy/app/$FILE && \
  sudo install -o tvproxy -g tvproxy -m 644 /tmp/latest.json /var/lib/tv-proxy/app/latest.json && rm -f /tmp/$FILE /tmp/latest.json"
echo "published $FILE (code $CODE) on $HOST"
