#!/usr/bin/env bash
# Deploy everything to the Pi and the TV (deploy/deploy-all.sh).
#
#   ./deploy/deploy-all.sh                # everything: the server, webOS on the TV, Android, desktop
#   ./deploy/deploy-all.sh --server       # only the server (the Pi)
#   ./deploy/deploy-all.sh --tv           # only the webOS app (the LG TV)
#   ./deploy/deploy-all.sh --android      # only the Android APK
#   ./deploy/deploy-all.sh --desktop      # only the Windows and Ubuntu packages
#   ./deploy/deploy-all.sh --publish      # only publish what is already built (no builds, no version bump)
#   ./deploy/deploy-all.sh --no-server    # everything but the server
#   ./deploy/deploy-all.sh --reboot      # everything and reboot the Pi at the end
#   ./deploy/deploy-all.sh --reboot-anyway   # reboot the Pi even while a recording is running
#
# The Pi's sudo password: $TVPROXY_SUDO, else it is taken from your own ~/.bash_history
# (the sudo -S lines), else the script asks for it.
#
# It never reboots the TV (the LG has no shell; the app is installed and launched
# instead). The server is only restarted when nothing is recording or playing (the
# LG does not reconnect by itself). --reboot reboots the Pi at the end (skipped
# while a recording runs, unless --reboot-anyway).
set -uo pipefail
cd "$(dirname "$0")/.."
ROOT=$PWD
PI=${TVPROXY_PI:-twan@raspberrypi}
BRANCH=${TVPROXY_BRANCH:-feature/media-relay-autorecord}
APP_DIR=/var/lib/tv-proxy/app
DESKTOP_DIR=/var/lib/tv-proxy/app/desktop
export JAVA_HOME=${JAVA_HOME:-$HOME/Android/jdk17}
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/sdk}

DO_SERVER=1; DO_TV=1; DO_ANDROID=1; DO_DESKTOP=1; BUILD=1; BUMP=1; REBOOT=0; REBOOT_ANYWAY=0
for arg in "$@"; do
  case "$arg" in
    --server) DO_TV=0; DO_ANDROID=0; DO_DESKTOP=0 ;;
    --tv) DO_SERVER=0; DO_ANDROID=0; DO_DESKTOP=0 ;;
    --android) DO_SERVER=0; DO_TV=0; DO_DESKTOP=0 ;;
    --desktop) DO_SERVER=0; DO_TV=0; DO_ANDROID=0 ;;
    --publish) BUILD=0; BUMP=0 ;;
    --no-server) DO_SERVER=0 ;;
    --no-tv) DO_TV=0 ;;
    --no-android) DO_ANDROID=0 ;;
    --no-desktop) DO_DESKTOP=0 ;;
    --no-bump) BUMP=0 ;;
    --reboot|--reboot-pi) REBOOT=1 ;;
    --reboot-anyway) REBOOT=1; REBOOT_ANYWAY=1 ;;
    --help|-h)
      sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'
      exit 0 ;;
    *) echo "unknown option: $arg (try --help)"; exit 2 ;;
  esac
done

say() { printf "\n\033[1m== %s\033[0m\n" "$*"; }
ok()  { printf "   \033[32mok\033[0m  %s\n" "$*"; }
bad() { printf "   \033[31mFAILED\033[0m  %s\n" "$*"; }

# ---- the Pi password -------------------------------------------------------------------------
PW=""
pw_works() { ssh -o ConnectTimeout=15 "$PI" "printf '%s\n' '$1' | sudo -S -p '' -k true" >/dev/null 2>&1; }
if [ -n "${TVPROXY_SUDO:-}" ]; then
  PW=$TVPROXY_SUDO
elif [ -r "$HOME/.bash_history" ]; then
  # the password is in the user's own history (the sudo -S lines); try them from the back
  for cand in $(grep -oE "echo ['\"][^'\"[:space:]]+['\"] *\| *sudo" "$HOME/.bash_history" 2>/dev/null \
                  | tail -12 | sed -E "s/^echo ['\"]//; s/['\"] *\| *sudo$//" | tac); do
    if pw_works "$cand"; then PW=$cand; break; fi
  done
fi
if [ -z "$PW" ]; then
  printf "the Pi's sudo password: "; read -r -s PW; echo
  pw_works "$PW" || { echo "that password does not work"; exit 1; }
fi
ssh_pi() { ssh -o ConnectTimeout=20 -o BatchMode=yes "$PI" "printf '%s\n' '$PW' | sudo -S -p '' -k sh -c '$1'"; }

# ---- what is running on the Pi (a recording must not be interrupted) -------------------------
RECORDING=0
if ssh -o ConnectTimeout=20 "$PI" "pgrep -u tvproxy -f 'ffmpeg.*-i http' >/dev/null && echo yes || echo no" 2>/dev/null | grep -q yes; then
  RECORDING=1
fi

# ---- the versions ----------------------------------------------------------------------------
ANDROID_CODE=$(grep -oP 'versionCode\s*=\s*\K\d+' android/app/build.gradle.kts | head -1)
ANDROID_NAME=$(grep -oP 'versionName\s*=\s*"\K[^"]+' android/app/build.gradle.kts | head -1)
DESKTOP_NAME=$(grep -oP '^version\s*=\s*"\K[^"]+' desktop/build.gradle.kts | head -1)
WEBOS_NAME=$(grep -oP '"version":\s*"\K[^"]+' webos/app/appinfo.json | head -1)
if [ "$BUMP" = 1 ]; then
  NEW_CODE=$((ANDROID_CODE + 1))
  NEW_ANDROID="$(date +%Y.%m).$NEW_CODE"
  NEW_DESKTOP="$NEW_ANDROID"
  NEW_WEBOS=$(echo "$WEBOS_NAME" | awk -F. '{printf "%s.%s.%d", $1, $2, $3+1}')
else
  NEW_CODE=$ANDROID_CODE; NEW_ANDROID=$ANDROID_NAME; NEW_DESKTOP=$DESKTOP_NAME; NEW_WEBOS=$WEBOS_NAME
fi
say "the versions"
echo "   server   $(git log -1 --format='%h %s')"
echo "   webOS    $WEBOS_NAME -> $NEW_WEBOS"
echo "   Android  $ANDROID_NAME -> $NEW_ANDROID (code $NEW_CODE)"
echo "   desktop  $DESKTOP_NAME -> $NEW_DESKTOP"
[ "$RECORDING" = 1 ] && echo "   \033[33mA recording is running on the Pi: the server is deployed but NOT restarted.\033[0m"

# ---- the server ------------------------------------------------------------------------------
if [ "$DO_SERVER" = 1 ]; then
  say "the server on the Pi"
  B=$(mktemp -d)/d.bundle
  git bundle create "$B" "$BRANCH" >/dev/null 2>&1 || { bad "the bundle"; }
  scp -q "$B" "$PI:/tmp/deploy.bundle" && ok "the bundle is on the Pi" || bad "the upload"
  G="git -c safe.directory=/opt/tv-proxy -C /opt/tv-proxy"
  # the .git and the checkout can have different owners: fetch as the owner of .git (it writes
  # FETCH_HEAD), merge as the owner of the files (it writes them)
  GIT_OWNER=$(ssh -o ConnectTimeout=15 "$PI" "stat -c %U /opt/tv-proxy/.git" 2>/dev/null)
  TREE_OWNER=$(ssh -o ConnectTimeout=15 "$PI" "stat -c %U /opt/tv-proxy" 2>/dev/null)
  GIT_OWNER=${GIT_OWNER:-git}; TREE_OWNER=${TREE_OWNER:-tvproxy}
  # the Pi's checkout is a deployment: put away the local changes (a file that was edited by
  # hand there) so the merge can go through
  ssh_pi "sudo -u $TREE_OWNER $G checkout -- . >/dev/null 2>&1 || true"
  ssh_pi "sudo -u $GIT_OWNER $G fetch -q /tmp/deploy.bundle $BRANCH && sudo -u $TREE_OWNER $G merge -q --ff-only FETCH_HEAD && $G log --oneline -1" \
    && ok "the Pi is at $(git log -1 --format='%h')" || bad "the merge"
  if [ "$RECORDING" = 1 ]; then
    echo "   skipped: a recording is running (the server keeps the old code until the next restart)"
  else
    # the recorder is a service of its own: it has to know the new code too (a radio recording)
    ssh_pi "systemctl restart tv-proxy tv-proxy-media tv-proxy-recorder" && sleep 18
    H=$(ssh -o ConnectTimeout=20 "$PI" "curl -s -m 15 http://127.0.0.1:8080/health" 2>/dev/null)
    [ "$H" = "OK" ] && ok "the server is up (health OK)" || bad "the health check: $H"
  fi
  ssh_pi "rm -f /tmp/deploy.bundle"
fi

# ---- the webOS app on the TV ------------------------------------------------------------------
if [ "$DO_TV" = 1 ]; then
  say "the webOS app on the TV"
  if [ "$BUMP" = 1 ]; then
    python3 - "$NEW_WEBOS" <<'PY'
import json, pathlib, re, sys
v = sys.argv[1]
p = pathlib.Path("webos/app/appinfo.json"); d = json.loads(p.read_text()); d["version"] = v
p.write_text(json.dumps(d, indent=4) + "\n")
a = pathlib.Path("webos/app/js/app.js"); s = a.read_text()
a.write_text(re.sub(r"var VERSION = '[^']+';", "var VERSION = '%s';" % v, s))
print("   the webOS version is now", v)
PY
  fi
  if [ "$BUILD" = 1 ]; then
    (cd webos && npm run package) >/tmp/deploy-webos.log 2>&1 && ok "the package is built" || bad "the build (see /tmp/deploy-webos.log)"
  fi
  (cd webos && npm run install-tv) >/tmp/deploy-webos.log 2>&1 && ok "installed on the TV" || {
    bad "the install (the TV is off, or the developer mode expired - see /tmp/deploy-webos.log)"
    (cd webos && npm run launch-tv) >>/tmp/deploy-webos.log 2>&1 || true
  }
  (cd webos && npm run launch-tv) >/tmp/deploy-webos.log 2>&1 && ok "launched" || bad "the launch"
fi

# ---- the Android APK --------------------------------------------------------------------------
if [ "$DO_ANDROID" = 1 ]; then
  say "the Android app"
  if [ "$BUMP" = 1 ]; then
    sed -i "s/versionCode = [0-9]*/versionCode = $NEW_CODE/; s/versionName = \"[^\"]*\"/versionName = \"$NEW_ANDROID\"/" \
      android/app/build.gradle.kts
  fi
  if [ "$BUILD" = 1 ]; then
    (cd android && ./gradlew --no-daemon -q assembleRelease) >/tmp/deploy-android.log 2>&1 \
      && ok "the APK is built" || bad "the build (see /tmp/deploy-android.log)"
  fi
  APK=android/app/build/outputs/apk/release/app-release.apk
  if [ -f "$APK" ]; then
    VER=$(grep -oP 'versionName\s*=\s*"\K[^"]+' android/app/build.gradle.kts | head -1)
    CODE=$(grep -oP 'versionCode\s*=\s*\K\d+' android/app/build.gradle.kts | head -1)
    SHA=$(sha256sum "$APK" | cut -d' ' -f1)
    DIG=$(cd android && ANDROID_HOME=$ANDROID_HOME PATH=$JAVA_HOME/bin:$PATH \
      "$(ls -d $ANDROID_HOME/build-tools/*/ | sort -V | tail -1)apksigner" verify --print-certs \
      app/build/outputs/apk/release/app-release.apk 2>/dev/null | grep -i 'sha-256 digest' | head -1 | awk '{print $NF}')
    [ "$DIG" = "d424fa0b52970c872fed452541a93e4de12d9fed3aa212f0cfcd321a371d70b6" ] \
      && ok "the signing digest is the same (the devices accept the update)" \
      || bad "the signing digest changed: $DIG (the devices will refuse the update)"
    mkdir -p "$HOME/Android/releases"
    cp "$APK" "$HOME/Android/releases/tvproxy-$VER.apk"
    cat > /tmp/latest-android.json <<JSON
{
 "version": "$VER",
 "code": $CODE,
 "file": "tvproxy-$VER.apk",
 "sha256": "$SHA",
 "min_code": 1,
 "notes": "See the handover."
}
JSON
    scp -q "$HOME/Android/releases/tvproxy-$VER.apk" "$PI:/tmp/tvproxy-$VER.apk" && \
    scp -q /tmp/latest-android.json "$PI:/tmp/latest.json" && \
    ssh_pi "install -o tvproxy -g tvproxy -m 644 /tmp/tvproxy-$VER.apk $APP_DIR/tvproxy-$VER.apk && install -o tvproxy -g tvproxy -m 644 /tmp/latest.json $APP_DIR/latest.json && rm -f /tmp/tvproxy-$VER.apk /tmp/latest.json" \
      && ok "published on the Pi ($VER)" || bad "the publish"
    D=$(curl -s -m 120 -L https://tv.berrie.uk/dl | sha256sum | cut -d' ' -f1)
    [ "$D" = "$SHA" ] && ok "the download on tv.berrie.uk matches" || bad "the download is $D, expected $SHA"
  else
    bad "no APK (the build failed?)"
  fi
fi

# ---- the desktop -----------------------------------------------------------------------------
if [ "$DO_DESKTOP" = 1 ]; then
  say "the desktop app (Windows and Ubuntu)"
  if [ "$BUMP" = 1 ]; then
    sed -i "s/^version = \"[^\"]*\"/version = \"$NEW_DESKTOP\"/" desktop/build.gradle.kts
  fi
  if [ "$BUILD" = 1 ]; then
    (cd desktop && ./gradlew --no-daemon -q packageDeb \
      && bash packaging/finish-deb.sh "build/compose/binaries/main/deb/tvproxy_${NEW_DESKTOP}-1_amd64.deb" \
         "build/release/tvproxy_${NEW_DESKTOP}_amd64.deb" \
      && bash packaging/windows/build-windows.sh) >/tmp/deploy-desktop.log 2>&1 \
      && ok "the packages are built" || bad "the build (see /tmp/deploy-desktop.log)"
  fi
  DEB=desktop/build/release/tvproxy_${NEW_DESKTOP}_amd64.deb
  EXE=desktop/build/release/TVProxy-Setup-${NEW_DESKTOP}.exe
  if [ -f "$DEB" ] && [ -f "$EXE" ]; then
    (cd desktop && bash packaging/publish.sh "$PI" "See the handover.") >/tmp/deploy-desktop.log 2>&1
    ssh_pi "install -d -o tvproxy -g tvproxy $DESKTOP_DIR && cd /tmp && install -o tvproxy -g tvproxy -m 644 TVProxy-Setup-$NEW_DESKTOP.exe latest-linux.json latest-windows.json tvproxy_${NEW_DESKTOP}_amd64.deb $DESKTOP_DIR/ && rm -f TVProxy-Setup-$NEW_DESKTOP.exe latest-linux.json latest-windows.json tvproxy_${NEW_DESKTOP}_amd64.deb" \
      && ok "published on the Pi ($NEW_DESKTOP)" || bad "the publish (see /tmp/deploy-desktop.log)"
  else
    bad "no desktop packages (the build failed?)"
  fi
fi

if [ "$REBOOT" = 1 ]; then
  say "rebooting the Pi"
  if [ "$RECORDING" = 1 ] && [ "$REBOOT_ANYWAY" = 0 ]; then
    echo "   skipped: a recording is running (use --reboot-anyway to do it anyway)"
  else
    # the ssh connection drops when the Pi goes down: that is the success, not a failure
    ssh_pi "shutdown -r now" >/dev/null 2>&1
    echo "   the Pi reboots; it is back in a minute or two"
    BACK=0
    for i in $(seq 1 30); do
      sleep 10
      if ssh -o ConnectTimeout=5 -o BatchMode=yes "$PI" "true" 2>/dev/null; then
        echo "   the Pi is back (after $((i * 10)) s)"
        BACK=1
        break
      fi
    done
    [ "$BACK" = 1 ] || bad "the Pi did not come back"
  fi
fi

say "done"
git status --short | head -5
echo "   commit the version bumps afterwards: git commit -am 'build: <versions>'"
