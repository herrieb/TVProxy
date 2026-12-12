#!/usr/bin/env bash
# Pulls the Pi's nightly database backups to srv01 (05:15 Amsterdam time, systemd user timer
# berrie-pull-backups.timer; the Pi makes them at 04:30, app/backup.py). Keeps 30 days in ~/backups/berrie-pi/,
# checks the newest (gzip -t, then PRAGMA integrity_check on a temporary copy) and logs to
# ~/.local/state/berrie/backup.log. Needs twan in the Pi's tvproxy group (see HANDOVER).
set -u
STATE_DIR="${BERRIE_STATE_DIR:-$HOME/.local/state/berrie}"
DEST="${BERRIE_BACKUP_DEST:-$HOME/backups/berrie-pi}"
SRC="${BERRIE_BACKUP_SRC:-twan@raspberrypi:/var/lib/tv-proxy/backups/}"
KEEP_DAYS="${BERRIE_BACKUP_DAYS:-30}"
LOG="$STATE_DIR/backup.log"
mkdir -p "$STATE_DIR" "$DEST"
chmod 700 "$DEST"
log() { echo "$(date '+%F %T %Z') $*" >> "$LOG"; }
exec 9>"$STATE_DIR/backup.lock"
flock -n 9 || exit 0

# no --delete: the Pi keeps 7, srv01 keeps 30 days
if ! err=$(rsync -q -rt --chmod=F600 --timeout=120 -e 'ssh -o BatchMode=yes -o ConnectTimeout=10' \
           --include='mappings-*.db.gz' --include='config-*.tar.gz' --include='last.json' --exclude='*' \
           "$SRC" "$DEST/" 2>&1); then
  log "FAIL rsync: $(echo "$err" | tail -2 | tr '\n' ' ')"
  exit 1
fi
find "$DEST" -maxdepth 1 \( -name 'mappings-*.db.gz' -o -name 'config-*.tar.gz' \) -mtime +"$KEEP_DAYS" -delete

newest=$(ls -1 "$DEST"/mappings-*.db.gz 2>/dev/null | sort | tail -1)
if [ -z "$newest" ]; then log "FAIL no backup on the Pi yet"; exit 1; fi
if ! gzip -t "$newest" 2>/dev/null; then log "FAIL gzip -t $(basename "$newest")"; exit 1; fi
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
gzip -dc "$newest" > "$tmp/check.db"
check=$(python3 -I -c 'import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); print(c.execute("PRAGMA integrity_check").fetchone()[0])' "$tmp/check.db" 2>&1)
size=$(stat -c %s "$newest")
age_h=$(( ( $(date +%s) - $(stat -c %Y "$newest") ) / 3600 ))
count=$(ls -1 "$DEST"/mappings-*.db.gz | wc -l)
if [ "$check" = "ok" ]; then
  log "OK $(basename "$newest") ${size} bytes, ${age_h} h old, integrity ok, ${count} kept"
else
  log "FAIL integrity of $(basename "$newest"): $check"; exit 1
fi
if [ "$age_h" -gt 30 ]; then log "WARN the newest backup is ${age_h} h old (the Pi made none last night?)"; fi
