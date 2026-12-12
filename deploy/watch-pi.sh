#!/usr/bin/env bash
# The Pi watchdog on srv01 (every 5 min, systemd user timer berrie-watch-pi.timer; see HANDOVER "Backups and the
# Pi watchdog"). Checks the public https://tv.berrie.uk/health AND the Pi's own health over ssh, to tell
# "Pi down" from "tunnel down". Writes the state to ~/.local/state/berrie/pi.state and logs every change to
# ~/.local/state/berrie/watch.log. Sends nothing anywhere.
#
# States: ok | tunnel-down (Pi fine, public URL not) | app-down (Pi answers ssh, tv-proxy does not)
#         pi-down (no ssh, no public URL) | ssh-down (public fine, no ssh) | srv01-offline (srv01 itself has no internet)
set -u
STATE_DIR="${BERRIE_STATE_DIR:-$HOME/.local/state/berrie}"
PUBLIC_URL="${BERRIE_PUBLIC_URL:-https://tv.berrie.uk/health}"
PI="${BERRIE_PI:-twan@raspberrypi}"
mkdir -p "$STATE_DIR"
exec 9>"$STATE_DIR/watch.lock"
flock -n 9 || exit 0

public=fail; local=fail; ssh_ok=fail
curl -fsS -m 15 -o /dev/null "$PUBLIC_URL" 2>/dev/null && public=ok
out=$(ssh -o BatchMode=yes -o ConnectTimeout=8 -o ServerAliveInterval=5 -o ServerAliveCountMax=2 "$PI" \
      'curl -fsS -m 5 http://127.0.0.1:8080/health >/dev/null 2>&1 && echo LOCAL_OK || echo LOCAL_FAIL' 2>/dev/null)
case "$out" in
  *LOCAL_OK*)   ssh_ok=ok; local=ok ;;
  *LOCAL_FAIL*) ssh_ok=ok ;;
esac

if   [ $public = ok ] && [ $local = ok ]; then state=ok
elif [ $public = ok ];                    then state=ssh-down
elif [ $local = ok ];                     then state=tunnel-down
elif [ $ssh_ok = ok ];                    then state=app-down
elif curl -fsS -m 10 -o /dev/null https://1.1.1.1/ 2>/dev/null; then state=pi-down
else state=srv01-offline
fi

now=$(date +%s)
prev=""; since=$now
if [ -f "$STATE_DIR/pi.state" ]; then
  read -r prev since _ < "$STATE_DIR/pi.state" || true
fi
if [ "$state" != "$prev" ]; then
  since=$now
  if [ -n "$prev" ]; then
    echo "$(date '+%F %T %Z') $prev -> $state (public=$public pi_local=$local ssh=$ssh_ok)" >> "$STATE_DIR/watch.log"
  else
    echo "$(date '+%F %T %Z') start: $state (public=$public pi_local=$local ssh=$ssh_ok)" >> "$STATE_DIR/watch.log"
  fi
fi
# "<state> <since epoch> <checked epoch> public=… pi_local=… ssh=…"
echo "$state $since $now public=$public pi_local=$local ssh=$ssh_ok" > "$STATE_DIR/pi.state.tmp" && mv "$STATE_DIR/pi.state.tmp" "$STATE_DIR/pi.state"
