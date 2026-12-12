#!/usr/bin/env bash
# Update srv01's tv-proxy from the shared repository (the Pi's /opt/tv-proxy).
#
#   sudo bash deploy/update-srv01.sh            pull, test, install, restart
#   sudo bash deploy/update-srv01.sh --no-pull  install the checkout as it is
#
# srv01 runs the same code as the Pi with its own /etc/tv-proxy.env, database
# and provider. The checkout lives in /opt/tv-proxy-src (owned by twan, origin
# twan@raspberrypi:/opt/tv-proxy); app/ and the website (site/) are
# copied to /opt/tv-proxy.
set -euo pipefail
SRC=/opt/tv-proxy-src
DEST=/opt/tv-proxy
OWNER=twan
[ "$(id -u)" -eq 0 ] || { echo "run with sudo"; exit 1; }

if [ "${1:-}" != "--no-pull" ]; then
  sudo -u $OWNER git -C $SRC -c safe.directory=$SRC pull -q --ff-only \
    --upload-pack "git -c safe.directory=* upload-pack"
fi
COMMIT=$(git -C $SRC -c safe.directory=$SRC log -1 --format="%h %s")
echo "== $COMMIT"

echo "== tests"
T=$(mktemp -d); cp -r $SRC/app $SRC/site $SRC/tests $SRC/pytest.ini $T/
if [ -x $SRC/.venv-test/bin/python ]; then
  (cd $T && $SRC/.venv-test/bin/python -m pytest -p no:cacheprovider -p no:warnings 2>&1 | grep -E "passed|failed|error" | tail -1)
else
  echo "   (no test venv in $SRC/.venv-test; skipped)"
fi
rm -rf $T

echo "== install"
TS=$(date +%Y%m%d-%H%M%S)
cp -a $DEST/app $DEST/app.bak-$TS
sudo -u tvproxy $DEST/venv/bin/python -c "import sqlite3,os; p=os.environ.get('TVPROXY_DB_PATH','/var/lib/tv-proxy/mappings.db'); s=sqlite3.connect(p); d=sqlite3.connect(p+'.bak-$TS'); s.backup(d)"
rsync -a --delete --exclude __pycache__ --chown=root:tvproxy --chmod=D755,F644 $SRC/app/ $DEST/app/
rsync -a --delete --exclude tools --exclude README.md --chown=root:tvproxy --chmod=D755,F644 $SRC/site/ $DEST/site/
echo "$COMMIT" > $DEST/VERSION
if [ -e /dev/dri/renderD128 ] && ! cmp -s $SRC/deploy/srv01/tv-proxy-vaapi.conf /etc/systemd/system/tv-proxy.service.d/vaapi.conf; then
  # the GPU for the TV's combined split screen (app/compose.py); ffmpeg falls back to software without it
  install -D -m 644 $SRC/deploy/srv01/tv-proxy-vaapi.conf /etc/systemd/system/tv-proxy.service.d/vaapi.conf
  systemctl daemon-reload
  echo "   VAAPI drop-in installed (tv-proxy.service.d/vaapi.conf)"
fi
echo "   backup: $DEST/app.bak-$TS and mappings.db.bak-$TS"

if pgrep -u tvproxy -f "ffmpeg.*-i http" >/dev/null; then
  echo "== a recording is running: not restarting; run: systemctl restart tv-proxy-recorder tv-proxy"
  exit 0
fi
echo "== restart"
systemctl restart tv-proxy tv-proxy-recorder
sleep 4
systemctl is-active tv-proxy tv-proxy-recorder | paste -sd' '
PORT=$(sed -n 's/^TVPROXY_LISTEN_PORT=//p' /etc/tv-proxy.env); PORT=${PORT:-8081}
curl -s -o /dev/null -w "health %{http_code}\n" http://127.0.0.1:$PORT/health
