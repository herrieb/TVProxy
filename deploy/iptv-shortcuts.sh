# ---- tvproxy ("Berrie TV") shortcuts ----------------------------------------------------------
export TVPROXY_HOME=${TVPROXY_HOME:-/home/twan/tvproxy-work}
export TVPROXY_PI=${TVPROXY_PI:-twan@raspberrypi}

iptv-help() {
  cat <<'HELP'
tvproxy (Berrie TV) - the shortcuts
  iptv-deploy                 build and deploy everything (server, TV, Android, desktop)
  iptv-deploy-server          only the server to the Pi
  iptv-deploy-tv              only the webOS app to the LG TV
  iptv-deploy-android         only the Android APK (published on the Pi)
  iptv-deploy-desktop         only the Windows and Ubuntu packages
  iptv-deploy-publish         publish what is already built (no builds)
  iptv-deploy-reboot          deploy the server and reboot the Pi afterwards
  iptv-deploy-help            the options of the deploy script itself

  iptv-build-webos            build the webOS package (dist/*.ipk)
  iptv-build-android          build the Android APK (release)
  iptv-build-desktop          build the desktop .deb and .exe
  iptv-test                   the tests of the server, webOS, Android and desktop
  iptv-status                 what is running where (versions, the Pi, the TV)
  iptv-log                    follow the log of the server on the Pi
  iptv-rec                    follow the log of the recorder on the Pi
  iptv-bump                   raise the versions of the three apps
  iptv-commit                 commit the version bumps ("build: <versions>")

The Pi password: $TVPROXY_SUDO, else it is found in ~/.bash_history, else it is asked.
HELP
}

iptv-deploy() { ( cd "$TVPROXY_HOME" && ./deploy/deploy-all.sh "$@" ); }
iptv-deploy-server() { iptv-deploy --server "$@"; }
iptv-deploy-tv() { iptv-deploy --tv "$@"; }
iptv-deploy-android() { iptv-deploy --android "$@"; }
iptv-deploy-desktop() { iptv-deploy --desktop "$@"; }
iptv-deploy-publish() { iptv-deploy --publish "$@"; }
iptv-deploy-reboot() { iptv-deploy --server --reboot "$@"; }
iptv-deploy-help() { ( cd "$TVPROXY_HOME" && ./deploy/deploy-all.sh --help ); }

iptv-build-webos() { ( cd "$TVPROXY_HOME/webos" && npm run package ); }
iptv-build-android() { ( cd "$TVPROXY_HOME/android" && ./gradlew --no-daemon assembleRelease ); }
iptv-build-desktop() { ( cd "$TVPROXY_HOME/desktop" && ./gradlew --no-daemon packageDeb ); }

iptv-test() {
  ( cd "$TVPROXY_HOME" && python3 -m pytest -q -p no:warnings | tail -2 ) \
  && ( cd "$TVPROXY_HOME/webos" && npm test 2>&1 | grep -E "^ℹ (tests|pass|fail)" ) \
  && ( cd "$TVPROXY_HOME/android" && ./gradlew -q testDebugUnitTest && echo "the Android tests are green" ) \
  && ( cd "$TVPROXY_HOME/desktop" && ./gradlew -q test && echo "the desktop tests are green" )
}

iptv-status() {
  ( cd "$TVPROXY_HOME" && echo "the repo:  $(git log -1 --format='%h %s')" && git status --short | head -5 )
  echo "the webOS:   $(grep -oP '"version":\s*"\K[^"]+' "$TVPROXY_HOME/webos/app/appinfo.json")"
  echo "the Android: $(grep -oP 'versionName\s*=\s*"\K[^"]+' "$TVPROXY_HOME/android/app/build.gradle.kts") (code $(grep -oP 'versionCode\s*=\s*\K\d+' "$TVPROXY_HOME/android/app/build.gradle.kts"))"
  echo "the desktop: $(grep -oP '^version\s*=\s*"\K[^"]+' "$TVPROXY_HOME/desktop/build.gradle.kts")"
  ssh -o ConnectTimeout=10 "$TVPROXY_PI" "git -c safe.directory=/opt/tv-proxy -C /opt/tv-proxy log -1 --format='the Pi:     %h %s'" 2>/dev/null
  ssh -o ConnectTimeout=10 "$TVPROXY_PI" "curl -s -m 8 http://127.0.0.1:8080/health" 2>/dev/null | sed 's/^/the health:  /'
  echo
}

iptv-log() { ssh "$TVPROXY_PI" "journalctl -u tv-proxy -f --no-pager"; }
iptv-rec() { ssh "$TVPROXY_PI" "journalctl -u tv-proxy-recorder -f --no-pager"; }

iptv-bump() {
  # raise the versions of the three apps (the deploy script does this too, before it builds)
  ( cd "$TVPROXY_HOME" || return 1
    code=$(( $(grep -oP 'versionCode\s*=\s*\K\d+' android/app/build.gradle.kts | head -1) + 1 ))
    name="$(date +%Y.%m).$code"
    sed -i "s/versionCode = [0-9]*/versionCode = $code/; s/versionName = \"[^\"]*\"/versionName = \"$name\"/" android/app/build.gradle.kts
    sed -i "s/^version = \"[^\"]*\"/version = \"$name\"/" desktop/build.gradle.kts
    w=$(grep -oP '"version":\s*"\K[^"]+' webos/app/appinfo.json | head -1)
    nw=$(echo "$w" | awk -F. '{printf "%s.%s.%d", $1, $2, $3+1}')
    python3 - "$nw" <<'PYEOF'
import json, pathlib, re, sys
v = sys.argv[1]
p = pathlib.Path("webos/app/appinfo.json"); d = json.loads(p.read_text()); d["version"] = v
p.write_text(json.dumps(d, indent=4) + "\n")
a = pathlib.Path("webos/app/js/app.js"); a.write_text(re.sub(r"var VERSION = '[^']+';", "var VERSION = '%s';" % v, a.read_text()))
PYEOF
    echo "the versions are now: webOS $nw, Android $name (code $code), desktop $name"
  )
}
iptv-commit() { ( cd "$TVPROXY_HOME" && git add -A && git commit -m "build: $(grep -oP 'versionName\s*=\s*"\K[^"]+' android/app/build.gradle.kts) (webOS $(grep -oP '"version":\s*"\K[^"]+' webos/app/appinfo.json))" && git log -1 --oneline ); }

# the same with underscores
iptv_deploy() { iptv-deploy "$@"; }
iptv_deploy_server() { iptv-deploy-server "$@"; }
iptv_deploy_tv() { iptv-deploy-tv "$@"; }
iptv_deploy_android() { iptv-deploy-android "$@"; }
iptv_deploy_desktop() { iptv-deploy-desktop "$@"; }
iptv_help() { iptv-help; }
iptv_status() { iptv-status; }
iptv_test() { iptv-test; }
