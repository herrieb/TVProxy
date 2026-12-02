# Porting the webOS features of 2–3 Dec 2026 to Android (round 2)

The LG webOS app went from 1.15 to **1.22.2** (commits `fd2ec4b..e7e65c4`). The Android app (phone + Android TV,
`android/`, last release **2026.12.22**, commit `cac1a1c`) must get the same features. **The webOS code is the
reference implementation**: `webos/app/js/app.js`, `logic.js`, `i18n.js`, `visualizer.js` (function names below).
See what changed with `git diff cac1a1c..HEAD -- webos/app`. The server (the Pi) already has everything, and its
modules' docstrings describe each endpoint (`app/<module>.py`); `docs/APP_API.md` has the older API.

## Rules (same as round 1, `docs/PORT-TV-FEATURES.md`)

- Shared code: the desktop build copies `android/.../data/{Models,Channels,Api}.kt` and `ui/common/Format.kt`
  (`syncShared` in `desktop/build.gradle.kts`). New model fields need defaults, so the desktop keeps compiling.
  Logic that can be tested goes in plain Kotlin (`data/TvLogic.kt` or a new file) with unit tests in
  `android/app/src/test/java/uk/berrie/tv/`.
- Build and test (one Gradle build at a time on this machine: 4 cores, ~3 GB free):
  `cd android && export JAVA_HOME=~/Android/jdk17 ANDROID_HOME=~/Android/sdk && ./gradlew --no-daemon -q testDebugUnitTest`
  (compiles too). The release build is done once at the end.
- Phone UI: `ui/phone/*` (Compose, Material 3). Android TV UI: `ui/tv/*` (Compose for TV, D-pad).
  Player: `player/PlayerActivity.kt` (both). Radio: `player/Radio*.kt`, `ui/tv/RadioActivity.kt`, `ui/phone/RadioScreen.kt`.
- No GUI tests on this machine or the Pi (no emulator runs). Unit tests + compile only.
- Honest user agents; no credentials in code or files.
- Commit per group: `Android: <group>` with the attribution line.

## Groups (in this order)

### G1. Family profiles (+ the X-Profile header, + per-profile storage)

Server: `app/family.py` (docstring lists the endpoints). webOS: `loadProfiles`, `profilePicker`, `applyProfile`,
`withPin`, `profilesRow`, `profileDialog`, `parentPin`, `startUsage`, `watchingNow`, `reportUsage`, `timeUp`,
`moreTime`, `blockedByTime`, `isKid`, `profileName`, `skey`/`PERSONAL`, `cacheOwner`.

- `GET /profiles` → `{pin_set, main: {id:0, name, lang}, items: [{id, name, kind: adult|kid, max_age, minutes_per_day, lang, used_s, limit_s, left_s, ...}]}`
  (check the exact shape in `family.py`). Every API request sends `X-Profile: <id>` when a profile other than the
  main one (id 0) is chosen; the server then narrows channels/films/series for kids and keeps progress per profile.
- At start (after sign-in), when there are profiles: "Who is watching?" picker (main profile + the others).
  Leaving a kids profile needs the parent PIN (`POST /profiles/pin-check`). Remember the chosen profile.
- Settings: Profiles row: add/edit/delete profiles (name, adult/kid, age 6/9/12/16, minutes per day, language),
  the main profile's name + language (`PUT /profiles/0`), set/change the parent PIN (`PUT /profiles/pin`).
  Owner-only actions behind the PIN like webOS.
- Kids time limit: while a kids profile plays something, report `POST /profiles/usage {seconds}` every 60 s;
  when `left_s` reaches 0: stop playback, "Time is up" screen; "More time" (+15/30/60 min) behind the PIN
  (`POST /profiles/{id}/extra`). Block starting playback while the time is up.
- Per-profile device storage: the keys in webOS `PERSONAL` (watch counts, watch hours, subtitle settings, last
  channel/station, visualizer, ask log, recent…) are stored per profile (`p<id>.` prefix); the list cache owner
  includes the profile (`cacheOwner`). Switching profile reloads the lists.
- Each profile has a language (`lang`: en/nl/tr) — used by G6.

### G2. Player: pause/rewind live TV, live keys, ad skip

Server: `app/timeshift.py`, `app/adskip.py`. webOS: `tsKeep`, `renew`, `tsDrop`, `liveAt`, `behind`, `tsPlay`,
`tsLive`, `tsPause`, `tsResume`, `tsSeek`, `tsProgrammeStart`, `adNow`, `checkAds`, `skipAds`, `Logic.adAt`, and
the live-TV key handling in the key handler (search `pausedAt`).

- Timeshift: `POST /timeshift/{channel_id}` keeps the channel buffered on the Pi (renew while watching; `DELETE`
  when leaving). Pause = remember the moment; resume/rewind plays `GET /timeshift/{id}/stream?at=<epoch s>`;
  "Live" jumps back. Show "−MM:SS behind live" in the bar. Seek ±30 s / to programme start.
- Live keys (Android TV): OK = pause/play, D-pad Down = channel list, Up/Down do not zap (CH+/CH− zap).
  On the phone: a pause button and a "Live" button in the player controls.
- Ad skip: library items have `"ads": [{start_s, end_s, start_byte, end_byte}]`; while a recording plays inside
  a break show "⏭ Skip ads" (OK / tap jumps to `end_s`).

### G3. Radio: pause & rewind, lyrics, keys

Server: `app/radio_shift.py`, `app/lyrics.py`. webOS: `rsPos`, `rsLiveNow`, `rsBehind`, `rsPlay`, `rsPause`,
`rsResume`, `rsSeek`, `fmtBehind`, `radioTime`, `lyricsMode`, `lyricsFor`, `startLyrics`, `tickLyrics`,
`Logic.songAt`, `Logic.lyricLine`, `visualizer.js` (lyrics mode).

- The relay keeps the last hour; pause/rewind reads it from any point (see `radio_shift.py` for the URL).
- Lyrics: `GET /lyrics?title=<now playing>` → synced lines; show the current line as a visualizer mode
  (Android TV radio screen and the phone radio player).
- Keys on Android TV radio: like webOS (pause/play on OK, ◀▶ rewind/forward).

### G4. Today and series

Server: `app/today.py`, `app/follow.py`, `app/recommend.py`. webOS: `todayView`, `todayHello`, `lastWatched`,
`notOver`, `tipCard`, `newEpCard`, `suggestCard`, `noticeNewEpisodes`, `openShow`, `toggleFollow`,
`Logic.addRecent`, `Logic.greeting`, `Logic.addHourWatch`, `Logic.usualNow`.

- Today (phone `TodayScreen.kt`, TV `TvToday.kt`, shared `TodayUi.kt`), rows in this order:
  greeting title "Good evening, <profile name>"; **Last watched** (this profile's channels + stations, newest
  first, with a **Clear** card); Continue watching; Tip of the day; **Matches: now and the next 24 hours**;
  Live now; **Usually on now** (watch hours per channel per hour, `usualNow`); Films tonight; Best film of the
  day; **Recorded today and yesterday** (`new_recordings` now has `start`, `channel`); **New episodes**
  (`new_episodes`); **Because you watched X** rows (`suggestions`); Radio.
- Hide matches/films/tip that ended since the page loaded (`notOver`).
- Series page: **Follow** button (`PUT/DELETE /series/{id}/follow`), `POST /series/{id}/seen` when opened;
  a notification/toast for new episodes of followed series (`noticeNewEpisodes`).

### G5. Ask Berrie

Server: `app/assistant.py`. webOS: `askView`, `askNew`, `askSave`, `askButton`, `askPlay`, `askBerrie`, `playItem`.

- `POST /assistant {message, history: [{role, content}] (last 4 turns), lang}` → `{reply, actions, model}`;
  503 `ASSISTANT_OFF` (show the server's message), 502 `ASSISTANT_FAILED`.
- Actions are buttons: record (`POST /recordings {program_id}`), remind (`POST /reminders`), play
  (channel / film (vod or film id) / series (open it) / recording / radio). Nothing happens without a press.
- A screen on the phone (menu item, big text field, the voice button of `VoiceActivity` can ask Berrie) and
  on Android TV (menu item, big text field). The conversation is kept per profile on the device; when there
  is one, opening the screen asks **Continue the conversation** / **Start a new conversation**; a **New** button.

### G6. Languages: English, Dutch, Turkish

webOS: `i18n.js` (`T('English')`, rows `[en, nl, tr]`), `applyLang`, `profileLang`.

- The language is the profile's `lang` (main profile: `main.lang`). All UI text in the three languages.
- Suggested approach: a `data/I18n.kt` with `fun T(en: String): String` and the rows (generate the shared
  rows from `webos/app/js/i18n.js` with a small script, add the Android-only strings), the current language in
  Compose state so the UI redraws when the profile changes. Server messages are translated when a row exists.

## After all groups

Version `2026.12.23` (code 23) in `android/app/build.gradle.kts`, `testReleaseUnitTest assembleRelease`,
check the signer (HANDOVER.md "How to publish an Android build"), publish to the Pi only with the user's OK.

## The desktop app (Windows + Ubuntu), after Android

`desktop/` (Compose Desktop, last release **2026.12.21**) gets the same six groups, reusing the shared files
(`data/{Models,Channels,Api,TvLogic}.kt`, `ui/common/Format.kt` are copied in by `syncShared`). Its own UI:
`desktop/src/main/kotlin/uk/berrie/tv/desktop/*` (`DesktopState.kt` = app state, `Screens.kt`, `TodayScreen.kt`,
`RadioScreen.kt`, `More.kt` = settings, `Mpv.kt` = the player (mpv in the window)). Keyboard instead of a remote:
Space = pause/play, ←/→ = ±30 s, as the Android TV keys otherwise.

- Test: `cd desktop && export JAVA_HOME=~/Android/jdk17 && ./gradlew --no-daemon -q test`
- Version `2026.12.23` in `desktop/build.gradle.kts`; build the .deb and .exe as in HANDOVER.md
  "The Windows and Ubuntu build"; publish to the Pi only with the user's OK.
