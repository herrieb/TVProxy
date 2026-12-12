# TVProxy: status on 30 November 2026

What runs where, what was built today, what has been tested and what is still
open. Written from the repository, the published files and the servers
themselves (not from memory). Update it when something changes.

**Work in `/home/twan/tvproxy-work`** (on srv01). The earlier work tree in the
session scratchpad under `/tmp` is no longer used. How-to's (publishing the
apps, deploying the server, the webOS plans) are in `HANDOVER.md`.

## In short

- **Pi (tv.berrie.uk)** runs all of today's server work; tests: 272 pass.
- **srv01 (tv2.berrie.uk)** has **not** been updated today: its tv-proxy has run
  since 29 Nov 15:11 UTC, so stream sharing, downloads, desktop updates and
  error reports do not exist there yet.
- **Android app 2026.12.10** is published (phone, Android TV, Mi Box 4, at
  `tv.berrie.uk/dl`): it fixes that, after choosing a viewer, the Mi Box got no
  channels (`NetworkOnMainThreadException`, commit `7f33a32`). The Mi Box has
  to get it by hand once.
- **The Mi Box's Wi-Fi** loses ~95-100 % of its packets to the home server:
  recordings keep loading there. Not an app problem (see below).
- **Desktop app 2026.12.10** (Windows installer, Ubuntu .deb) is published with
  the same fix, but has **never run on a real PC** yet.
- **Error reports** work: two crashes from the Mi Box have come in.

## Where things run

| | Pi (tv.berrie.uk) | srv01 (tv2.berrie.uk) |
|---|---|---|
| Code | `/opt/tv-proxy`, branch `feature/media-relay-autorecord` at `6e5f19a` | checkout `/opt/tv-proxy-src` at `3b18236`, installed copy older |
| tv-proxy | restarted 30 Nov 15:48 CET (all of today) | running since 29 Nov 15:11 UTC (16:11 CET) |
| tv-proxy-media (relay) | restarted 30 Nov 11:28 (stream sharing) | not updated |
| tv-proxy-recorder | running since 29 Nov 16:07 (no recorder changes since) | not updated |
| Android APK | 2026.12.10 (`/var/lib/tv-proxy/app`) | none |
| Desktop | 2026.12.10 exe and deb (`/var/lib/tv-proxy/app/desktop`) | none |

Repository: `/home/twan/tvproxy-work`, branch `feature/media-relay-autorecord`.
The Pi gets the same commits (git bundle, fast-forward).

## Server: what changed today

| What | Status |
|---|---|
| **One provider stream per channel, shared** (`app/sharing.py`, `main.handle_playlist`). A recording on the channel being watched joins that stream: the TV notices nothing. Two viewers on one channel also share. | Live on the Pi. Tested with a real recording (ESPN 4K, 30 Nov 11:38): one provider connection, TV did not stutter. |
| Relay no longer cuts a viewer when the recording is on the same channel | Live |
| A recording on another channel still stops the viewer (one connection) | Unchanged, by design |
| `tv.berrie.uk/dl`: the latest APK, without signing in | Live |
| Download page `/admin/app` behind the login: Android, Windows and Ubuntu | Live |
| Running recordings: `/recordings/{id}/live?from=start` answers `Range` (206), so the apps can download a recording while it records | Live |
| Desktop updates: `/api/app/v1/desktop/latest`, `/desktop/download/{file}` | Live |
| **Error reports** (`app/errors.py`): `POST /api/app/v1/errors`, the old `/crash` lands there too; **Admin → Errors** lists them grouped (exception type + code location), with count, first/last time, devices and versions, and a "Solved" button | Live |
| Admin forms: `check_csrf()` remembers its verdict (every form post got a 403 before) | Live |
| **Turkish guide**: Digiturk (with channel names), TRT (tvplus), the Turkish satellite operator and TiviBu fill the sports channels (beIN, S Sport, TRT Spor, Tabii Spor, A Spor, HT Spor, TiviBu Sport …); guides are fetched with a browser user agent (Digiturk refused otherwise) | Live; how many channels now have a guide has not been counted yet |
| DVB subtitle "recording starts in N min" in the stream (`app/dvbsub.py`) | Built and verified with ffmpeg, but **switched off**: SS IPTV on the LG does not show DVB subtitles |

## Android app

Published: **2026.12.10** (code 10, sha256 `54e7fef5…`). Minimum Android 9 (the Mi Box 4), target 35.
Contains the 32-bit (armeabi-v7a) audio decoder for AC-3/MP2, so the Mi Box has
sound on those channels.

Features added today (2026.12.3 to 2026.12.9):

- Material 3 design: light, dark or follow the system; wallpaper colours on
  Android 12+. Player and TV interface stay dark.
- Grid guide (channels × time), "Remind me" (notification 5 min before).
- Notifications every 15 min in the background: recording started, finished,
  partly recorded, conflicts, disk full (owner).
- **5 minutes before a recording**: notification with *Cancel recording* and
  *Watch & record* (switches to the recording when it starts).
- A recording on the channel you are watching does not interrupt you.
- Buffer setting for live TV (2–60 s); audio track remembered per channel;
  Quick Settings tile; Continue watching.
- **Downloads**: recordings to the device, watch while it downloads, also a
  running recording ("Download & watch"); after watching it asks to delete the
  download, with a checkbox to delete it from the Pi too.
- **Error reports**: asked once after signing in, changeable in the settings.
- 2026.12.9: the app no longer closes on a TV box right after signing in
  (`SuperNotCalledException`).

**Known problem in 2026.12.9 (Mi Box, Android 9):** after choosing a viewer the
app showed no channels, guide or library: `NetworkOnMainThreadException`
(reported 30 Nov 16:32). Picking a viewer removes the sign-in screen, which
cancelled the sign-in work, and the https answer was then closed on the main
thread. Fixed in commit `7f33a32`, version 2026.12.10:
- `Api.kt`: the whole request, including closing the answer, runs off the main
  thread (the desktop app uses the same file).
- `AppState.kt` and the desktop `DesktopState.kt`: the work after signing in
  can no longer be cancelled.

Published 30 Nov 17:20 UTC. Install it on the Mi Box by hand
(`tv.berrie.uk/dl`): the version on the box cannot update itself past the crash.

**The Mi Box and recordings that keep loading:** measured ~95-100 % packet loss
between the box (192.168.1.28) and the home server (192.168.1.35), while the
router has none: the stream trickles at ~50 KB/s and a recording needs
1.1 MB/s. A Wi-Fi problem on the box: restart it, move it, try 5 GHz, or use a
USB Ethernet adapter (the Mi Box 4 has no Ethernet port).

## Desktop app (Windows and Ubuntu)

Published: **2026.12.10** (30 Nov 17:19 UTC) with the sign-in fix above (the
same `Api.kt`); 2026.12.8 had the problem and offers this version as an update.
A native Kotlin Compose app (not a web app), the same
Material 3 design as the Android app; the API client, models and channel
grouping are shared with Android. mpv plays inside the window (`--wid`), full
screen and windowed (F11, button, setting), the window is remembered.

- **Windows**: `TVProxy-Setup-2026.12.10.exe` (139 MB) built on srv01 with jlink
  (Windows JDK 17.0.21.1+2), jpackage's Windows launcher and NSIS; installs per
  user without administrator; mpv included.
- **Ubuntu**: `tvproxy_2026.12.10_amd64.deb` (92 MB) with its own Java runtime;
  22.04 and newer; installs mpv.
- Updates itself from the server; error reports with the same opt-in.

**Not tested on a real PC yet.** It compiles and its screens were checked once
on srv01, which must not happen again (see below). Please try it on your
Windows PC and an Ubuntu machine.

## Error reports received so far

| Kind | Times | Last | Error | Version | Status |
|---|---|---|---|---|---|
| crash | 1 | 30 Nov 14:42 | `SuperNotCalledException` (PhoneActivity on a TV) | 2026.12.7, tv | fixed in 2026.12.9 |
| crash | 1 | 30 Nov 16:32 | `NetworkOnMainThreadException` | 2026.12.9, tv Android 9 | fixed in 2026.12.10 (published) |

Mark them "Solved" in Admin → Errors once the fixed version is out.

## Open items

1. **(Works again, 12 Dec: the Pi log shows the TV's PUT /leagues 200 on 5, 8 and 10 Dec; since 1.31 the chips also filter "Games of today". Ask the user to confirm.)** ~~The competition switches on Today do not work on the TV~~ (the user,
   3 Dec evening): the chips above "Matches today" (the competitions you want
   to see) do nothing when you press OK on them. Maybe the same on the
   Android and desktop apps. The **server** works: the choice is saved in
   `app_leagues` and `/today` follows it (seen: the Süper Lig, Türkiye Kupası
   and Eredivisie were deselected and the matches followed). So it is the app
   that does not react: check that the click on the chip reaches
   `pickLeague` → `PUT /leagues` → `S.today.leagues` → the chips and the
   matches are drawn again (webOS: `leagueRow()`/`pickLeague()` in
   `webos/app/js/app.js`; the chip is a `btn` in a `div.tabs`).
2. **Install Android 2026.12.10 on the Mi Box by hand** (`tv.berrie.uk/dl`),
   then mark both crashes "Solved" in Admin → Errors.
3. **Update srv01** (`deploy/update-srv01.sh`): today's server changes are only
   on the Pi.
4. **USB stick as download location** (asked for the Mi Box, which has 8 GB):
   **not built yet**; downloads always go to internal storage.
5. **Test the desktop app** on a real Windows PC and an Ubuntu machine.
6. **Test on devices**: the new Android features (downloads, notifications,
   5-minute alarm, sharing a stream) have only run on the Mi Box so far.
7. **Back up the signing key** `~/Android/keys/` on srv01: without it, phones
   and TVs do not accept updates.
8. **S Sport and TiviBu Sport have no guide yet**: the sources work, but the
   importer only maps channels in the viewer's favourites. Mark them as
   favourites, then `refresh-epg` on the Pi.
9. **Exxen Sports 1-5**: no guide possible for now (exxen.com.tr's name
   servers refuse every query).
10. **Next feature: an LG webOS app** (an HTML5 app as an .ipk, sideloaded with
   developer mode); the plan and the first decisions are in `HANDOVER.md`.
11. **Taste swipe ("Berrie picks", idea, not built)**: Berrie chooses 10 films,
    the user judges each one (like / don't like / don't know), then Berrie
    chooses the next 10 based on those answers, and so on. Every card shows
    the poster, trailer, synopsis, year, genres, runtime, rating and cast
    (TMDB). Goal: a taste profile per person after ~20–30 swipes, so the
    suggestions fit better. Later: movie night (several people, ~10 cards
    each, show the matches). Phone first; all platforms per the usual rule.
    Built (server, TV 1.23.0, Android/desktop 2026.12.24). Since then (3 Dec,
    not built yet):
    - **A why per like/dislike** (phone, desktop; not on the TV): "✎ Why?" on
      the card (desktop: W) opens a popup to type it, then like / don't like;
      it goes with the vote (`PUT /taste/{id}` `note`); Ask Berrie reads it.
    - **Rate after watching** (`app/ratings.py`, `/ratings`): a film or
      recording watched to the end (or left after 95 %) asks "Did you like
      it?" once (also "Not now"); phone/desktop with a why, TV buttons only.
      A known film goes into Berrie picks too.
    - **TV player buttons** (webOS, Android TV): ▲ / Info shows ⏪ ⏩, pause,
      live, CH−/CH+, channels, next episode, jump points, stop; the remote's
      keys work as before.
    - **Talk to Berrie** (`app/taste_talk.py`, `POST /taste/talk`; phone and
      desktop): say what you want in your own words; Berrie (the Ask Berrie
      key/model) answers and keeps steering per person: genres more/less,
      years, actors/directors, films named as loved/hated (looked up on TMDB,
      kept as votes). The choosing uses it; a liked genre is never pushed far
      away by a few dislikes. The TVs show "You told Berrie: …".
    - **Question rounds** (`app/taste_ask.py`): every 3rd round asks about
      something else instead of films, in turn: actors (photo, known for),
      genres, film languages, decades. Same buttons ("Yes, more of this / No
      opinion / Less of this") and swipes; the answers go into the steering
      and the film rounds use them (actors ±1, languages +0.6/-0.8, decades
      +0.5/-0.7, genres ±0.6). Asked once each; undo takes it back.
    - **Recording tips** (`app/rec_tips.py`): every day at 05:00, per viewer,
      programmes of the coming week like what was recorded before (the same
      programme, or TMDB "like it"); Today row "Berrie suggests recording".
- **What Berrie learned, better** (3 Dec evening, server only):
    - **A super like** (`PUT /taste/{id}` `{"vote": "superlike"}`): a very
      important one, it counts twice (the genres, TMDB's recommendations and
      the similarity to the films they liked). **The apps still need a button
      for it** (not built).
    - **Between the upvoted find the similarities, and between the downvotes
      the same** (`app/taste_match.py`): the films that are like the ones
      they liked count up, the films that are like the ones they refused
      count down (the genres, the director and the cast, the decade, the
      language, the words of the description, the length). The recommendations
      skip the films that are like the refused ones too.
    - **What they said weighs more than the votes**: the notes and the Talk
      to Berrie count three times as much as the upvotes (the genres of the
      votes count 0.8).
    - **The 10 films of a round are new**: the films that were on the table
      (and not judged) do not come back the same day (table `taste_shown`).
- **The radio can be recorded** (8 Dec): a button in the phone, the TV and
  the desktop app (on the LG TV the RED key while the radio plays). The Pi
  takes the station's own stream — it does **not** take the provider's
  connection, so a TV recording goes on at the same time — and the recording
  is named after the song that was playing ("NPO Radio 1 - Langs de Lijn …").
  The recording has a **stop time: an hour is the standard** (the apps show
  when it stops; the user can stop it sooner — the button turns into "Stop
  recording", and cancelling it stops it but keeps the file). A radio
  recording has no channel: the `recordings` table got a `radio_id` column
  and its foreign key on `channel_id` had to go (the table is rebuilt with the
  same rows). **Tested on the Pi** (NPO Radio 1: started, ran on, stopped
  after four minutes — the file plays, has the right length and is in the
  library with the song in the title; a second test showed the stop time an
  hour later). **Not tested yet on the phones, the Mi Box or a PC** — the
  buttons are there but nobody has pressed them. The webOS app is built
  (1.28.5) but **not** on the TV (the user asked not to touch the TV).

- **Split screen for two matches at the same time**: the server side is done (12 Dec, `app/stream_slots.py`,
  docs/API_SPLIT.md): N provider streams once the second login is entered in the admin page (Connections →
  Edit → Streams). Not yet tested with the real second login; the apps' split screen is client work.

## Tests (30 Nov, evening)

| Part | Tests | What they cover | Not covered (needs the real device) |
|---|---|---|---|
| Server | 274 (+ the CORS/signed-link tests) | API, sharing, relay, recorder, errors, downloads, desktop releases | — |
| webOS app | 27 (node + jsdom, nothing drawn) | logic; every screen with real API answers; remote navigation (given layout); 5-minute warning and watch & record; reminders; error reports opt-in; red-button options; number keys; channel up/down; busy screen; saving the position; start on last channel; hidden groups; grid placement; cancel; 401 | how it looks; whether the TV plays the streams; seeking in recordings; the remote's key codes on this TV |
| Desktop | 7 | update versions, jump URLs, settings and token storage, mpv keys, error reports queue/batch/retry | the screens, mpv in the window, the installers |
| Android | 9 | channel grouping, jump URLs, buffer, reminders, which recordings get the 5-minute alarm, crash parsing, consent, download progress text, the API contract | screens, notifications, alarms, downloads, the player |

## Plan: the TV session (after the match)

1. **Server**: tv-proxy restarts by itself when nothing plays or records
   (background job); check that `/api/app/v1/media-link` and CORS answer.
2. **TV**: switch on developer mode (account at webostv.developer.lge.com, the
   Developer Mode app, Dev Mode Status, Key Server); note the IP and passphrase.
3. **Install** from srv01: `ares-setup-device`, `ares-novacom --getkey`,
   `npm run install-tv`, `npm run launch-tv` (see `webos/README.md`).
4. **Check on the TV, in this order**: sign in; the live list and moving with
   the remote; a channel plays with sound (an AC-3 channel too); CH+/CH−, the
   number keys, OK channel list; the red button; a recording from srv01 and
   one from the Pi (signed link), a jump point, ◀▶ seeking; the guide grid and
   search; the 5-minute warning (schedule a short test recording); Back
   everywhere.
5. **Fix** what does not work, build 1.1.x, install again.
6. **Then**: the 50-hour developer mode limit (extend by hand, or the daily
   job); the open items from the list above.

## How we work (agreed)

- **Never change a password, key or login unless the user explicitly says so**
  (11 Dec). When one looks exposed: tell the user and wait.
- **No desktop apps, players or screenshot tests on the servers** (srv01, the
  Pi), not even on a virtual screen. On 30 Nov a test left an mpv window open
  on srv01's screen. The servers only compile, run unit tests and build
  packages; testing the apps happens on your own devices.
- Builds on srv01 run at low priority with limited memory (it also serves TV).
- Restarts of tv-proxy wait until nothing is playing or recording, unless you
  say otherwise: SS IPTV does not reconnect by itself.
