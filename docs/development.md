# Development environment & tooling

Practical setup and tooling notes for working in this repo. Working agreements, versions and the release log
live in `HANDOVER.md` (kept current on every deploy); this file is the "how do I operate the environment" reference.
Network topology and credentials: `docs/architecture/network-and-access.md`. Known deferred work: `docs/tech-debt.md`.

## Hosts

| Host | Role | Code | Notes |
|---|---|---|---|
| srv01 (192.168.1.35, UTC) | builds and tests everything; second tv-proxy (`tv2.berrie.uk`), media service on :8090, recordings in `/mnt/data/tv/rec` | `/home/twan/tvproxy-work` (the working checkout), `/opt/tv-proxy-src` (deployed) | builds at low priority, it also serves TV; never run GUI apps, mpv or Xvfb there |
| Pi `raspberrypi` (CET, Tailscale `100.92.27.95`) | production `tv.berrie.uk` | `/opt/tv-proxy` (owned by `tvproxy`, `.git` group `git`) | DB `/var/lib/tv-proxy/mappings.db`, recordings `/var/lib/tv-proxy/recordings`, published apps `/var/lib/tv-proxy/app` |

The two clocks differ by an hour; anything that uses server local time behaves differently on the two hosts (see `docs/tech-debt.md` → "Time zones are mixed").

## Services on the Pi

| Unit | Runs | Config |
|---|---|---|
| `tv-proxy.service` | `python -m app.main` as `tvproxy` | `/etc/tv-proxy.env` (0640 root:tvproxy) |
| `tv-proxy-recorder.service` | `python -m app.recorder` (ffmpeg + rclone to OneDrive) | `/etc/tv-proxy.env` |
| `tv-proxy-media.service` | `python -m app.media` | `/etc/tv-proxy-media.env` |
| `tv-proxy-autorecord.timer`, `tv-proxy-cleanup.timer` | periodic jobs | units in `deploy/` |
| `nginx.service` | `127.0.0.1:8080`, site `/etc/nginx/sites-enabled/tv-proxy` | |
| `cloudflared.service` | tunnel, `--token-file /etc/cloudflared/token` | |

`tv-proxy.service` and `tv-proxy-recorder.service` are only on the Pi, not in `deploy/` (tech debt). Logs: `journalctl -u tv-proxy -f`, `-u tv-proxy-recorder`, or the `iptv-log` / `iptv-rec` shortcuts.
Restart `tv-proxy` only when nothing plays or records: the LG's SS IPTV does not reconnect by itself.

## Tests

```bash
cd /home/twan/tvproxy-work
export JAVA_HOME=~/Android/jdk17 ANDROID_HOME=~/Android/sdk

python3 -m pytest -o addopts="" -q -p no:warnings          # server (486 tests)
(cd webos && npm test)                                    # webOS (node + jsdom)
(cd android && ./gradlew -q testDebugUnitTest compileDebugKotlin)
(cd desktop && ./gradlew -q test)
```

- `pytest.ini` already has `-q` in `addopts`; `-o addopts=""` keeps the summary line visible.
- Expected on a clean checkout (10 Dec 2026): 466 passed, 15 skipped without ffmpeg. Four `test_radio.py` tests fail when `app/radio_logos/*.png` are missing;
  `test_media_locations.py::test_the_address_that_answered_is_tried_first` needs `10.255.255.1` to time out (fails in sandboxes that refuse it fast);
  `test_taste_note.py::test_without_a_model_the_note_still_steers` is flaky (an unawaited task).
- Static checks worth running before a commit (they catch NameErrors the tests miss):
  ```bash
  ruff check app --select F,B,ASYNC,RUF006
  ```
- Use `python3`, not `python`.

## Deploying

The full recipes (version bumps, APK signing digest check, desktop packaging, git-bundle deploy to the Pi) are in `HANDOVER.md` §7; `deploy/deploy-all.sh` and the `iptv-*` shortcuts (`deploy/iptv-shortcuts.sh`, `iptv-help`) wrap them.
Points that matter for safety:

- **Sudo on the Pi.** The scripts currently feed the sudo password through `sudo -S`, taken from `$TVPROXY_SUDO` or `~/.bash_history` (audit S18). Never write it into a file, a commit or `HANDOVER.md` (it was, and is still in git history).
  The intended replacement is a `NOPASSWD` sudoers entry limited to `systemctl restart tv-proxy*`.
- **The repo is public** on GitHub. Test fixtures must use placeholder tokens (`TEST`), never a real viewer, device or API token (audit S1). Check `git diff --cached | grep -E 'token=[A-Za-z0-9_-]{20,}'` before pushing.
- **Signing.** Android release signing comes from `~/Android/keys/keystore.properties` (gitignored); the certificate digest must stay `d424fa0b…70b6` or devices refuse the update. Back up `~/Android/keys/`.
  Desktop updates are only checksummed, not signed (audit S6); until that changes, the Pi and the Cloudflare account are the trust root for every desktop install.
- New tables are created on first use (`ensure()` per module); there is no migration step and no schema version.
- After a deploy: `journalctl -u tv-proxy --since "-2 min" | grep -iE "error|traceback"` and `curl -s http://127.0.0.1:8080/health` on the Pi.

## Configuration

`/etc/tv-proxy.env` (the names; values only on the Pi): `ACCESS_TOKEN`, `UPSTREAM_URL`, `UPSTREAM_ALLOWED_HOST`, `UPSTREAM_CONNECT_TIMEOUT`, `UPSTREAM_READ_TIMEOUT`, `ADMIN_USER`, … — see `README.md` → Configuration.
Network-relevant variables:

| Variable | Default | Production should be |
|---|---|---|
| `TVPROXY_LISTEN_HOST` | `127.0.0.1` | `127.0.0.1` (the Pi currently listens on `0.0.0.0`, audit S7) |
| `TVPROXY_LISTEN_PORT` | `8081` | `8081` |
| `TVPROXY_INTERNAL_URL` | `http://127.0.0.1:8081` | unchanged (used by the recorder) |
| `MEDIA_HOST` | `0.0.0.0` | the LAN address, or `127.0.0.1` if only nginx needs it |
| `MEDIA_ALLOWED_NETWORKS` | loopback + RFC1918 + `100.64.0.0/10` | without loopback once nginx passes the real client IP (audit S9) |

## The website and the first run

- `site/` is the public website: `index.html` (the landing page), `setup.html`
  (the setup guide) and `style.css`, plain HTML without a build step. The
  screenshots in `site/img/` are of the real webOS app with demo data
  (`site/tools/`). How to change and regenerate it: `site/README.md`.
- The server serves the website itself: `/` is `site/index.html` for browsers
  (a monitor or script still gets the plain `Status: running` line), plus
  `/setup.html`, `/style.css` and `/img/…` (`handle_root`, `handle_site` in
  `app/main.py`). `/login` goes to the admin dashboard, which asks to sign in
  first. On a server without accounts `/` goes to `/setup` instead.
- `deploy/install.sh` installs a fresh server; `app/setup.py` is the first-run
  page (`/setup`, then `/admin/setup`) with its one-time setup code.
- **Rule: big changes also update the website.** A new feature, screen,
  theme, platform or setup step changes `site/` in the same piece of work; a
  change to `deploy/install.sh` or `app/setup.py` always changes
  `site/setup.html` in the same commit. If the TV looks different, take the
  screenshots again.

