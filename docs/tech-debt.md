# Tech debt & known issues

Deliberately deferred work and known non-blocking issues. Each entry: what, where,
why it's deferred, and the suggested fix. Remove an entry once it's resolved.
Security findings live in `docs/security/security-audit-2026-12.md`; bugs that are plainly wrong (B1-B9 there) are not repeated here.

## `admin.py` builds its HTML in Python strings

- **Where:** `app/admin.py` (3,137 lines; ~144 lines of inline `<div>/<form>/<table>/<script>` in f-strings, handlers over 100 lines); the viewer guide pages in `app/main.py:204-300` are single-line HTML+JS strings.
- **Symptom:** every value has to be escaped by hand with `_html_escape`; one missed call is an XSS. The guide pages cannot be read, diffed or reviewed. `handle_guide` (`main.py:204`) is dead code with no route.
- **Why deferred:** it works, and the admin UI is used by one person; a rewrite touches every page.
- **Suggested fix:** `aiohttp-jinja2` with autoescape, one template per page, moved page by page; the JS of the guide pages into `app/static/`. Delete `handle_guide`.

## ~70 separate `sqlite3.connect()` call sites, no migrations

- **Where:** every module that stores something; only `stores._connect` sets WAL and `foreign_keys`. Tables are created on first use by an `ensure()` per module. `admin.py:3018 _radio_db()` connects synchronously from async handlers; `epg.py:462-466` opens a connection per mapping without `try/finally`.
- **Symptom:** inconsistent timeouts (some the 5 s default) and PRAGMAs; a schema change has no version and no ordering; ~57 blocking `open`/`os.path` calls in async handlers (mostly `admin.py`).
- **Why deferred:** no incident yet; the Pi has few concurrent users.
- **Suggested fix:** one `db.connect(path)` helper (WAL, `busy_timeout`, foreign keys, row factory) always used through `_run`/`asyncio.to_thread`; a `schema_version` table with numbered migrations.

## Time zones are mixed

- **Where:** Europe/Istanbul (`epg.py:32`, `admin_autorecord.py`), Europe/Amsterdam (`epg.py:380`), server local time (`time.localtime`/`mktime` in `admin.py`, `autorecord.py`, `conflicts.py`).
- **Symptom:** the Pi runs CET and srv01 UTC, so the same input gives different times on the two servers (B7, B8 in the audit are the visible cases).
- **Why deferred:** the Pi is the only production host; srv01 differences show up only in tests and the media service.
- **Suggested fix:** store UTC epoch everywhere; one `DISPLAY_TZ` env var for parsing user input and showing times; ban `time.mktime`/naive `datetime` in `app/` (ruff `DTZ`).

## Deployment specifics hard-coded in the code

- **Where:** `epg.py:369` builds the EPG channel set from the favourites of the viewer named `'twan'`; `epg.py:456` special-cases channel ids 3620/3623; `autorecord`/`logos` default to `--viewer twan`; `https://tv.berrie.uk` is the fallback base URL in ~8 places; Android `network_security_config.xml` hard-codes two LAN/Tailscale IPs.
- **Why deferred:** single installation.
- **Suggested fix:** settings rows or env vars (`EPG_VIEWER`, `PUBLIC_BASE_URL`), read in one config module.

## Background tasks without a kept reference

- **Where:** `admin.py:942,953,2718`, `app_api.py:2081,2181`, `taste.py:744,806` (ruff RUF006).
- **Symptom:** the event loop holds only a weak reference, so a task can be collected mid-run; none are cancelled on shutdown; `test_taste_note::test_without_a_model_the_note_still_steers` is flaky because of `taste.py:806`.
- **Suggested fix:** `app["tasks"]: set`, `add()` + `add_done_callback(discard)`, cancel them in `on_cleanup`.

## Unbounded in-memory state and late `app[...]` mutation

- **Where:** `IMPORT_JOBS` (`admin.py:102`) and module-level caches are never pruned; `app["x"] = …` after startup (`admin.py:1469`, `media.py:1053`) triggers aiohttp's "Changing state of started application is deprecated".
- **Suggested fix:** prune finished jobs after an hour; create mutable holders (dict/obj) at startup and mutate their contents.

## Dependencies are unpinned

- **Where:** `requirements.txt` (`aiohttp>=3.9,<4.0`, `bcrypt>=4.0`), no lock file, no `requires-python`.
- **Symptom:** the range admits aiohttp versions with published advisories (path traversal fixed in 3.9.2, request smuggling in 3.10.11, later DoS fixes up to 3.13.x); bcrypt 5 changed behaviour (audit B5). The Pi currently runs aiohttp 3.14.3 / bcrypt 5.0.0, so production is fine today, but a fresh install could pick anything.
- **Suggested fix:** `aiohttp>=3.13.3,<4`, `bcrypt>=5,<6` (after fixing B5), a `requirements.lock` from `pip-compile`, and `pip-audit` in the test shortcut.

## Deploy scripts ignore test failures and never clean up

- **Where:** `deploy/update-srv01.sh`, `deploy/publish-media.sh` (tests piped into `| tail -1`, result ignored); `update-srv01.sh` writes a full `app.bak-TS` and a DB backup on every run without pruning; `publish-media.sh` edits the nginx site before `nginx -t` and does not restore the backup when it fails; `deploy-all.sh` (no `set -e`, predictable `/tmp` files, leaked `mktemp -d`, `echo` without `-e`).
- **Suggested fix:** `set -euo pipefail`, check the pytest exit code, keep the last N backups, write the nginx file to a temp path and move it in only after `nginx -t -c`. Password handling: audit S18.

## `srv01/tv-recordings-sync` deletes despite saying it never does

- **Where:** `deploy/srv01/tv-recordings-sync` ("COPY ONLY: nothing is ever deleted").
- **Symptom:** it `rm`s every local `*.mp4` beyond the newest 6 in `/mnt/data/adult`, including files put there by hand; it parses `ls`.
- **Suggested fix:** delete only files the script itself created (a manifest), use `find -printf` for the ordering, fix the comment.

## Main systemd units are not in the repo

- **Where:** `tv-proxy.service` and `tv-proxy-recorder.service` exist only in `/etc/systemd/system/` on the Pi; the repo has the others.
- **Symptom:** the hardening of the main unit (good) is not reproducible; the recorder unit lacks `ProtectKernel*`, `PrivateDevices`, `MemoryDenyWriteExecute`; `autorecord`, `cleanup`, `tv-media` and `srv01/tv-recordings-sync.service` lack the extra hardening lines. `ReadWritePaths=/opt/tv-proxy` lets the service rewrite its own code (audit S28).
- **Suggested fix:** commit both units under `deploy/`, add the missing directives, drop `/opt/tv-proxy` from `ReadWritePaths`. Replace the admin restart button's `sudo` (B6) with a `systemctl` polkit rule or a path-activated restart unit.

## Three clients re-implement the same logic

- **Where:** `webos/app/js/app.js` (3,503 lines) and `logic.js` re-implement what Android and desktop share (`desktop/build.gradle.kts:26` reuses the Android sources: good); `DesktopState.kt` (2,043), `PlayerActivity.kt` (1,905), `TvLogic.kt` (1,423). The download-and-hash code is copy-pasted between `Updater.kt` and `Actions.kt`. `Mpv.kt:86` adds a shutdown hook per mpv (re)start and never removes it. Old desktop installers are never deleted. `min_code` in the APK manifest is parsed but unused.
- **Why deferred:** "every change goes into all three apps" is the working agreement; refactoring across them is a project.
- **Suggested fix:** shared JSON fixtures in `android/app/src/test/resources/api/` run by all three test suites, so the clients cannot drift; split the big files by feature (radio, films, adult, cast); one shared updater.

## Repo hygiene

- **Where:** `app/*.bak*` (4 untracked copies), `__pycache__` in several folders, `.git` is 176 MB in 35 packs, `app/radio_logos/*.png` shows as deleted in `git status` on some checkouts (4 radio tests fail without them).
- **Suggested fix:** delete the `.bak` files and add `*.bak*` to `.gitignore`; `git gc`; restore or regenerate the radio logos.

## Test suite rough edges

- **Where:** `pytest.ini` puts `-q` in `addopts` (so `pytest -q` hides the summary); `test_media_locations.py::test_the_address_that_answered_is_tried_first` depends on `10.255.255.1` timing out; 15 tests skip without ffmpeg; STATUS says 272 tests, HANDOVER ~460, there are 486.
- **Suggested fix:** drop `-q` from `addopts`; mock the connect in the media test; install ffmpeg on the test host; `pytest-timeout`; ruff with `F,B,ASYNC,RUF006` in the `iptv-test` shortcut (it already catches B1 and B3 as F821).
