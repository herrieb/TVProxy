#!/usr/bin/env bash
# Install Berrie TV on a fresh Debian, Ubuntu or Raspberry Pi OS machine.
#
#   git clone https://github.com/herrieb/TVProxy.git && cd TVProxy
#   sudo bash deploy/install.sh
#
# It installs the server in /opt/tv-proxy (user tvproxy, data in /var/lib/tv-proxy),
# starts it on port 8081 and prints the address of the first-run page (/setup)
# with the one-time setup code. Run it again to update: the data and
# /etc/tv-proxy.env are kept.
#
#   TVPROXY_PORT=8081       the port (default 8081)
#   TVPROXY_LOCAL_ONLY=1    listen on 127.0.0.1 only (behind nginx or a Cloudflare Tunnel)
set -euo pipefail
[ "$(id -u)" -eq 0 ] || { echo "Run it with sudo: sudo bash deploy/install.sh"; exit 1; }
SRC=$(cd "$(dirname "$0")/.." && pwd)
DEST=/opt/tv-proxy
DATA=/var/lib/tv-proxy
ENV=/etc/tv-proxy.env
PORT=${TVPROXY_PORT:-8081}
HOST=0.0.0.0; [ "${TVPROXY_LOCAL_ONLY:-0}" = 1 ] && HOST=127.0.0.1

echo "== packages"
apt-get update -qq
DEBIAN_FRONTEND=noninteractive apt-get install -y -qq python3 python3-venv ffmpeg rsync curl tzdata >/dev/null
python3 -c 'import sys; sys.exit(sys.version_info < (3, 10))' || { echo "Python 3.10 or newer is needed"; exit 1; }

echo "== user and folders"
id tvproxy >/dev/null 2>&1 || useradd --system --home-dir "$DATA" --shell /usr/sbin/nologin tvproxy
install -d -o tvproxy -g tvproxy -m 750 "$DATA"
install -d -o tvproxy -g tvproxy -m 755 "$DEST"

echo "== the server"
rsync -a --delete --exclude __pycache__ "$SRC/app/" "$DEST/app/"
install -m 644 "$SRC/requirements.txt" "$DEST/requirements.txt"
[ -x "$DEST/venv/bin/python" ] || python3 -m venv "$DEST/venv"
"$DEST/venv/bin/pip" install -q --upgrade pip
"$DEST/venv/bin/pip" install -q -r "$DEST/requirements.txt"
chown -R tvproxy:tvproxy "$DEST"

if [ ! -f "$ENV" ]; then
  echo "== $ENV"
  cat > "$ENV" <<CONF
# Berrie TV server settings (read by the tv-proxy services).
TVPROXY_LISTEN_HOST=$HOST
TVPROXY_LISTEN_PORT=$PORT
TVPROXY_DB_PATH=$DATA/mappings.db
CONF
  chown root:tvproxy "$ENV"; chmod 640 "$ENV"
fi

echo "== services"
install -m 644 "$SRC/deploy/tv-proxy.service" /etc/systemd/system/tv-proxy.service
install -m 644 "$SRC/deploy/tv-proxy-recorder.service" /etc/systemd/system/tv-proxy-recorder.service
systemctl daemon-reload
systemctl enable -q tv-proxy tv-proxy-recorder
systemctl restart tv-proxy tv-proxy-recorder

PORT=$(sed -n 's/^TVPROXY_LISTEN_PORT=//p' "$ENV"); PORT=${PORT:-8081}
for _ in $(seq 30); do curl -fs "http://127.0.0.1:$PORT/health" >/dev/null && break; sleep 1; done
curl -fs "http://127.0.0.1:$PORT/health" >/dev/null || { echo "The server did not start: journalctl -u tv-proxy -n 50"; exit 1; }

IP=$(hostname -I 2>/dev/null | awk '{print $1}')
echo
echo "Berrie TV is running."
if [ -f "$DATA/setup-code.txt" ]; then
  echo "  Open      http://${IP:-this-machine}:$PORT/setup"
  echo "  Code      $(cat "$DATA/setup-code.txt")"
else
  echo "  Admin     http://${IP:-this-machine}:$PORT/admin/"
fi
