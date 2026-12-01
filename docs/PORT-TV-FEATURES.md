# Porting the webOS features to Android and the desktop app

The LG webOS app (`webos/app/js/*.js`, version 1.12.0) got a set of features on 1–2 Dec 2026 that
the Android app (phone + Android TV, `android/`) and the desktop app (Windows + Ubuntu, `desktop/`)
must get too. **The webOS code is the reference implementation**: read it, then do the same in Kotlin.
The server side (the Pi) is already live for all of it.

Shared code: the desktop build copies `android/app/src/main/java/uk/berrie/tv/data/{Models,Channels,Api}.kt`
and `ui/common/Format.kt` (see `syncShared` in `desktop/build.gradle.kts`). Logic that both apps need
goes in those files (or in a new file under `data/` that you add to that include list), with tests in
`android/app/src/test/...` (both apps run them: `desktop/src/test` has its own too).

## 1. Lists kept on the device, synced by changes

webOS: `cache.js`, the `LISTS` / `sync()` / `loadCopies()` part of `app.js`. Server: `_delta_response` in `app/app_api.py`.

- Lists: channels (`/channels?limit=5000`, id `id`), guide now (`/guide/now`, id `channel_id`),
  library (`/library`, id `id`), films (`/films`, id `id`, extra `available`/`reason`), radio (`/radio`, id `id`).
- Keep a copy on disk per list: `{owner, etag, items, extra}`; `owner` = server URL + last 16 chars of the
  device token (a copy of another account/server is ignored). Cleared on sign-out.
- At start: show the copies at once (guide now only when its `extra.at` is < 10 min old), then sync.
- Sync: `GET <path>(?|&)delta=1` with `If-None-Match: <etag of the copy>`.
  - `304` → nothing changed.
  - `{"delta": true, "base", "changed": [...], "removed": [...], "order": [ids], ...extra}` → new list =
    `order` mapped to (changed item, else the copy's item); if an id is missing in both → drop the
    copy and fetch the whole list.
  - otherwise `{"items": [...], ...extra}` → the whole list.
  - On a network error keep showing the copy (no error message when a copy exists).
- When: at start, every 15 min (channels, library, films, radio), guide now every 60 s, when the app
  comes back to the foreground, and **library + upcoming every time Recordings is opened** (and every
  60 s while it is open).
- Redraw only what changed (Compose state does this if the lists are state).

## 2. Group tabs

webOS: `groupTabs`, `channelTabs`, `pickTab` in `app.js`.

- Live TV: a row of tabs instead of one long list: `★ Favourites` (when there are favourites), then the
  channel groups. Order: Favourites, `Netherland - Algemeen`, `Netherland - Sport`, `Türkiye - Sport`,
  then the other groups in their usual order (first channel number). Only the chosen tab's channels
  are shown. The chosen tab is remembered (setting). When a new tab appears (first favourite), stay on
  the tab you were on.
- The channel list over the playing picture: the same tabs, opening on the group of the channel playing.
- Radio: tabs per country (`Nederland`, `België`, `Türkiye`), from the station's `country`.

## 3. Favourites in order

webOS: `orderFavourites`, `addWatch`, `watchScore`, `orderKey`, `NL_ORDER`, `TR_ORDER` in `logic.js`
(copy the two order lists exactly).

- Count watch time per channel group on the device: +30 s every 30 s while live TV plays (not paused,
  picture running). Stored as `{key: {s, at}}`; score = `s * 0.5^((now - at) / 14 days)`.
- The Favourites tab in sections with a heading each: **Most watched** (top 5 with score ≥ 300 s),
  **Nederland** (NL_ORDER, then by number), **Türkiye** (TR_ORDER, then by number), **Other** (by number).
  NL = name starts `NL:` or group starts `Netherland`; TR = `TR:` or group starts `Türk`/`Turk`.
- Favourites always hold every quality of a channel: the server expands it, nothing to do in the app
  except using the server's answer.

## 4. Films: one list A–Z with search

webOS: `fillFilms`, `fold`, `letterOf` in `app.js`.

- No folders/groups any more: one list sorted A–Z (case and accents ignored) with a heading per first
  letter (`0–9` for digits, `#` for others). The recordings archive: one list, newest first.
- A search field: filters as you type; every typed word must match the **start** of a word in
  "title year" (accents and case ignored; "ro" finds Rocky, not Pirates; "hard die" finds Die Hard).

## 5. Quality

webOS: `Logic.pick`, `playLive`, `watchStart`, `nextQuality` in `app.js`.

- The server now ranks 4K first (`quality_rank`: 4K 0, FHD 1, HD 2, plain/HEVC 3, SD 4); variants are
  sorted by it, so "auto" = the first one. Quality labels can be "FHD 50" / "HD 50" / "HEVC": a fixed
  quality setting matches on the first word ("HD" picks "HD 50").
- Fallback before the picture starts: if no data arrives for 12 s (every bit of data resets the wait; a
  big buffer that keeps filling is waited for), or 45 s pass without a picture, or the player gives an
  error before the first frame → play the next quality of the channel that was not tried yet, with a
  short message ("4K does not run now · FHD instead"). Once the picture runs: never switch.

## 6. Radio

webOS: the radio part of `app.js` (`radioView`, `playRadio`, `renderRadio`, `radioKey`, `moveDim`) and
`visualizer.js`. Server: `app/radio.py`, `GET /api/app/v1/radio` (items: id, name, country, stream_url,
logo (absolute URL, public, may be ""), homepage, hls), `GET /radio/{id}/now` → `{title}` ("Artist - Title",
may be ""; poll every 15 s while playing).

- A Radio screen/tab with country tabs and station tiles (logo, or initials when there is no logo).
- Playing: the stream URL directly (mp3/aac, some are HLS `.m3u8`). Show station, logo, and "now playing"
  split into title and artist on " - ".
- **Android TV and the desktop app: a full-screen player with a visualizer** in the app colours (red
  `#e52521`/`#ff6b5e`, blue `#049cd8`/`#7fd3ff`, dark `#0d1220`): modes Spectrum, Wave, Plasma and
  **Dimmed** (black screen, only the logo + title + artist, moving to a new spot every 30 s against
  burn-in). Left/right switch the mode (remembered), up/down and CH+/CH− switch station, Back stops.
  Real audio data where it is possible without extra permissions (Android: a `TeeAudioProcessor` in
  the ExoPlayer audio sink → FFT; desktop: mpv's lavfi, e.g. `--lavfi-complex` with `showfreqs`/`showwaves`,
  or samples from mpv), otherwise a made-up animation like the webOS fallback.
- Phone: a radio screen with a play bar; playback continues with the screen off / app in the background
  (media notification with stop), if that fits the existing player code without a big rewrite.

## 7. Branding

Already done for all apps (Berrie TV, the TV-with-raspberry logo). Keep package ids, data folders,
user agents and theme names as they are.
