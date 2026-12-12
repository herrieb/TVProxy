#!/usr/bin/env bash
# Run one command as root on the Pi, with the same password lookup as deploy-all.sh
# ($TVPROXY_SUDO, else the sudo -S lines of ~/.bash_history, else it asks). The password is
# never put on this machine's command line or in a file.
#
#   ./deploy/pi-sudo.sh 'usermod -aG tvproxy twan'
set -euo pipefail
PI=${PI:-twan@raspberrypi}
[ $# -eq 1 ] || { echo "usage: $0 'command'"; exit 2; }
PW=""
pw_works() { ssh -o ConnectTimeout=15 "$PI" "printf '%s\n' '$1' | sudo -S -p '' -k true" >/dev/null 2>&1; }
if [ -n "${TVPROXY_SUDO:-}" ]; then
  PW=$TVPROXY_SUDO
elif [ -r "$HOME/.bash_history" ]; then
  for cand in $(grep -oE "echo ['\"][^'\"[:space:]]+['\"] *\| *sudo" "$HOME/.bash_history" 2>/dev/null \
                  | tail -12 | sed -E "s/^echo ['\"]//; s/['\"] *\| *sudo$//" | tac); do
    if pw_works "$cand"; then PW=$cand; break; fi
  done
fi
if [ -z "$PW" ]; then
  [ -t 0 ] || { echo "no working password found (set TVPROXY_SUDO or run it in a terminal)"; exit 1; }
  printf "the Pi's sudo password: "; read -r -s PW; echo
  pw_works "$PW" || { echo "that password does not work"; exit 1; }
fi
ssh -o ConnectTimeout=20 -o BatchMode=yes "$PI" "printf '%s\n' '$PW' | sudo -S -p '' -k sh -c '$1'"
