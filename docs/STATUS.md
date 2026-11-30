# TVProxy: status on 30 November 2026

What runs where, what was built today, what has been tested and what is still
open. Written from the repository, the published files and the servers
themselves (not from memory). Update it when something changes.

## In short

- **Pi (tv.berrie.uk)** runs all of today's server work; tests: 272 pass.
- **srv01 (tv2.berrie.uk)** has **not** been updated today: its tv-proxy has run
  since 29 Nov 15:11 UTC, so stream sharing, downloads, desktop updates and
  error reports do not exist there yet.
- **Android app 2026.12.9** is published (phone, Android TV, Mi Box 4). It
  crashes on the Mi Box (Android 9) after signing in; the fix (2026.12.10) is
  written but not yet committed, built or published.
- **Desktop app 2026.12.8** (Windows installer, Ubuntu .deb) is published, but
  has **never run on a real PC** yet.
- **Error reports** work: two crashes from the Mi Box have come in.

## Where things run

| | Pi (tv.berrie.uk) | srv01 (tv2.berrie.uk) |
|---|---|---|
| Code | `/opt/tv-proxy`, branch `feature/media-relay-autorecord` at `6e5f19a` | checkout `/opt/tv-proxy-src` at `3b18236`, installed copy older |
| tv-proxy | restarted 30 Nov 15:48 (all of today) | running since 29 Nov 15:11 UTC |
| tv-proxy-media (relay) | restarted 30 Nov 11:28 (stream sharing) | not updated |
| tv-proxy-recorder | running since 29 Nov 16:07 (no recorder changes since) | not updated |
| Android APK | 2026.12.9 (`/var/lib/tv-proxy/app`) | none |
| Desktop | 2026.12.8 exe and deb (`/var/lib/tv-proxy/app/desktop`) | none |

Repository: the working copy and the Pi are at the same commit (`6e5f19a`). Four
files have uncommitted changes (the 2026.12.10 fix, see below).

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

Published: **2026.12.9** (code 9). Minimum Android 9 (the Mi Box 4), target 35.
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

**Known problem in 2026.12.9 (Mi Box, Android 9):** crash
`NetworkOnMainThreadException` (reported 30 Nov 16:32). Closing an https answer
happened on the main thread. The fix is in the working copy, **uncommitted**,
version 2026.12.10:
- `Api.kt`: the whole request, including closing the answer, runs off the main
  thread.
- `AppState.kt` (and the same in the desktop `DesktopState.kt`): the work after
  signing in can no longer be cancelled when the sign-in screen goes away (the
  app showed no channels and no guide).

To do: build, test, commit and publish 2026.12.10.

## Desktop app (Windows and Ubuntu)

Published: **2026.12.8**. A native Kotlin Compose app (not a web app), the same
Material 3 design as the Android app; the API client, models and channel
grouping are shared with Android. mpv plays inside the window (`--wid`), full
screen and windowed (F11, button, setting), the window is remembered.

- **Windows**: `TVProxy-Setup-2026.12.8.exe` (139 MB) built on srv01 with jlink
  (Windows JDK 17.0.21.1+2), jpackage's Windows launcher and NSIS; installs per
  user without administrator; mpv included.
- **Ubuntu**: `tvproxy_2026.12.8_amd64.deb` (92 MB) with its own Java runtime;
  22.04 and newer; installs mpv.
- Updates itself from the server; error reports with the same opt-in.

**Not tested on a real PC yet.** It compiles and its screens were checked once
on srv01, which must not happen again (see below). Please try it on your
Windows PC and an Ubuntu machine.

## Error reports received so far

| Kind | Times | Last | Error | Version | Status |
|---|---|---|---|---|---|
| crash | 1 | 30 Nov 14:42 | `SuperNotCalledException` (PhoneActivity on a TV) | 2026.12.7, tv | fixed in 2026.12.9 |
| crash | 1 | 30 Nov 16:32 | `NetworkOnMainThreadException` | 2026.12.9, tv Android 9 | fix written (2026.12.10), not published |

Mark them "Solved" in Admin → Errors once the fixed version is out.

## Open items

1. **Android 2026.12.10**: build, check, commit and publish (the Mi Box crash).
2. **Update srv01** (`deploy/update-srv01.sh`): today's server changes are only
   on the Pi.
3. **USB stick as download location** (asked for the Mi Box, which has 8 GB):
   **not built yet**; downloads always go to internal storage.
4. **Test the desktop app** on a real Windows PC and an Ubuntu machine.
5. **Test on devices**: the new Android features (downloads, notifications,
   5-minute alarm, sharing a stream) have only run on the Mi Box so far.
6. **Back up the signing key** `~/Android/keys/` on srv01: without it, phones
   and TVs do not accept updates.
7. Count how many Turkish channels now have a guide.

## How we work (agreed)

- **No desktop apps, players or screenshot tests on the servers** (srv01, the
  Pi), not even on a virtual screen. On 30 Nov a test left an mpv window open
  on srv01's screen. The servers only compile, run unit tests and build
  packages; testing the apps happens on your own devices.
- Builds on srv01 run at low priority with limited memory (it also serves TV).
- Restarts of tv-proxy wait until nothing is playing or recording, unless you
  say otherwise: SS IPTV does not reconnect by itself.
