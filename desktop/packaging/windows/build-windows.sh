#!/bin/bash
# Builds TVProxy-Setup-<version>.exe on Linux (no Windows needed):
#  1. TVProxy.jar with the Windows parts of Compose (gradle windowsJar)
#  2. a Java runtime for Windows: jlink with the jmods of the Windows JDK of the
#     SAME version as the JDK that runs jlink (Temurin 17.0.21.1+2)
#  3. the native launcher TVProxy.exe = jpackage's Windows launcher (from that JDK)
#     with app\TVProxy.cfg, the same layout jpackage makes on Windows
#  4. mpv for Windows (zhongfly/mpv-winbuild, pinned, size checked) in app\mpv
#  5. the installer with NSIS (makensis)
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
TOOLS=${TOOLS:-$HOME/Android/desktop-tools}
WINJDK=$(ls -d "$TOOLS"/jdk-17.0.21.1+2 2>/dev/null || true)
export JAVA_HOME=${JAVA_HOME:-$HOME/Android/jdk17}
VERSION=$(sed -nE 's/^version = "([^"]+)"/\1/p' "$ROOT/build.gradle.kts")
OUT="$ROOT/build/windows"
IMG="$OUT/image"
MPV_URL=https://github.com/zhongfly/mpv-winbuild/releases/download/2026-11-14-649001d4e2/mpv-x86_64-20261114-git-649001d4e2.7z
MPV_SIZE=33966106
[ -d "$WINJDK/jmods" ] || { echo "Windows JDK (Temurin 17.0.21.1+2) missing in $TOOLS"; exit 1; }

echo "== jar"
(cd "$ROOT" && nice -n 15 ./gradlew --no-daemon -q windowsJar ${GRADLE_ARGS:-})

echo "== runtime (jlink with the Windows jmods)"
rm -rf "$IMG"; mkdir -p "$IMG/app"
"$JAVA_HOME/bin/jlink" --module-path "$WINJDK/jmods" \
  --add-modules java.base,java.desktop,java.datatransfer,java.instrument,java.logging,java.management,java.naming,java.net.http,java.prefs,java.sql,java.xml,jdk.accessibility,jdk.crypto.ec,jdk.crypto.cryptoki,jdk.unsupported,jdk.zipfs,jdk.localedata \
  --include-locales=en,nl,tr --strip-debug --no-header-files --no-man-pages --compress=2 \
  --output "$IMG/runtime"
[ -f "$IMG/runtime/bin/javaw.exe" ] || { echo "jlink did not make a Windows runtime"; exit 1; }

echo "== launcher"
T=$(mktemp -d)
(cd "$T" && 7z x -y -bd "$WINJDK/jmods/jdk.jpackage.jmod" "classes/jdk/jpackage/internal/resources/jpackageapplauncherw.exe" >/dev/null)
cp "$T/classes/jdk/jpackage/internal/resources/jpackageapplauncherw.exe" "$IMG/TVProxy.exe"
rm -rf "$T"
cp "$OUT/TVProxy.jar" "$IMG/app/TVProxy.jar"
cp "$HERE/tvproxy.ico" "$IMG/tvproxy.ico"
printf '[Application]\r\napp.classpath=$APPDIR\\TVProxy.jar\r\napp.mainclass=uk.berrie.tv.desktop.MainKt\r\n\r\n[JavaOptions]\r\njava-options=-Djpackage.app-version=%s\r\njava-options=-Xmx768m\r\njava-options=-Dsun.java2d.uiScale.enabled=true\r\njava-options=-Dtvproxy.mpv=$APPDIR\\mpv\\mpv.exe\r\n' "$VERSION" > "$IMG/app/TVProxy.cfg"

echo "== mpv"
A="$TOOLS/mpv-win.7z"
if [ ! -f "$A" ] || [ "$(stat -c %s "$A")" != "$MPV_SIZE" ]; then curl -sSL -o "$A" "$MPV_URL"; fi
[ "$(stat -c %s "$A")" = "$MPV_SIZE" ] || { echo "mpv archive has the wrong size"; exit 1; }
mkdir -p "$IMG/app/mpv" && (cd "$IMG/app/mpv" && 7z x -y -bd "$A" >/dev/null)
[ -f "$IMG/app/mpv/mpv.exe" ] || { echo "mpv.exe missing"; exit 1; }
rm -rf "$IMG/app/mpv/installer" "$IMG/app/mpv/doc" 2>/dev/null || true

echo "== installer"
mkdir -p "$ROOT/build/release"
makensis -V2 -DVERSION="$VERSION" -DIMAGE="$IMG" -DOUTFILE="$ROOT/build/release/TVProxy-Setup-$VERSION.exe" "$HERE/installer.nsi"
ls -la "$ROOT/build/release/TVProxy-Setup-$VERSION.exe"
