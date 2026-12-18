# TVProxy ("Berrie TV"): handover for the next AI

Updated 2026-12-03 by Claude. **Read this whole file first**, then
`docs/STATUS.md` (what runs where, open item list, test counts), then the part
of the code you will touch. `API.md` and `docs/APP_API.md` describe the HTTP
API; `webos/README.md` describes the TV app.

> **Keep this file up to date — always.** Whenever something changes (a
> feature, a build, a deploy, a version, a published file, an open item, a
> new pitfall or a new rule from the user), update this file in the same
> commit. In particular keep the **Versions** table in section 1b current
> for every build, even when it is not published: not every build is
> published (the user decides), so the table says what was built and what
> is published, separately.

---

## 1. What this project is

A home IPTV system for one family, branded **Berrie** (public names
`tv.berrie.uk`, `tv2.berrie.uk`):

- a **server** (Python, aiohttp, SQLite) that proxies an IPTV provider's
  channels, builds a guide (EPG), records programmes, serves recordings and
  offers an App API with family profiles, an assistant ("Ask Berrie"),
  personal suggestions ("Today", "Berrie picks") and more;
- **four client apps** on the same API (`/api/app/v1`):
  | App | Folder | Tech | Version now |
  |---|---|---|---|
  | LG webOS TV | `webos/` | plain JS/HTML/CSS (Chrome 79 engine), `.ipk` | 1.23.0 on the TV |
  | Android phone + Android TV (Mi Box) | `android/` | Kotlin, Jetpack Compose, Media3 | 2026.12.24 (code 24) |
  | Windows + Ubuntu | `desktop/` | Kotlin Compose Desktop, mpv in the window | 2026.12.24 |

## 1b. Versions (update on every build, publish or deploy)

| Part | Code version (in the repo) | Last built | Published / installed | Where |
|---|---|---|---|---|
| Server | `6cbdc2c` (13 Dec: **live compositor review fixes** (`3517f96`, `6cbdc2c`): ready = the screens play, segment numbers go on after a worker restart (discontinuity), a recording's seek after its first picture, backdrop pushed when the output runs, fallback fits the wait, channels make way only in place; HANDOVER 7c · before: `bb2edcf` (13 Dec: **the split screen goes on while it changes**: srv01's live compositor `app/gst_compose.py` (GStreamer, one output per session, each screen its own input, swapped/re-opened on its own, layout/backdrop/sound live, three sound tracks), `app/compose.py` engine auto/gst/ffmpeg (ffmpeg = fallback), Pi `/split/update` `inplace`/`seek`/`tracks`; docs/PARTNER.md "The live compositor", HANDOVER 7c · before: `f4640aa` (12 Dec night: **the split screen keeps its picture**: srv01 keeps the old combined video until the new one has pictures (`app/compose.py`: the retired list), a change that does not come keeps the old one (`kept: true`), and stopping a replaced one does not crash; the TV does the same (`webos/app/js/app.js`); a timeout does not mark the phone/desktop/TV as a device that cannot play two videos (`data/Split.kt`); docs/PARTNER.md "Split screen on the TV" · before: `ccc7034` (12 Dec night: **the TV's split screen as one video**: `app/split.py` (Pi: `/split/start|update|stop`), `app/compose.py` (srv01: one ffmpeg, VAAPI, HLS), VAAPI drop-in `deploy/srv01/tv-proxy-vaapi.conf`; docs/PARTNER.md "Split screen on the TV") · before: `0042dfc` (12 Dec evening: **partner server** `app/partner.py`, Admin → Partner, docs/PARTNER.md; srv01 channel list re-imported from the HLS URL (573 channels) · before: `51dfebb` (12 Dec: nightly DB backup `app/backup.py` + Admin → System "Last backup" · before: `b6a3bf2` N provider streams / stream slots, `GET /streams/status`, admin Streams section; docs/API_SPLIT.md · before: `8d1f5e8` goal alerts, teams, no spoilers, remote, weekly pick, review) | — | Pi: **`1ffed95`** (18 Dec: the games API and the webOS 1.39.x core work; deployed, running since 14 Dec) · srv01: **`1ffed95`** (18 Dec, the same commit as the Pi) | Pi `/opt/tv-proxy` |
| webOS | `0239b4d` **1.38.0** (13 Dec: review fixes: another screen 2 is an in-place update (no stop + start), a failed jump is asked again, a new URL clears the "Loading…" halves; **not built**) · before: `3aa2a42` 1.38.0 (13 Dec: the split screen goes on while a screen, the layout or the sound changes: `inplace` updates keep the same URL and `<video>`, "Loading…" only on the half that changed, sound tracks switched on the TV via `video.audioTracks`; **not built**) · before: `f4640aa` **1.37.0** (12 Dec night: the split screen keeps its picture when a change (the size, the sound, the channel) does not work; the old video stays and the reason is on screen; installed on the LG TV 12 Dec) · before: `c6a7244` 1.36.0 installed on the LG TV 12 Dec (split screen = **one combined video** from srv01 via the Pi's `/split/start`; needs the server `ccc7034` on the Pi and srv01) | 1.37.0 (12 Dec) | **1.37.0 on the LG TV** (12 Dec) | `webos/dist/` (sideloaded, no store) |
| Android | 2026.12.44, code 44 (published 12 Dec; the split screen keeps its picture when a change does not work; a timeout does not mark the device as one that cannot play two videos; **a recording as a split-screen screen** (Live channels / Recordings in the picker, no stream needed, own position, seek on the selected screen, progress, "Ended" Replay/Close; split from a playing recording); published 12 Dec · 42: **partner server** channels: source badges 🇹🇷, second screen per server ("Free now: …", each channel playable or dimmed with the reason, every 15 s), partner live as HLS after the redirect, no pause/ears/Cast for partner channels, partner recordings; not built · 41: "Berrie server is not reachable" / "is back" notification, channel Server status, also on Android TV; not built · 40: the 10 TV themes per profile, synced with GET/PUT /theme, picture backgrounds, PSV/Galatasaray crests; not built · 39: live info panel, split screen) | 2026.12.44 (12 Dec) | **2026.12.44** (12 Dec) | Pi `/var/lib/tv-proxy/app/latest.json`, `tv.berrie.uk/dl` |
| Windows | 2026.12.44 (published 12 Dec; the split screen keeps its picture when a change does not work; a timeout does not mark the device as one that cannot play two videos; **a recording as a split-screen screen** (picker tab Recordings, second mpv from the file, seek on the selected screen, progress, Ended bar with Replay/Close; split from a playing recording); published 12 Dec · 42: **partner server**: source badges, second screen per server with playable/dimmed rows and "Free now", no pause/Cast for partner channels, partner recordings; not built · 41: server-not-reachable banner + notification; not built · 40: the 10 TV themes, synced per profile, club crests; not built · 39: live info panel, split screen) | 2026.12.44 (12 Dec) | **2026.12.44** (12 Dec) | Pi `/var/lib/tv-proxy/app/desktop/latest-windows.json` |
| Ubuntu | 2026.12.44 (published 12 Dec; the split screen keeps its picture when a change does not work; a timeout does not mark the device as one that cannot play two videos; **a recording as a split-screen screen** (picker tab Recordings, second mpv from the file, seek on the selected screen, progress, Ended bar with Replay/Close; split from a playing recording); published 12 Dec · 42: **partner server**: source badges, second screen per server with playable/dimmed rows and "Free now", no pause/Cast for partner channels, partner recordings; not built · 41: server-not-reachable banner + notification; not built · 40: the 10 TV themes, synced per profile, club crests; not built · 39: live info panel, split screen) | 2026.12.44 (12 Dec) | **2026.12.44** (12 Dec) | Pi `/var/lib/tv-proxy/app/desktop/latest-linux.json` |

The 3 Dec features (why popup, rate after watching, TV player buttons,
recording tips, Talk to Berrie, question rounds) are in webOS 1.24.0, on the
Pi, and in Android/desktop 2026.12.25. The work of 3 Dec (afternoon) — the
matches of today with the channel, the why-notes that steer the picks, "Berrie
advises to watch this" and the films that go with a film that just ended — is
in webOS 1.25.0 and Android 2026.12.26. The work of 3 Dec (evening) — the
matches per competition with the competitions you can switch on and off, the
fixtures from the internet (ESPN) that say which competition it is and whether
it is live, the highlights of the Dutch and Turkish national teams and the
Formula 1 practices/sprint/qualifying/race — is in webOS 1.26.1, Android
2026.12.28 and desktop 2026.12.28 (all three published). The same evening the
server got much faster (Today took 20 s on the Pi, now 1 s: see the pitfalls)
and the apps keep a copy of Today per day on the device. The work of 4 Dec:
the **channel health check** (at night when nobody watches, and the failed ones
again during the day) and **the timeshift of a recording that is being
recorded** (a minute back/forward, pause, back to live; the server answers
`?at=<moment>` with the bytes of that moment, from the index the recorder
writes) — in webOS 1.27.0, Android 2026.12.29 and desktop 2026.12.29.
The work of 5 Dec: the **super like** (a vote that counts twice, a button in all
the apps), the **download of the Adult videos** (the Pi fetches the video first,
the phone takes it from the Pi, both steps with a progress; the videos are also
copied to srv01 in `/mnt/data/adult/`), the **films of the provider in one short
row each** (`app/films.py`) so Berrie matches on numbers instead of strings, and
a **finished recording no longer keeps the channel away from the TV** (the status
is `processing` while the file is joined, and a recording that says it is
recording while nothing is running is cleared) — in webOS 1.28.1, Android
2026.12.31 and desktop 2026.12.31 (all three published).
The work of 8 Dec: the **radio can be recorded** — a button in the phone, the
TV and the desktop app (on the LG TV the RED key while the radio plays); the
Pi takes the station's own stream (it does not take the provider's connection,
so a TV recording goes on at the same time) and the recording is named after
the song that was playing ("NPO Radio 1 - Langs de Lijn …"). The station's
name is not repeated when the station already puts it in the song title. A
radio recording has no channel: the recordings table got a `radio_id` column
and its foreign key on `channel_id` had to go (SQLite cannot drop one, so the
table is rebuilt with the same rows — see the pitfalls). The recording has a
**stop time: an hour is the standard** (`RADIO_STANDARD_SECONDS`); the apps
show when it stops, and the user can stop it sooner with the button (which
then says "Stop recording"; cancelling a radio recording stops it but keeps
the file) — in webOS 1.28.5 (built, **not** on the TV), Android 2026.12.36 and
desktop 2026.12.36 (both published).
The work of 11 Dec: **Sport** (`app/sport.py`, webOS 1.30.0) is also in the
Android (phone: More → Sport; Android TV: the Sport tab) and desktop (the rail)
code, version 2026.12.37 (not built). The rules and the API models are shared in
`android/.../data/Sport.kt` (`SportLogic`, `SportModel`; in desktop `syncShared`);
the screens are `ui/phone/SportScreen.kt`, `ui/tv/TvSport.kt`, `ui/common/SportUi.kt`
and `desktop/.../SportScreen.kt`. "Show scores" is personal (`show_scores` in
`Family.PERSONAL`; desktop `DesktopSettings.showScores`).
The work of 12 Dec (evening), Android/desktop 2026.12.39 (code 39, not built): the **live info panel**
(`data/LiveMatch.kt` shared; Android `player/MatchPanel.kt`, desktop `LivePanel.kt`): while a live channel with a
match plays (found from `/sport/day?all=1` by channel + time, or given by the match page's Watch), a button / the
blue key / a long press on Info (desktop: I) opens Live, Stats, Table, Other matches, Lineups on the right (~30 %;
phone portrait: under the video), refreshed every 30 s, `GET /sport/match/{id}?reveal=0` (never reveals a spoiler;
"Show the score" does). The **split screen** (`data/Split.kt` shared, docs/API_SPLIT.md; Android
`player/SecondScreen.kt` + `SplitView.kt`, a second ExoPlayer in a TextureView; desktop `SplitDesktop.kt`, a second
mpv): `/streams/status` first, layouts side by side / picture-in-picture (4 corners) / big + small / stacked, the
backdrop (6 kinds) and the sound (Screen 1 / 2 / Both) per profile (`split_prefs`; desktop `Personal.split`), no
picture in 10 s = "this device cannot play two videos" (remembered per device, reported, the info panel instead).
When you build, raise the version, fill in "Last built"; fill in
"Published" only when it was really published or installed. A built but
unpublished version is fine; say so in the table.

The user (Dutch, also uses Turkish channels; UI languages en/nl/tr) talks
to you in short English messages. They test on their own devices, not on
the servers.

## 2. Where everything is

| What | Where |
|---|---|
| Source (git) | **`/home/twan/tvproxy-work`** on srv01, branch `feature/media-relay-autorecord`. Work only here. |
| srv01 (this machine, 192.168.1.35) | builds everything; also runs a second tv-proxy (`tv2.berrie.uk`), the media service `app.media` on :8090 and the recorder. Recordings in `/mnt/data/tv/rec`. Update script: `deploy/update-srv01.sh` (srv01 is behind the Pi; see STATUS). |
| The Pi (`twan@raspberrypi`) | the main server `tv.berrie.uk`: code in `/opt/tv-proxy` (owned by user `tvproxy`), service `tv-proxy` (aiohttp :8080 behind nginx and a cloudflared tunnel), DB `/var/lib/tv-proxy/mappings.db`, recordings `/var/lib/tv-proxy/recordings`, published apps `/var/lib/tv-proxy/app` (+ `/desktop`). |
| Pi sudo | `S(){ echo '<pw>' \| sudo -S -p "" "$@"; }`. **Ask the user for the password** (it is not written in this file on purpose; older versions of this file in git history contained it). |
| LG TV | 192.168.1.34, developer mode, ares device name `tv`. LG developer account `meyer@live.nl` (password: the user types it; never store it). Dev mode expires after 50 h unless extended in the Developer Mode app. |
| Mi Box 4 (Android TV) | 192.168.1.28, Wi-Fi is bad (packet loss), not reachable by adb from here. |
| Android SDK / JDK | `~/Android/sdk`, `~/Android/jdk17`; signing key `~/Android/keys/keystore.properties`; release APKs `~/Android/releases/` |
| Desktop tools | `~/Android/desktop-tools` (Windows JDK), `7z`, `makensis`, `fakeroot` |
| Upload progress tool | `~/bin/upload-progress <files>` (live bar of a transfer to the Pi) |
| Clocks | srv01 is UTC, the Pi and the user are CET (one hour ahead). |

## 3. Git state right now (18 Dec 2026)

- All three copies are at **`1ffed95`** ("Games: the fast core is tried again
  when it does not start, then the JavaScript one takes over"): GitHub
  (`feature/media-relay-autorecord`, pushed 18 Dec), the Pi (`/opt/tv-proxy`)
  and srv01 (`/opt/tv-proxy-src` plus the installed copy `/opt/tv-proxy`).
- **The Pi cannot reach GitHub** (no SSH key there): it is updated with a
  `git bundle` over ssh, fetched by the `tvproxy` user. `deploy/pi-sudo.sh`
  (on srv01) runs one command as root on the Pi and looks the Pi's password up
  in $TVPROXY_SUDO or in srv01's own `~/.bash_history`.
- **Watch the Pi's remote-tracking ref**: the Pi's `origin/...` still points at
  a commit from 2 Nov, so `git status` there says "ahead 369" and is wrong.
  The real number is what the bundle says.
- srv01's own tv-proxy was behind since 13 Dec and had no games API
  (`app/roms.py`, `app/rominfo.py`, `app/admin_games.py`). Updated 18 Dec with
  `deploy/update-srv01.sh`; the server was restarted (nothing was recording).
- **One test fails in this environment**:
  `tests/test_timeshift.py::test_keeps_the_watched_channel_and_plays_from_any_moment_on_one_connection`
  needs real segments. It fails on the old code (6cbdc2c) too, so it is not a
  regression. `deploy/update-srv01.sh` stops there (pipefail), so the install
  was done with the script's own steps.
- **A pitfall**: `deploy/update-srv01.sh` runs the tests as root, and the
  compose tests then leave `/tmp/berrie-compose` owned by root. The running
  server (user `tvproxy`) cannot write there and the split screen breaks.
  After an update:
  `chown tvproxy:tvproxy /tmp/berrie-compose /tmp/berrie-compose-cache;
  chmod 1777 /tmp/berrie-compose /tmp/berrie-compose-cache`.
- **The core test app** (`webos/coretest/`, added 18 Dec) is a small app to try
  the WebAssembly core on the TV by hand: it is not part of the normal webOS
  app and is not installed on the TV.

## 3. Git state right now (3 Dec 2026)

- `origin` is now **GitHub**: `git@github.com:herrieb/TVProxy.git` (srv01 has
  the working SSH key ✓; the Pi has none, so it cannot push).
  On 3 Dec evening the whole code was pushed: `main` and
  `feature/media-relay-autorecord` both point at `e74f098`. GitHub's `main`
  had other work on an old base (the Schedule tab, the viewer record page,
  the rose-quartz recordings page — 4 commits) that is **not** in our branch;
  the user said to overwrite it, so it was force-pushed over and the old
  state is kept on GitHub as `backup/main-schedule-tab` (a8c1b26) — nothing is
  lost, but that work is **not** in our branch and the Pi does not have it.
  To push again: `git push origin feature/media-relay-autorecord` (and
  `git push origin feature/media-relay-autorecord:main --force` for main).
- The Pi runs **`432d9cb`** (3 Dec 12:57: the matches of today, the why-notes
  that steer the picks, "Berrie advises to watch this" and `/suggestions`;
  the service was restarted, nothing was recording). Before that `621f8bb`
  (3 Dec 11:39), `d37d00c` (3 Dec 10:50) and `90650ea`.
- Last commit `621f8bb` (HANDOVER only). Before it `baf8efc`: Talk to Berrie
  (`app/taste_talk.py`), question rounds (`app/taste_ask.py`), steering in
  `app/taste.py`, the UI on all apps, this file. All tests were green
  (server, webOS, Android, desktop).
- Builds of 3 Dec: webOS 1.24.0 (installed on the TV), Android 2026.12.25
  (published 3 Dec 11:42), desktop Windows + Ubuntu 2026.12.25 (published
  3 Dec 11:52). All three are published now; the apps find the update
  within 6 h (the Mi Box still needs one manual install).

Commit messages: one line in the project's style ("Area: what, in user
terms"), ending with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## 4. How the user wants you to work (important)

These are standing rules from the user, also kept in Claude's memory
(`~/.claude/projects/-home-twan/memory/`):

0. **Never change a password, key or login unless the user explicitly says so**
   (the user, 11 Dec): not on the Pi, srv01, the TV, the website accounts or any
   service; no `passwd`/`chpasswd`/`usermod -p`, no new API keys or tokens in place
   of old ones. When one looks exposed, **tell the user and wait**. On 3 Dec a
   session changed the Pi password on its own, and the new one ended up in the
   Pi's log and the shell history.

1. **Every change goes into all three apps** (webOS, Android, desktop) plus
   the server, with tests. Then **ask which to build**: "webOS / Android /
   Windows+Ubuntu?". Not every change needs every build.
2. **webOS builds: install and launch on the TV right away** (standing OK
   since 1 Dec): `npm run package && npm run install-tv && npm run launch-tv`.
   If the user says they are watching or says stop, ask first again.
3. **Short status updates**: a small table of platform, step, done/⏳ with an
   ETA in local time (CET). No long explanations unless asked.
4. **Never run GUI apps, mpv or screenshot tests on srv01 or the Pi** (not
   even Xvfb). Servers only compile, unit-test and package.
5. **Show uploads to the Pi live**: run `~/bin/upload-progress <file>` in the
   background next to `rsync -q --partial --timeout=60 <file> twan@raspberrypi:/tmp/`.
6. Restart `tv-proxy` only when nothing plays or records, unless the user
   says otherwise (the LG's SS IPTV does not reconnect by itself).
7. Builds on srv01 at low priority; it also serves TV.
8. Answer in plain, short English; the user asks "eta?" often.
9. **Keep HANDOVER.md current** (see the top), including the Versions
   table; not every build gets published.
10. **Big changes also update the website** (`site/`, see `site/README.md`):
   a new feature, screen, theme, platform or setup step changes the landing
   page, the setup guide (`site/setup.html`) and, when the TV looks different,
   the screenshots (`site/tools/shoot.js`, on the workstation, never on srv01
   or the Pi). A change to installing or the first run (`deploy/install.sh`,
   `app/setup.py`) always updates `site/setup.html` in the same commit.

## 5. Architecture

### Server (`app/`, Python 3, aiohttp, SQLite)

- `main.py`: the aiohttp app, the IPTV playlist/stream proxy, startup of
  background tasks (EPG import, recorder hooks, `rec_tips.run_daily`, TMDB
  warm-up …); background tasks are cancelled on shutdown.
- `app_api.py`: the App API under `/api/app/v1`; modules register their
  routes here (`ratings`, `taste`, `taste_talk`, `taste_ask`, …).
  Patterns used everywhere:
  - `_who(request)`: the viewer id, or `-profile_id` for a family profile;
    per-person data is keyed by it.
  - `_run(db_path, fn, *args)`: runs DB work in a thread (row factory set).
  - error answers are JSON `{"error": "CODE"}`.
- `stores.py` (viewers, allowed channels), `epg.py` (+ `epg_auto.py`, the
  Turkish sources), `recorder.py`, `autorecord.py`, `streaming.py`,
  `sharing.py` (one provider stream per channel, shared), `stream_slots.py` (**N provider streams
  at a time**, see below), `media.py` (srv01 media
  service), `errors.py` (app error reports), `family.py` (profiles, PIN),
  `admin*.py` (the web admin).
- `today.py`: the Today screen (greeting, usually on now, new episodes,
  films tonight, best film of the day, **record_tips**). It also has **the
  matches of today** (see below).
- `fixtures.py`: **the football fixtures from the internet** (ESPN's public
  scoreboard, `site.api.espn.com/apis/site/v2/sports/soccer/{slug}/scoreboard`,
  no key; the Formula 1 from `…/sports/racing/f1/scoreboard`). Table
  `app_fixtures` (competition, home, away, kickoff, state `pre|in|post`,
  goals). `run_daily()` refreshes them every 15 min (the live state changes)
  and the F1 races once an hour. `same_team()` matches our club names with
  ESPN's (`Inter` = `Internazionale`, `Amedspor` = `Amed SFK`); `match_fixture()`
  finds the fixture of a match in the guide (the closest kickoff).

**N provider streams (12 Dec, `app/stream_slots.py`, docs/API_SPLIT.md).** The provider used to give one
stream at a time; the server now counts "slots". Configured per connection in the admin page
(Connections → Edit → **Streams**): extra logins (a second line of the same provider; stored in
`connections.extra_logins`, the URLs get the other user/password) and "streams per login"
(`connections.streams_per_login`). Slots = per login × (1 + extra logins). With 1 slot nothing changes
(the server never refuses; the provider decides). With 2+: two different channels at once (split
screen, live + recording, two recordings), a third is refused (503 `STREAMS_BUSY`), a recording ends the
newest viewer stream, `conflicts.py`/`autorecord.py`/the recorder/the media relay use the capacity.
`GET /api/app/v1/streams/status` says what uses them.

**The matches of Today** (`app/today.py`, the feature of 3 Dec evening):

- one entry per match, **only the live one**: a rerun of a match that was
  played before is not shown (the first airing in the guide history must be
  today) and a match that is over is gone (the fixture says `post`, or the
  guide's end time has passed);
- the competition comes from the **title** (the guide names it), else from
  the **fixture** (ESPN), else from the **teams** (same league), else from
  the **channel** (the Turkish guide does not name it);
- the competitions you want to see are **your choice** (per person, table
  `app_leagues`, `GET`/`PUT /leagues`): the default is the Turkish and Dutch
  competitions and the three European ones (Süper Lig, Türkiye Kupası, Süper
  Kupa, Eredivisie, KNVB Beker, Johan Cruijff Schaal, Champions League, Europa
  League, Conference League); the European top leagues (Premier League, La
  Liga, Serie A, Bundesliga, Ligue 1) are a choice. The matches of the
  national teams and the ones we could not place are always there;
- `national_highlights`: the highlights of the Dutch and Turkish national
  teams (a row of their own in the apps);
- the Formula 1 shows the practices, the sprint, the qualifying and the race
  of this weekend (the reruns of the races before it are gone).
- `tmdb.py`: TMDB lookups with a cache table: `known()`, `fresh()`,
  `store()`, `bulk()`, a warm-up `todo()` loop (now also
  `rec_tips.todo_items`). `movie_json` gives poster, year, genres,
  `language` (original_language) …
- `assistant.py`: Ask Berrie, an Ollama Cloud chat model (`/api/chat`, key
  and model per viewer from `assistant.get_config`) with tools (guide,
  record, play, web search); it gets liked/disliked films with their
  " - why: …" notes and `rated_after_watching`.
- `recommend.py`: the films that go with the ones a person watched. The rows are now **one** row: "Berrie advises
  to watch this" (the films of the liked and the watched titles together). `similar()` + `GET /suggestions?title=&year=`
  give the films that go with a film that just ended (shown in the rate question).
- `taste_note.py`: **the why-note counts**: the note of a like/dislike is read by Berrie's model (the viewer's Ask
  Berrie key) and turned into steering (genres, people, decades, languages, the length, and topics like "heist");
  kept per note (table `taste_note_steer`), so taking the vote back takes the steering with it. `effective()` = what
  the person said + what the notes say; `choose()` counts the topics (in the film's description) and the length.
  Without a model a small word table does the obvious things (a genre that is named, "te lang").

**Berrie picks / taste (the feature worked on most recently):**

| File | What |
|---|---|
| `taste.py` | table `taste_votes` (who, tmdb_id, vote, note, at). `GET /taste` gives a round of 10 cards; `PUT /taste/{id}` `{vote, note?}` (`like`, **`superlike`** (counts twice), `dislike`, `unknown`); undo. `choose()` picks films from a pool scored by **what they said** (`said_fit`, ×3: the genres, the decade, the language, the people, the topics, the length), **what it learned** (`taste_match.fit`, ×2: the films like the ones they liked, minus the films like the ones they refused), the votes (×0.8), the year fit and the Talk steering, plus exploration. A liked genre is never pushed below -0.2 by a few dislikes. Every 3rd round is a question round from `taste_ask` instead. The response has `cards`, `theme` (null or the question round), `steer` (summary for "You told Berrie: …"). Table `taste_shown`: the films of a round, so the next round brings new ones. |
| `channel_check.py` | **the health check of the channels**: at night (01:00-05:00, when nobody watches) every channel of the app's list is tested (does the provider answer, how fast, MPEG-TS or HLS, how many qualities); the ones that failed are tested again during the day (a batch of 10 every two hours). It never runs while the TV watches (`stream_hub.count()`, any held stream slot) or a recording runs (`recordings.status='recording'`) — it would take a provider stream. The result goes into `channels.last_check_at/ok/ms/msg` (the admin page shows it). The admin page's "Test" button uses the same code. |
| `taste_match.py` | **what it learned**: the similarity between two films (the genres, the director and the cast, the decade, the language, the words of the description, the length) and the fit of a candidate: like the films they liked (up), like the films they refused (down). `learned()` builds it from the votes (a super like counts twice). The films come from the table of `app/films.py` (numbers, not strings: the genres are a bit mask, the people and the topic words are ids) → the matching is arithmetic, not sets of strings. |
| `films.py` | **the films of the provider in one short row each**: `provider_movies` (the whole M3U of the provider: 58 716 movies, our channel, the genre of the group, the poster) and `films` (the ones we know the TMDB id of: the genres as a bit mask, the people and the topic words as ids, the decade, the language, the length, the rating, how famous it is). `run_importer` reads the provider's file (`/var/lib/tv-proxy/provider.m3u`, 76 MB, downloaded once) every six hours and **only adds what is new**; `run_searcher` looks the films up on TMDB (300 a round) so the table grows. The voting pool is that table (all the provider's movies, not only the ones in your playlist); the watch button is only there when the channel is in your playlist. |
| `taste_talk.py` | **Talk to Berrie**: `POST /taste/talk {text}` → the model (format json) returns a steer patch; `merge()` keeps per person: genres more/less, years, people/avoid_people, languages/avoid_languages, notes, decades; films the person names are looked up on TMDB and stored as votes. Table `taste_steer`. `DELETE /taste/steer` forgets. `steer_boost()` adds actor ±1, language +0.6/-0.8, decade +0.5/-0.7 to the film scores. 503 `ASSISTANT_OFF` without an Ollama key. |
| `taste_ask.py` | **Question rounds**: kinds actor, genre, language, decade in turn (`kind_for`). Cards look like film cards with `ask`, `key` and a negative `id`. Actors from TMDB `/person/popular`, language cards from discover. `PUT/DELETE /taste/ask/{kind}/{key}` → `apply()` changes the steering. Texts in `TEXT`/`LANG_NAMES` (nl/en/tr). |
| `ratings.py` | **Rate after watching**: table `watch_ratings`; `GET /ratings`, `PUT/DELETE /ratings/{film\|recording}/{id}` `{vote: like\|dislike\|skip, note?, title, year, tmdb_id}`; a known film also becomes a taste vote. |
| `rec_tips.py` | **Recording tips**: every day 05:00 local, per viewer, programmes in the coming 7 days' guide that match earlier recordings ("again") or are TMDB recommendations of them ("alike"). Table `rec_tips`; served in Today as `record_tips`. |

### Android (`android/app/src/main/java/uk/berrie/tv/`)

- `data/`: models (`Models.kt`, kotlinx.serialization, snake_case names),
  `Api.kt` (OkHttp; **the whole exchange runs on Dispatchers.IO**, see the
  Mi Box crash history in STATUS), `AppState.kt` (app-wide state),
  `Picks.kt` (Berrie picks state and logic, UI-free and unit-tested),
  `Rate.kt`, `TvLogic.kt`, `Assistant.kt`, `Family.kt`, `I18n.kt` +
  generated `I18nRows.kt`.
- `ui/phone/` (phone screens, e.g. `PicksScreen.kt` with the Why and Talk
  dialogs), `ui/tv/` (Android TV screens, D-pad), `ui/common/`.
- `player/PlayerActivity.kt`: the Media3 player, rate-after-watching dialog,
  the on-screen TV buttons (▲ shows them, hidden after 10 s).

### Desktop (`desktop/`)

- **Shares the Android data code**: `desktop/build.gradle.kts` task
  `syncShared` copies a list of files (`Models.kt`, `Api.kt`, `Picks.kt`,
  `Rate.kt`, `I18nRows.kt`, …) from `android/` at build time. **A new shared
  data file must be added to that include list**, or the desktop build
  fails with "unresolved reference".
- Its own UI in `desktop/src/main/kotlin/uk/berrie/tv/desktop/`
  (`Main.kt`, `DesktopState.kt`, `PicksScreen.kt`, `TodayScreen.kt` …).
- mpv plays inside the window (`Mpv.kt`, `--wid`). **Compose cannot draw on
  top of mpv**, so player overlays are bars below the picture (e.g. the
  RateBar).

### webOS (`webos/app/`)

- `js/app.js` (all screens, the player, OSD, picks), `js/logic.js` (pure
  logic), `js/nav.js` (remote focus), `js/i18n.js` (the **master**
  translation table), `css/app.css`, `appinfo.json` (version).
- Must run on Chrome 79: no `?.`, `??`, flex `gap` … (`npm run check`).
- No text input UX on the TV, so Why/Talk exist only on phone and desktop;
  the TV shows the steering line read-only.
- `js/emulators.js` + `js/vendor/jsnes.js`: the NES emulator that runs the
  family's own game ROMs on the TV (section 8). `js/nav.js` does not see the
  game: the game screen takes the keys itself.

### Translations (en / nl / tr)

`webos/app/js/i18n.js` is the source; Android/desktop rows that the webOS
app does not have live in `android/scripts/i18n/*.tsv` (`android-*.tsv`,
`desktop-ui.tsv`). Generate and check:
```bash
python3 android/scripts/i18n/gen.py          # writes data/I18nRows.kt
python3 android/scripts/i18n/gen.py --check  # fails if out of date
```
A webOS row wins over a TSV row with the same English text. In Kotlin use
`t("English text")`; server texts are localised in Python (e.g.
`taste_ask.TEXT`).

### Website (`site/`, served at `/`)

Plain HTML/CSS in `site/` (`site/README.md`), served by `app/main.py` (`/`,
`/setup.html`, `/style.css`, `/img/`); `deploy/update-srv01.sh` installs it too.
**`/apps` ("Get Berrie TV", 12 Dec)** is made by the server (`app/site_apps.py`,
no file in `site/`): one card per platform with only what is published —
Android from `/var/lib/tv-proxy/app/latest.json` (version, the day the file was
written, size, the `/dl` button, the QR code of `<public_url>/dl` made by
`app/qr.py`, phone and Android TV steps), Windows/Ubuntu from
`desktop/latest-*.json` (the button is the public `/dl/windows` or `/dl/linux`,
like `/dl`: the user OK'd public desktop downloads on 12 Dec), LG TV "installed by the
admin" (the server does not know the webOS version), and "What is new" from the
`notes` of those files (only the current versions: there is no history).
No JavaScript, no external requests (no Google Fonts on this page), light and
dark. The home page's Download section links to it. Tests: `tests/test_site_apps.py`.

## 6. Build and test

```bash
cd /home/twan/tvproxy-work
export JAVA_HOME=~/Android/jdk17 ANDROID_HOME=~/Android/sdk

python3 -m pytest -q -p no:warnings                       # server (~460 tests)
(cd webos && npm test)                                    # webOS (node + jsdom)
(cd android && ./gradlew -q testDebugUnitTest compileDebugKotlin)
(cd desktop && ./gradlew -q test)
```
Use `python3`, not `python`. webOS tests: `test/helpers.js` gives `boot`,
`settle`, `key`, `button`; the fake server records `calls` (method, url,
parsed body). In jsdom `video.paused` is always true.

## 7. Release recipes

Version scheme: Android/desktop `2026.12.N` (Android `versionCode` = N) in
`android/app/build.gradle.kts` and `desktop/build.gradle.kts`; webOS
`1.N.x` in `webos/app/appinfo.json`. Raise the version for every build.

### webOS (to the TV)
```bash
cd webos && npm run package && npm run install-tv && npm run launch-tv
```
If install fails: the TV is off, or developer mode expired (user extends it
in the Developer Mode app), or the key changed (`npx ares-novacom --device tv --getkey`).

### Android
```bash
cd android && ./gradlew --no-daemon -q testReleaseUnitTest assembleRelease   # 13-45 min
```
Check before publishing:
- `aapt2 dump badging app-release.apk` → right versionName/versionCode, minSdk 28
- `apksigner verify --print-certs` → digest must be
  `d424fa0b52970c872fed452541a93e4de12d9fed3aa212f0cfcd321a371d70b6`
  (otherwise devices refuse the update)
- copy to `~/Android/releases/tvproxy-<v>.apk`, write `latest.json`
  `{version, code, file, sha256, min_code, notes}`, upload both (with
  upload-progress), then on the Pi:
  `S install -o tvproxy -g tvproxy -m 644 /tmp/tvproxy-<v>.apk /tmp/latest.json /var/lib/tv-proxy/app/`
- verify: `curl -s https://tv.berrie.uk/dl | sha256sum`.

### Desktop (Windows + Ubuntu)
```bash
cd desktop
./gradlew --no-daemon packageDeb
./packaging/finish-deb.sh build/compose/binaries/main/deb/tvproxy_<v>-1_amd64.deb build/release/tvproxy_<v>_amd64.deb
./packaging/windows/build-windows.sh                    # the .exe (NSIS, mpv included)
./packaging/publish.sh twan@raspberrypi "notes…"        # uploads + latest-*.json, prints the install command
```
Then install into `/var/lib/tv-proxy/app/desktop/` on the Pi as printed;
check the sha256 in `latest-*.json` and
`GET /api/app/v1/desktop/latest?platform=windows` (200 with a device token).
The apps check for updates every 6 h.

### The shortcuts (in `~/.bashrc`, the same text in `deploy/iptv-shortcuts.sh`)

`iptv-help` lists them all:

| shortcut | what it does |
|---|---|
| `iptv-deploy` | build and deploy everything (server, TV, Android, desktop) |
| `iptv-deploy-server` / `-tv` / `-android` / `-desktop` | only that one |
| `iptv-deploy-publish` | publish what is already built (no builds) |
| `iptv-deploy-reboot` | deploy the server and reboot the Pi afterwards |
| `iptv-deploy-help` | the options of the deploy script itself |
| `iptv-build-webos` / `-android` / `-desktop` | build one app |
| `iptv-test` | the tests of the server, webOS, Android and desktop |
| `iptv-status` | the versions and what is running where |
| `iptv-log` / `iptv-rec` | follow the log of the server / the recorder on the Pi |
| `iptv-bump` / `iptv-commit` | raise the versions / commit them |

### Everything at once (`deploy/deploy-all.sh`)

One script that deploys everything the user wants to try: the server to the Pi, the
webOS app to the TV, the Android APK and the desktop packages (Windows + Ubuntu).
It raises the versions, builds, publishes and checks (the signing digest, the
download on tv.berrie.uk, the health of the server).

```bash
./deploy/deploy-all.sh                 # everything
./deploy/deploy-all.sh --server        # only the server (the Pi)
./deploy/deploy-all.sh --tv            # only the webOS app (the LG TV)
./deploy/deploy-all.sh --android       # only the Android APK
./deploy/deploy-all.sh --desktop       # only Windows + Ubuntu
./deploy/deploy-all.sh --publish       # only publish what is already built
./deploy/deploy-all.sh --help
```

It never reboots the TV (the LG has no shell; the app is installed and launched
instead). The server is only restarted when no recording is running (the script
says so and leaves the code on the Pi for the next restart). `--reboot` reboots
the Pi at the end (skipped while a recording runs, unless `--reboot-anyway`).
The Pi password comes from `$TVPROXY_SUDO`, else from the user's own
`~/.bash_history` (the script tries the last few), else the script asks for it.

### Server to the Pi (git bundle, fast-forward)
```bash
SP=<scratch dir>; git bundle create $SP/d.bundle 90650ea..feature/media-relay-autorecord
(~/bin/upload-progress $SP/d.bundle) & rsync -q --partial --timeout=60 $SP/d.bundle twan@raspberrypi:/tmp/d.bundle; wait
ssh twan@raspberrypi 'S(){ echo <pw> | sudo -S -p "" "$@"; }; G="git -c safe.directory=/opt/tv-proxy -C /opt/tv-proxy";
  S -u tvproxy $G fetch -q /tmp/d.bundle feature/media-relay-autorecord && S -u tvproxy $G merge -q --ff-only FETCH_HEAD &&
  S systemctl restart tv-proxy && sleep 10 && $G log --oneline -1 && curl -s http://127.0.0.1:8080/health'
```
(Replace `90650ea` with whatever `git log -1` on the Pi shows.) New tables
are created on first use (`ensure()` in each module), so no migration step.
Check the log afterwards: `S journalctl -u tv-proxy --since "-2 min" | grep -iE "error|traceback"`.
Other Pi commands: `S journalctl -u tv-proxy -f`;
`cd /opt/tv-proxy && S -u tvproxy venv/bin/python -m app.cli refresh-epg`.

## 7b. Backups and the Pi watchdog (12 Dec)

**Nightly database backup (on the Pi, by the server itself, `app/backup.py`).** Every night at 04:30 Amsterdam
time a background task in `app/main.py` copies `mappings.db` with SQLite's backup API (one step, in its own thread
at nice 19; WAL writers go on), gzips it to `/var/lib/tv-proxy/backups/mappings-YYYYMMDD.db.gz` and keeps the last
7. Next to it `config-YYYYMMDD.tar.gz` with the small config the server owns (`epg/mappings.json`) and `last.json`
(the last run: time, file, size, database size, seconds, or the error). Files 0640, folder 0750, group `tvproxy`.
**Admin → System** shows "Last backup: date, file, size", the files kept and the next run (a failed run in red).
Needs the deploy (not on the Pi yet).

**Pull to srv01 (`deploy/pull-backups.sh`)**: every night at 05:15 Amsterdam time rsyncs the Pi's backups to
`~/backups/berrie-pi/` (keeps 30 days; no `--delete`), checks the newest with `gzip -t` and `PRAGMA integrity_check`
on a temporary copy (python3's sqlite3: srv01 has no `sqlite3` CLI), logs to `~/.local/state/berrie/backup.log`
(`OK …` / `FAIL …` / `WARN … h old`). **One step for the user** (twan cannot read `/var/lib/tv-proxy`, which is
`tvproxy:tvproxy 0750`): on the Pi run `sudo usermod -aG tvproxy twan` once (adds a group, changes no password);
new ssh logins then get the group.

**Pi watchdog (`deploy/watch-pi.sh`)**, every 5 min on srv01: `https://tv.berrie.uk/health` from outside **and**
`curl 127.0.0.1:8080/health` on the Pi over ssh. States: `ok`, `tunnel-down` (Pi fine, public URL not: cloudflared
/ nginx), `app-down` (ssh works, tv-proxy does not answer), `pi-down` (no ssh, no public URL, srv01 online),
`ssh-down` (public fine, no ssh), `srv01-offline`. State in `~/.local/state/berrie/pi.state`
(`<state> <since> <checked> …`), every change in `~/.local/state/berrie/watch.log`. It sends nothing anywhere.

**Scheduling: systemd user timers, not cron** — srv01 has no cron installed (no `crontab`), and installing it needs
sudo; twan has `Linger=yes`, so user timers run without a login. Units in `deploy/srv01/user/`, installed in
`~/.config/systemd/user/`: `berrie-watch-pi.timer` (`OnCalendar=*:0/5`) and `berrie-pull-backups.timer`
(`OnCalendar=*-*-* 05:15:00 Europe/Amsterdam`, `Persistent=true`). See them: `systemctl --user list-timers 'berrie-*'`;
run one now: `systemctl --user start berrie-pull-backups.service`. (Install again after changing a unit:
`install -m 644 deploy/srv01/user/berrie-* ~/.config/systemd/user/ && systemctl --user daemon-reload`.)
If cron is wanted instead (`sudo apt install cron`), the lines are
`*/5 * * * * /home/twan/tvproxy-work/deploy/watch-pi.sh` and `15 4 * * * /home/twan/tvproxy-work/deploy/pull-backups.sh`
(srv01 is UTC: 04:15 UTC = 05:15 CET).

**The apps notice too**: Android (phone: in the 15-minute `StatusWorker`; Android TV: a small `ServerWatchWorker`)
and the desktop app (every 3 min while it runs) check `<server>/health`. Two failed checks in a row while the device
itself is online (Android: the network is "validated"; desktop: a TCP connect to 1.1.1.1:443 or 8.8.8.8:53) =
one notification "Berrie server is not reachable since HH:MM" (channel "Server status", switch in Settings, default
on; desktop: a red banner + system notification), and when it answers again "Berrie server is back (down for N min)".
The state machine is shared: `android/.../data/ServerWatch.kt` (tests `ServerWatchTest`, `ServerWatchDesktopTest`).

**Restore** (on the Pi, with the service stopped; the user runs these, they need sudo):
```bash
# pick a backup: on the Pi /var/lib/tv-proxy/backups/, or copy one back from srv01 ~/backups/berrie-pi/
sudo systemctl stop tv-proxy tv-proxy-media tv-proxy-recorder
cd /var/lib/tv-proxy && sudo -u tvproxy cp mappings.db mappings.db.before-restore
sudo -u tvproxy rm -f mappings.db-wal mappings.db-shm
gunzip -c backups/mappings-YYYYMMDD.db.gz | sudo -u tvproxy tee mappings.db > /dev/null
sudo -u tvproxy python3 -c 'import sqlite3; print(sqlite3.connect("mappings.db").execute("PRAGMA integrity_check").fetchone()[0])'   # ok
sudo -u tvproxy tar -xzf backups/config-YYYYMMDD.tar.gz -C /var/lib/tv-proxy     # only if the guide mapping is lost
sudo systemctl start tv-proxy tv-proxy-media tv-proxy-recorder
```

**Not backed up**: the recordings (`/var/lib/tv-proxy/recordings`; too big), `/etc/tv-proxy.env` (root's, holds the
secrets: keep your own copy), `setup-code.txt`, the provider's channel file `provider.m3u` and the caches (fetched
again), the published apps (`/var/lib/tv-proxy/app`: rebuilt from git). **On srv01 only, not backed up anywhere**
(the user decides; never copy the signing key around without asking): `~/Android/keys/` (the Android signing key +
`keystore.properties`: without it no update of the installed app is possible), `~/Android/releases/` (the published
APKs), `~/backups/berrie-pi/` itself, `~/.local/state/berrie/`.

## 7c. The partner server: srv01's channels in the household's apps (12 Dec, docs/PARTNER.md)

Two servers, two providers, one stream each, each geolocked: the Pi (provider A, leading: accounts, profiles,
the apps) and srv01 (provider B, Turkish channels, now HLS). With **Admin → Partner** on the Pi (srv01's URL, a name
like "Turkey", a token made on srv01's Admin → Partner) the Pi copies srv01's channels and guide into its own tables
(hidden disabled connection `partner://…`, normal new ids, `partner_channels` maps them), plays them by a **302 to a
signed live link on srv01** (the video never passes the Pi), adds srv01's slots to `/streams/status` (`sources[]`),
and sends recordings of srv01 channels **to srv01** (mirror rows on the Pi, `partner_recordings`; the Pi's recorder,
conflicts, media relay and status ignore them). srv01's own finished recordings join the library of the Pi viewer
with the same name. Background task `partner.run` every 30 s (channels 6 h, guide 30 min). No partner = no change.
Pitfalls: provider B's HLS segments come from another host (the segment proxy now allows a signed address on any
public host); behind cloudflared the segment URLs use `X-Forwarded-Proto`; a player that follows the Pi's redirect
may keep the Pi's `Authorization` header, so a valid signed link now wins over a header token.
**State**: code installed on srv01 (see the Versions table); the Pi needs the deploy, then the user makes the token
on srv01 and pastes it on the Pi (docs/PARTNER.md "Setup"). Apps: the client work follows docs/API_SPLIT.md "Changes".
**Android/desktop 2026.12.42**: shared `data/Sources.kt` (`SourceLogic`: badge 🇹🇷/🇳🇱 or the name, the partner's
name taken from the channel list, `availability`/`pair` per source, `freeLine`, `unsupported`, `liveHls`, `onServer`)
and `ui/common/SourceUi.kt` (`PickRow`, `SourceBadge`, `FreeNowLine`; both in desktop `syncShared`).
`StreamsLogic.check/refused` take the channel's `source`. Android plays a partner channel with an HLS source
(`Players.live`, OkHttp follows the 302); desktop mpv follows it by itself. The server's own source has name "" and
is shown as "Netherlands". Partner recordings (`where: "partner"`) count as server copies (play, delete).
**2026.12.43**: a recording can be a split-screen screen (shared `SplitRec`, `RecPick`, `RecScreen`, `PickTab` at the
end of `data/Split.kt`): the picker has Live channels / Recordings (today's matches first, then the ones still being
recorded, then the most recent; always free, "From the recording: no stream needed"); a live channel that cannot
open says "… · Choose a recording instead" and goes to Recordings (the picker opens there when no channel can).
Android `SecondScreen.openRecording` (a second ExoPlayer from the file, or `/recordings/<id>/live` from the start),
desktop `DesktopSplit.openRecording` (the second mpv, `time-pos` for the position). The split screen also starts
from a playing recording (modes recording/reclive). Seek keys / ⏪ ⏩ act on the selected screen (the one with the
sound); progress saved every 30 s, on close and as watched at the end; "Ended" with Replay / Close (Android a card
over that picture, desktop a bar under the video).

**12 Dec night: the TV's split screen as ONE video** (docs/PARTNER.md "Split screen on the TV"). The LG plays one
`<video>` at a time (a second one turns the first black), so webOS 1.36.0 asks the Pi `POST /split/start` and plays
the one URL it gets; srv01 (`app/compose.py`) makes it: one ffmpeg, VAAPI decode/deinterlace/scale on the HD 630 +
`h264_vaapi` 50 fps (software x264 25 fps when VAAPI fails), the TV's layouts/backdrops/sound, HLS under
`/api/app/v1/compose/<random token>/index.m3u8`; stops after 30 s without fetches; one at a time (`COMPOSE_BUSY`).
The Pi (`app/split.py`) checks the streams per source, makes signed links for its own channels/recordings (srv01
pulls them over `https://tv.berrie.uk`) and passes srv01's own ids for Turkish channels/recordings. Any change
(layout, sound, backdrop, swap, a jump in a recording) = `/split/update` = a new video URL. Android/desktop are
unchanged (two real players). srv01 needs the VAAPI drop-in (installed by `update-srv01.sh`). **To use it**: deploy
the server to the Pi (`ccc7034` or later; srv01 has it), then install webOS 1.36.0 on the TV. Measured on srv01 (TR channel HLS + a 1080i file): VAAPI side+theme 1.07 cores, pip+blur 1.15, software 1.54; ready in ~5 s.

**13 Dec: the live compositor** (docs/PARTNER.md "The live compositor"). The user: "make the input separate from the
output … so 1 channel never drops" and "send both sound streams so switching can go instantly". srv01 now makes the
combined video with GStreamer (`app/gst_compose.py`, its own process per session, JSON lines on stdin/stdout, run by
`app/compose.py` with `/usr/bin/python3` + PyGObject): one output for the whole session (`vacompositor` →
`vah264enc` 50 fps → TS → `hlssink`, the same `/compose/<token>/index.m3u8`), each screen its own pipeline (GPU
decode/deinterlace/scale, pictures handed over in GPU memory, sound via `interaudio`), swapped or re-opened on its
own with "Loading…"/"Reconnecting…" in its half and backoff (1→10 s); layout, backdrop and the mix change live; three
sound tracks (mix `mul`, screen 1 `qaa`, screen 2 `mis`). `TVPROXY_COMPOSE_ENGINE=auto|gst|ffmpeg` (auto = GStreamer
when the probe finds the elements; GPU fails → software, GStreamer makes nothing → the ffmpeg way, all in the same
compose and URL). The Pi's `/split/update` passes `inplace`, `seek`, `tracks`, stable `key`s for its signed links, and
lets the TV's own combined channels make way. webOS 1.38.0 asks `inplace` when srv01 says `live: true`, keeps the
`<video>`, and switches the sound with `video.audioTracks` when it lists 3 tracks (else srv01 changes the mix).
**Measured on srv01** (13 Dec, as tvproxy in the service's sandbox, VAAPI, TRT 1 live over srv01's `/live` + a
recording; the last run on the installed `bb2edcf` with TRT Spor): ready in 5.3–6.0 s; CPU 0.67–0.73 cores (side +
theme), 0.48–0.72 (pip + blur), was 1.07 with ffmpeg;
swapping screen 2 (another recording), the layout/backdrop/sound change and a jump in screen 2: segments every
2.0 s (1.8–2.2), none missing, no video timestamp gaps, the media sequence went on (1 → 22), each segment H.264
1920x1080 50 fps + 3 AAC tracks with their languages; the mix track follows the chosen sound (checked by the tone
of test sources). **Provider B pitfall** seen with TRT 1 in three runs (and already on 12 Dec in the log, with
ffmpeg too; not with TRT Spor: 8 refreshes, all 200): srv01's `/live/<slug>.m3u8` playlist refresh (every 10 s)
gets `403` from the provider after ~30–40 s and for a while after that (ffmpeg gave up after 42 s on the same URL);
the compositor shows "Reconnecting…" on that half and retries while the other half and the output go on. The fix belongs in srv01's HLS
proxy (reuse the provider's playlist session instead of a new request per refresh): open item.
**To use it**: srv01 has `bb2edcf`; deploy the server to the Pi (`bb2edcf`, for `inplace`/`seek`/`tracks` and the
channel make-way; an older Pi just gets new URLs as before), then build and install webOS 1.38.0.

**13 Dec, review fixes (9)**: a replacement is ready only when its screens play (else `kept`); a restarted worker's
segments go on numbering (`r<run>/` folders, the TV's playlist rewritten with a discontinuity, not back to `s00000`);
a recording's seek waits for its first picture and counts only when it worked (`pos` in the event); the backdrop is
pushed once the output runs; the fallback GPU → software → ffmpeg fits the wait (10 s per mode, +15 s grace) and a
GStreamer that made nothing rests 10 min; the Pi lets the TV's channels make way only for an in-place update to a
live video. webOS 1.38.0 (same version, still not built): another channel/recording on screen 2 is an in-place
update (`comboScreen2`, never `/split/stop` + `/split/start`), a jump that fails or is kept is asked again, and a new
URL clears the "Loading…" halves. **Checked on srv01** (`6cbdc2c` installed, as tvproxy in the service's sandbox, VAAPI, the
Pi's request shape: URL inputs with a new signed link per call and a stable key, `inplace`, `seek` on screen 2): ready
in 6.1 s with both screens playing; swapping screen 2 (TRT Spor live on screen 1, one recording for another) sent the
worker one `input` for slot 1 only (screen 1 not opened again); killing the worker: run 2 in the same compose, the TV's
playlist went on (segments 0 → 18, none missing, media sequence 0 → 13 always up, a discontinuity at the restart).
Not reproduced on GStreamer 1.26.6: the backdrop pushed while building was dropped (it showed); fixed anyway.

## 8. Open items (also see docs/STATUS.md "Open items")

1. ~~Deploy the work of 3 Dec (evening)~~ **done**: the server is on the Pi
   (`e74f098`), webOS 1.26.1 is on the TV, Android 2026.12.28 and desktop
   2026.12.28 are published on the Pi, and all the code is on GitHub.
2. **(Works again, 12 Dec: the Pi log shows the TV's PUT /leagues 200 on 5, 8 and 10 Dec; since 1.31 the chips also filter "Games of today". Ask the user to confirm.)** ~~The competition switches on Today do not work on the TV~~ (the user, 3
   Dec evening): the chips above "Matches today" do nothing when you press
   OK. Maybe the same on the Android and desktop apps. The server works (the
   choice is saved in `app_leagues` and `/today` follows it), so it is the app
   that does not react. Also in `docs/STATUS.md` as open item 1.
3. **Deploy the server to srv01**: its own tv-proxy is behind (checkout
   `/opt/tv-proxy-src` at `767558e`, 30 Nov era). `deploy/update-srv01.sh`
   pulls from the Pi (which is now at `e74f098`) and rsyncs `app/` into
   `/opt/tv-proxy`; it skips the restart while a recording runs.
4. **Provider B playlist 403s** (13 Dec, HANDOVER 7c): srv01's `/live/<slug>.m3u8` for the HLS provider makes a new
   provider request on every playlist refresh; after ~30–40 s the provider answers 403 for a while, so a Turkish
   channel in the combined split screen (and any long HLS viewer through srv01) drops and reconnects. Reuse the
   provider's playlist session in srv01's HLS proxy. Also: build/install webOS 1.38.0, deploy `bb2edcf` to the Pi,
   and check on the TV whether `video.audioTracks` lists the 3 tracks of the combined video.
5. Older items still open: Mi Box manual update and Wi-Fi, desktop apps
   never tested on a real PC by the user, USB download location (Android),
   S Sport/TiviBu guide (favourites + refresh-epg), Exxen guide unreachable,
   back up `~/Android/keys/`.
5. Ideas noted, not built: **movie night** (several people swipe, show the
   matches); see memory `idea-swipe-taste-profile`.

## 9. Pitfalls already met

- Desktop "unresolved reference" after adding a shared Kotlin file → add it
  to `syncShared` in `desktop/build.gradle.kts`.
- OkHttp response closed on the main thread → `NetworkOnMainThreadException`
  on Android 9; keep all network work in `Dispatchers.IO`, post-login work
  `NonCancellable`.
- `PhoneActivity.onCreate` must call `super.onCreate()` before handing over
  to the TV UI.
- Admin form CSRF: the body can only be read once; `check_csrf` caches.
- Guide sources (Digiturk) need a browser User-Agent.
- `tests/test_today.py::test_today_shape` lists Today's keys; add new keys
  there.
- Ollama answers sometimes come wrapped in ``` fences; `taste_talk.ask_model`
  strips them.
- webOS: `?.`/`??` break the TV (Chrome 79); `npm run check` catches it.
- `~/bin/upload-progress` never exits: it keeps drawing the bar and blocks
  the shell. Run it detached (`setsid nohup ~/bin/upload-progress <files> >
  /tmp/up.log 2>&1 &`) and stop it afterwards with
  `pkill -f "[u]pload-progress"` (the brackets, or pkill kills its own
  command line and the call hangs).
- **The guide lies about the end times** (a match of 105 min ends 30 min
  early in the guide) → the old "the match must last 45 min" filter is gone;
  a match that is over is now decided by the fixture (ESPN) or by the guide's
  end time.
- **The guide repeats every match** (the live one and two reruns) and it
  repeats it for days → a match is shown only when its **first airing in the
  guide history is today**; the history is kept 21 days now
  (`app/epg.py: KEEP_DAYS`, it was 1 day). The history grows ~1 day per day,
  so the old reruns are only gone after a few days.
- The guide does not name the Turkish competition → the channel says which
  one it is (`app/today.py: CHANNEL_COMPETITIONS`: A Spor = Türkiye Kupası,
  beIN Sports 1/2 = Süper Lig, beIN 3 = Premier League, beIN 4 = Ligue 1,
  TRT TabiiSpor = Champions League).
- The Dutch guide names the competition ("Voetbal: KNVB-beker …", "LaLiga: …",
  "DFB-Pokal: …", "Coppa Italia: …") → **the name in the title wins** over the
  league of the teams.
- ESPN's Turkish league coverage is incomplete (a few matches a day) → the
  Turkish matches fall back to the channel; everything else comes from ESPN.
- ESPN answers 403 for `api.sofascore.com` and `thesportsdb.com` from this
  network; ESPN's own scoreboard works.
- **The Pi is slow** (an SD card and a small CPU): `/today` took 20 s and the
  TV gave up after 20 s, so the page never came. What made it fast:
  - the club names are found with **one regex** (`_TEAM_RE`), not two
    hundred patterns per title;
  - the channels of the viewer are filtered **in Python**, not with
    `json_each()` over thousands of ids in the SQL (ten seconds!);
  - the guide titles are remembered (`_PARSE_CACHE`);
  - the matches, the films of tonight, the best films and Berrie's advice are
    **kept** (5 minutes, the best films 15) and a background task
    (`today.warm_today`) keeps them warm — it builds the page for every
    viewer and profile, in a **thread** (in the event loop it blocked every
    request for 20 s);
  - the recording marker is always added fresh (it is not in the cache).
- The provider's channels are **MPEG-TS**, not HLS (only some are a playlist) → a
  check that only understands HLS says "not a stream" for a channel that works.
- The channel's `upstream_path` can be **absolute** (`http://cdn-rocketstream…/12345`)
  → the URL is that one, not base_url + path (the admin page's "Test" button got this
  wrong too).
- **The provider's M3U has 58 716 movies** (267 936 entries) and only 40 506 of
  them are in our channels table; the rest are added by the importer. The
  `tvg-ID` is empty and the modern poster paths do **not** contain the TMDB id
  (they are a hash), so the films are matched to TMDB by their **poster** (the
  provider uses the same poster file) and, for the rest, by a TMDB search.
  The provider's file is IP-bound: only the Pi can fetch it.
- The keys of the caches must be the same as the request uses: the person is
  the **account id** (`app_api._who`), the scope is `viewer|account`
  (+`|p<profile>`). Two bugs here kept the cache empty: the variable `key` was
  reused for the match groups, and the warm task used the viewer's
  `account_id` (null) instead of the account of its device.
- **Only the phone downloads** (the user, 5 Dec): the Android TV app and the
  webOS app have no download button and the desktop does not download at all
  (it is a player). The phone's download lands in its own storage and is
  played from there, so it works offline.
- The **Adult videos the Pi downloads** are copied to srv01 by the nightly
  `tv-recordings-sync` (into `/mnt/data/adult/`, the six newest stay). The
  rrsync key allows **one folder per key**, so the adult folder has its own
  key (`~/.ssh/tv_adult_pull` on srv01, `rrsync -ro /var/lib/tv-proxy/adult`
  on the Pi). The home media service only serves `/mnt/data/tv/rec`, so the
  adult videos never appear in the normal film list.
- **Never restart the Pi while a recording is running** (the user, 5 Dec): the
  recording stops and the file is left half written. Check
  `ps aux | grep ffmpeg` (or the `recordings` table) before a restart.
- On the Pi, `sudo` locks the account after a few wrong tries ("Sorry, try
  again"): wait a few minutes, and never send the password through a command
  line with quotes that the shell eats (`sudo -S -p ""` and a pipe).
- **A recording that is over must not block the TV** (the user, 5 Dec): while
  the parts of a finished recording are joined (minutes for 2 GB) the status was
  still `recording`, and the media service then refused the timeshift of *every*
  channel ("this channel is being recorded"). Now the status becomes
  `processing` as soon as ffmpeg is done (the provider's stream is free then)
  and a recording that claims to record while nothing runs is cleared. A
  recording that overruns its end time (the F1 does) still blocks until ffmpeg
  is really done.
- The **download of an adult video** is three things that all have to work:
  the Pi fetches it (`POST /adult/download/<id>`, the state and the byte
  counter come from `GET /adult/download/<id>`), the app asks for a signed
  link (`GET /media-link?path=/adult/file/<id>`, **with the Adult key**),
  and the download manager pulls the file from that link (the link is
  signed, so it needs no key).
- The **Adult key** (`X-Adult-Key`) must go with **every** request of that
  section, also when it is asked for through another path: the media link of a
  file is `/media-link?path=/adult/file/<id>` (the path is url-encoded there).
  The app only sent it when the path started with `/adult`, so the download
  ended with "the Adult section is locked" from the server.
- The **download of a video of the Adult section** is a job of the **AppState**
  (`startAdultDownload`), not of the screen: in the screen it died when you left
  it, so the phone never got to the file. The server logs a failed download
  (`adult-download-failed`).
- **Never reboot the Pi or the TV** (the user, 7 Dec): restart the *services*
  instead (`systemctl restart tv-proxy`), and only when nothing plays or
  records.
- **Do not touch the TV without being asked** (the user, 8 Dec): the webOS app
  is *built* (`npm run package`) but not installed or launched. The deploy
  script does the TV when it is not told otherwise: use
  `deploy/deploy-all.sh --no-tv`.
- A radio recording **has a stop time**: an hour is the standard
  (`RADIO_STANDARD_SECONDS`), and the user can stop it sooner with
  `POST /recordings/{id}/stop`. The recorder looks at the end time every 10 s
  (`app/recorder.py:_stopped`) and stops ffmpeg, joins the parts and keeps
  the file. Without an end the recording ran until it was stopped
  (`RADIO_UNTIL_STOPPED`, 30 days, still possible with `until_stopped: true`).
- The **recorder is a service of its own** (`tv-proxy-recorder`), so
  `systemctl restart tv-proxy` alone leaves it with the old code: the
  deploy script restarts all three (`tv-proxy`, `tv-proxy-media`,
  `tv-proxy-recorder`).
- **A radio recording has no channel**, so the `recordings` table got a
  `radio_id` column — and the **foreign key on `channel_id` had to go**
  (SQLite cannot drop one, so `app/stores.py:_rebuild_recordings` copies the
  table into a new one and renames it; the rows keep their ids). A radio
  recording also does **not** take the provider's connection: it has its own
  stream, so it runs next to a TV recording (`app/conflicts.py` and
  `app/media.py` skip the radio rows when they look for a clash).
- **Every ffmpeg run starts its clock at 0**, so when the recorder had to
  start it again (the stream dropped) the parts each began at 0: the
  recording's own timestamps were wrong and a three-minute radio recording
  showed as nine seconds. The next part now gets `-output_ts_offset` with
  the time already in the file (`app/recorder.py:_media_seconds`).

- The Pi sudo password is not in this file, but it is in the user's own
  `~/.bash_history` (`sudo -S` lines). It works for the Pi from srv01.
  **Changed on 3 Dec:** the old password was in the git history (three old
  commits) and the GitHub repo is **public**, so it was exposed; the Pi's
  password is now a new one (in `~/.bash_history` ✓). The old commits are
  still in the history on GitHub — purge them with `git filter-repo` if that
  matters, and never put a password in a file that is committed.
- To test the public App API (`/api/app/v1/...`) you need a **device**
  token: those live in `app_devices` (only a sha256 hash is stored), so a
  token from `api_tokens` (the management API) gives `INVALID_TOKEN`. For a
  check, insert a row into `app_devices` with the `account_id`/`viewer_id`
  of an existing device and your own `token_hash`, then delete the row
  again. `api_tokens` tokens are for the management API only.
- `packaging/publish.sh` uses `scp` and leaves the files in the Pi's
  `/tmp`; an earlier run's leftovers there make `upload-progress` show
  100 % at once, so check the file dates on the Pi before trusting the bar.
- The hourly EPG refresh on the Pi reports `errors=2` for `NL: Viaplay TV`
  and `TR: A Spor 4K` (PermissionError); the other 67 channels map fine.
- The Android app downloads the new APK (the Pi's journal shows it: GET
  /app/download/... 200) but the install on the device did not go through
  (3 Dec, the user). The APKs themselves are fine (badging, minSdk 28, the
  signing digest d424fa0b…d70b6, the sha256 of the download matches). So it
  is the device: "install from unknown sources" is not allowed for the app
  (the app says "Allow Berrie TV to install updates, then try again"), or the
  Mi Box's Wi-Fi drops the download (see the Mi Box in the open items).

## 8. The games: the family's own ROMs (14 Dec)

The TV plays the game **itself**: the ROM is only a file on the server, the
emulator runs in the webOS app on the TV (webOS 6 / Chrome 79).

- **Upload**: Admin → Games (the admin page `app/admin_games.py`), or the
  app API: `POST /api/app/v1/games` (owner/admin; a multipart form with the
  file part `rom`, or the raw body with `?filename=`). `GET /games` lists
  them, `GET /games/{id}/rom` gives the file, `DELETE /games/{id}` removes it.
- **What is accepted** (`app/roms.py`): NES (`.nes`), SNES (`.sfc`, `.smc`),
  Game Boy (`.gb`, `.gbc`); up to 8 MB each, 256 MB in total. The file is
  checked: the iNES header, the SNES header (LoROM/HiROM) or the Nintendo logo
  must be there. The bytes live in `TVPROXY_ROM_DIR` (default
  `/var/lib/tv-proxy/roms`), the details in SQLite (`roms`).
- **The emulator** (`webos/app/js/emulators.js`): a registry of cores, one
  per system. **NES works** (jsnes 2.0.0, vendored in
  `webos/app/js/vendor/jsnes.js`, MIT). SNES and Game Boy have no core yet:
  the app says "This game does not run on this TV yet" and the game is not
  started.
- **The input**: the remote's keys (OK = A, red = B, green = select, yellow =
  start, the arrows = the d-pad), a gamepad if the TV hands one to a web app
  (the Gamepad API), and the Bluetooth HID service of the community app
  "GamePads" (`luna://com.superd22.bluetoothhid.service3`, method
  `web/keydown`: the raw Linux input events, mapped to the buttons). The
  Xbox controller is paired with the **TV** (that is the only way on webOS 6:
  the TV's own settings have no gamepad option, and the app's Gamepad API
  does not work in webOS web apps — see the open item below).
- The games are on the menu of the TV app (**Games**, 🎮) and in the app the
  game screen takes over the picture (a canvas, like the radio does).
- **Pairing a controller with the TV is in the app itself** (Settings → The
  controller → Pair a controller): the app calls webOS's own
  `com.webos.service.bluetooth2` (device/getStatus, adapter/discover,
  adapter/pair) - the same calls the community app "GamePads" makes - so no
  third-party app has to be installed.  The screen also shows how many
  controllers the browser itself sees (`navigator.getGamepads`): on webOS 6
  that is 0, the Gamepad API does not reach web apps, so a controller that is
  paired has to come in through the HID service
  (`com.superd22.bluetoothhid.service3`, method `web/keydown`), which needs
  that community app (and root).  The pairing alone does not give the buttons
  to a web app on webOS 6.
  **The pairing screen is the place to look**: it shows the devices the TV
  knows, how many controllers the browser sees by itself, and the last key
  the TV sent (the remote and a controller both come in as keys).
- **A controller is for the game only**: its buttons are read by the emulator
  (`app/js/emulators.js`) and mean something while a game is on.  It does
  *not* drive the app: a controller that jumps a channel or leaves the game
  while playing is worse than no controller at all.  (An earlier version made
  every button a key of the app; taken out again on the user's word.)
- **The emulator is a libretro core in WebAssembly** (FCEUmm for the NES,
  Snes9x for the SNES), built from retro-wasm-cores and put in one file with
  the .wasm inside it (`webos/app/js/vendor/fceumm.js`, made by
  `webos/scripts/vendor-retro-core.js`; the app runs from file:// and cannot
  fetch a .wasm).  FCEUmm needs 0.6 ms a frame where jsnes needed 2.4 ms, so
  the NES runs at 60 frames a second on the TV - the NES needs exactly that,
  with jsnes the game played at 63% speed.  It also has real save states
  (14 KB instead of 1.25 MB of JSON).  jsnes stays as the fallback for a ROM
  the core does not take (the core is strict about the ROM header; the app
  tries a few headers first: the mapper and the mirroring).  The core that
  runs is named in the line under the game ("FCEUmm" or "jsnes"), so a fallback
  is never silent.  The wasm is built with -sMIN_CHROME_VERSION=79 (and -mno-multivalue
  -mno-extended-const): Chrome 79 (webOS 6) knows the wasm features only up to
  reference-types.  The emscripten glue also uses "||=" (Chrome 85) and the
  vendor script rewrites it; **the app could not even parse the file** on the
  TV, so the core never started and the JavaScript emulator took over without
  a word.  check-compat.js now knows the logical assignments, so that cannot
  pass the build again.
- **The game has its own clock** (60 frames a second), not the picture's: a
  slow screen must not make the game slow, and the keys must not wait for the
  screen.  The frame rate is shown in the line under the game ("38 fps"), so
  the speed on the TV can be seen.  jsnes needs about 2.4 ms a frame on this
  server; the TV's CPU is about 9 times slower, so the game runs at ~38 fps
  there (the NES wants 60, so the game is a bit slow).  The loop must not
  chase the frames it missed: that only makes the CPU hotter and the picture
  slower (found on the TV).
- **The save state** of a game: rewind (412) saves it, forward (417) loads it.
  The state (the CPU, the picture and the sound) is ~1 MB of JSON, kept in the
  TV's storage per game; the games page shows "a saved game" on the card.
- The games page shows the **cover like the films** (the same poster cards)
  and the **story of the game under it** (not while the game is running).
- **Live TV next to the game**: the red key puts the channel on the right
  half and the game on the left (the game is a canvas, the channel is the
  video: the LG plays one video, so the two halves are one video and one
  canvas).  CH+/CH− zap the channel while the game is on; the info key takes
  it off again; Back leaves the game and the channel keeps playing.
- **The keys** are remappable: Settings → Game controls, **or from inside the
  game** (the blue key opens the list of the actions over the game: OK picks
  an action, then the next key press becomes that action; the arrows move in
  the list, Back closes it).  The keys of the game are the keys of the app,
  so the controller uses the same table.  Choose an action
  (A, B, select, start, the directions) and press the key that should do it.
  The remote's keys, the buttons of a gamepad (the Gamepad API) and the
  buttons of a Bluetooth controller (the HID service) each have their own
  table; the tables are kept on the TV (localStorage, `gameKeys`).
- **The cover and the story** are looked up when a game is uploaded
  (`app/rominfo.py`): the box art and the maker and the genre from
  nesfiles.com, the summary (the story) from Wikipedia.  The cover is kept
  next to the ROM (`cover-<id>.jpg`) and the app shows it on the card and the
  story on the game screen.  A game of the family is in neither of them: then
  there is no cover and no story, and that is fine.
- Three things the jsnes 2.0.0 emulator needs (all found on the TV, not in the
  test): the class is called `NES` (not `Nes`), the picture it writes is
  `0x00RRGGBB` where a canvas wants `0xAABBGGRR` (and opaque) - without that
  the game runs but the screen stays black, and a key that is pressed and
  released between two frames is not seen at all (the emulator reads the keys
  once per frame): a press is now remembered for one frame (`tapped`).
