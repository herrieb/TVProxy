# TVProxy Android app — design document

Status: proposal, nothing built yet. Written 29-11-2026 against the code in this
repository (tv-proxy on the Pi, the media service on the Pi and on srv01).

This document describes an Android app for this system only: our own Pi relay,
our own recorder and auto-record rules, our home server srv01, and the
provider limit of **one stream at a time**. It runs on three kinds of device:

| Device | Android | Role |
|---|---|---|
| Samsung Galaxy S9 | Android 10 (One UI 2.5) — its last version | phone |
| Samsung Galaxy S21 | Android 15 (One UI 7) — its last major version | phone |
| Android TV / Google TV box | Android 11–14 | TV, remote control only |

One APK serves all three. The phone and TV get different screens but share all
code below the screens (network, data, player, rules).

---

## Contents

1. [Why an app, and what it must respect](#1-why-an-app-and-what-it-must-respect)
2. [How the system looks from the app](#2-how-the-system-looks-from-the-app)
3. [Feature catalogue](#3-feature-catalogue)
4. [Screens — phone](#4-screens--phone)
5. [Screens — Android TV](#5-screens--android-tv)
6. [Playback in detail](#6-playback-in-detail)
7. [The one-stream rule in the app](#7-the-one-stream-rule-in-the-app)
8. [Server changes needed (App API)](#8-server-changes-needed-app-api)
9. [Security](#9-security)
10. [App architecture](#10-app-architecture)
11. [Device specifics: S9, S21, Android TV](#11-device-specifics-s9-s21-android-tv)
12. [Notifications](#12-notifications)
13. [Offline and downloads](#13-offline-and-downloads)
14. [Settings](#14-settings)
15. [Distribution and updates](#15-distribution-and-updates)
16. [Testing plan](#16-testing-plan)
17. [Roadmap and effort](#17-roadmap-and-effort)
18. [Deliberately left out](#18-deliberately-left-out)
19. [Open questions](#19-open-questions)

---

## 1. Why an app, and what it must respect

Today the system is used through four separate things: the TV's IPTV player
(SS IPTV on the LG with the `/tv/<code>` playlist), the browser player and
guide (`/player`, `/guide`), the admin pages (`/admin/...`), and SSH for
everything else (auto-record rules, cleanup reports, logs). An app brings these
together and adds what a playlist player can never do: knowing that a
recording is about to take the stream, cancelling it with one tap, starting a
match at kick-off, resuming on the TV where the phone stopped.

Hard facts the app has to live with:

1. **One stream at a time.** The provider account allows exactly one
   connection (`max_connections: 1`). Watching and recording compete for it.
   Recordings have priority by design (the media service stops a TV stream 60 s
   before a recording starts and plays the "recording in progress" clip).
2. **The Pi is small.** 32-bit ARM, under 1 GB RAM. The app must not cause
   heavy work on the Pi: no transcoding, no per-request scans of the ~86k
   channel table, few and cheap API calls, caching on the phone.
3. **Two places hold recordings.** The Pi (reachable everywhere through
   Cloudflare, kept 3 days after copying) and srv01 (at home, LAN or Tailscale
   only, everything since September).
4. **Times are mixed.** Recordings are scheduled in Europe/Amsterdam, the
   auto-record page shows Turkish time, file names are UTC. The app stores
   everything as UTC and shows the phone's own time zone, with an option to
   show Dutch time next to it (match times are announced in Dutch time).
5. **Spoilers.** Recordings are watched later. Nothing in the app may show a
   score before the user asks for it (titles, notifications, thumbnails, jump
   points).

---

## 2. How the system looks from the app

```
                     ┌────────────── phone / TV app ───────────────┐
                     │                                              │
     anywhere        │ HTTPS                       at home / VPN    │ HTTP
                     ▼                                              ▼
 tv.berrie.uk (Cloudflare tunnel)                      srv01 :8090 (LAN 192.168.1.35,
          │                                                    Tailscale 100.92.103.112)
          ▼                                                       media service
   nginx :8080 on the Pi                                          /mnt/data/tv/rec
     ├─ /api/app/v1/...  → tv-proxy :8081   (NEW: app API)
     ├─ /tv/<code>/<slug>.ts → media :8090  (live TV relay, buffer, priority)
     ├─ /media/<token>/files|skip/...      (recordings on the Pi)
     └─ /live, /proxy  → tv-proxy :8081     (HLS relay, unchanged)
                 │
                 ▼
          provider (1 connection)
```

What exists today and what the app will use:

| Need | Existing endpoint | Used by the app? |
|---|---|---|
| Channel list | `GET /playlist.m3u?token=` (M3U) | Replaced by JSON in the app API (M3U is slow for "all channels" viewers) |
| Live stream | `GET /tv/<code>/<slug>.ts` (media relay) | **Yes**, main live path |
| Live stream (HLS) | `GET /live/<slug>.m3u8?token=` | Fallback only |
| Guide | `GET /guide/data?token=` | Replaced by paged JSON in the app API |
| Record from guide | `POST /guide/record?token=` | Replaced, keeps the same rules |
| Favourites | `GET/POST /favorites?token=` | Yes (same data) |
| Recordings list | `GET /recordings?token=` | Replaced (needs status, jump points, srv01 copies) |
| Recording file (Pi) | `/media/<token>/files/recordings/<file>` | Yes |
| Recording from a jump point | `/media/<token>/skip/<byte>/recordings/<file>` | Yes |
| Recording file (srv01) | `http://srv01:8090/<token>/files/thuis/<file>` | Yes, preferred at home |
| Management | `/api/v1/...` (management token) | Owner features only |

---

## 3. Feature catalogue

Each feature has an id, the devices it applies to (P = phone, T = TV), the
phase it belongs to (see [§17](#17-roadmap-and-effort)) and what it needs on the
server. "Server: none" means the existing endpoints suffice.

### 3.1 Live TV

| Id | Feature | Dev. | Phase | Server |
|---|---|---|---|---|
| L1 | **Channel list** grouped like the playlist (Netherland – Sport, Türkiye, ...) with logos from the logo matcher; only the viewer's 774 allowed channels | P T | 1 | App API `channels` |
| L2 | **Favourites** row on top, star to add/remove, synced with the browser player | P T | 1 | existing `/favorites` |
| L3 | **Now/next** per channel (title, progress bar) from the guide | P T | 1 | App API `guide/now` |
| L4 | **Quality groups**: "NL: ESPN 1" shown once with FHD/HD/SD/4K as a choice, FHD default (same ranking as the recorder failover) | P T | 1 | none (client side) |
| L5 | **Zapping**: channel up/down on the TV remote, swipe up/down on the phone player, number keys jump to channel number | P T | 1 | none |
| L6 | **Last channel** button (back-and-forth between two channels) | P T | 2 | none |
| L7 | **Mini guide overlay** while watching (OK on TV, tap on phone): now/next of nearby channels without leaving the stream | P T | 2 | App API `guide` |
| L8 | **Stream status banner**: "Stream in use by recording *F1 Race* until 19:30" before you even press play | P T | 1 | App API `status` |
| L9 | **Busy handling**: if a recording takes the stream, the app shows its own screen (title, end time, "watch the recording live instead") rather than the still clip, and reconnects by itself when the stream is free | P T | 1 | App API `status` + events |
| L10 | **Watch the channel that is being recorded**: when a recording runs on channel X, offer "watch X from the recording" (plays the growing file, a few seconds behind). Costs no provider stream | P T | 2 | App API: growing-file endpoint (see [§6.4](#64-watching-a-recording-that-is-still-running)) |
| L11 | **Pause and rewind live** (timeshift) for the channel being recorded, using the same growing file | P T | 3 | as L10 |
| L12 | **Audio track choice** (Dutch/English commentary on some sports channels, Turkish/original) remembered per channel | P T | 1 | none |
| L13 | **Picture-in-picture** on the phone (keep watching while using other apps) | P | 1 | none |
| L14 | **Background audio** (radio-style listening, screen off) | P | 2 | none |
| L15 | **Sleep timer** (stop after 30/60/90 min or at end of programme) | P T | 2 | none |
| L16 | **Data saver** on mobile data: prefer HD/SD variants, warn before 4K | P | 2 | none |
| L17 | **Stream health** overlay (bitrate, buffer, drops, which variant) for diagnosing provider problems | P T | 2 | none |
| L18 | **Channel search** (name, number, group), also by voice on TV | P T | 1 | none |
| L19 | **Hide channels/groups** you never watch (per device) | P T | 2 | none |

### 3.2 TV guide

| Id | Feature | Dev. | Phase | Server |
|---|---|---|---|---|
| G1 | **Grid guide** (channels × time), 5 days, current time line | P T | 1 | App API `guide` (paged) |
| G2 | **Per-channel day view** (like the calendar page in the browser) | P | 1 | same |
| G3 | **Programme details**: description, start/end in local and Dutch time, channel variants | P T | 1 | same |
| G4 | **Record from the guide** with the same padding and 4-hour/split rules as `/guide/record`, and the new overlap check: the app shows the conflict message before saving | P T | 1 | App API `recordings` POST |
| G5 | **Remind me**: local notification 5 min before a programme starts, with "watch now" | P | 2 | none (local) |
| G6 | **Search the guide** ("PSV", "Formule 1", "Champions League") across all days | P T | 1 | App API `guide/search` |
| G7 | **Sports view**: only sport channels, grouped by competition words in the title | P T | 2 | none (client filter) |
| G8 | **"Planned" badges** in the guide for everything that will be recorded (manual and automatic), "partial" and "rerun" as on the auto-record page | P T | 1 | App API `upcoming` |
| G9 | **Turn a guide entry into a rule**: "record every *Sinterklaasjournaal*" creates an EPG rule (owner) | P | 3 | App API `rules` |

### 3.3 Recordings

| Id | Feature | Dev. | Phase | Server |
|---|---|---|---|---|
| R1 | **Library**: all recordings from the Pi and srv01 in one list, newest first, grouped (Football, F1, Other) with badges *partial*, *rerun*, *switched channel* | P T | 1 | App API `library` |
| R2 | **Source choice per recording**: srv01 when at home or on Tailscale (faster, no Cloudflare), Pi otherwise; automatic, can be overridden | P T | 1 | none (probe) |
| R3 | **Jump points** "▶ Aftrap", "▶ 2e helft", "▶ Start" as buttons and as marks on the seek bar | P T | 1 | App API exposes `markers.json` |
| R4 | **Resume**: continue where you stopped, on any device (phone → TV) | P T | 2 | App API `progress` |
| R5 | **Watched / unwatched** state, "new" badge, filter "not watched yet" | P T | 2 | App API `progress` |
| R6 | **Spoiler-free mode** (default on): no scores anywhere, thumbnails taken from before kick-off, ESPN data used only for jump points | P T | 1 | none |
| R7 | **Upcoming** list: scheduled, recording now (with live progress and size), waiting for the stream, conflicts, skipped | P T | 1 | App API `upcoming` |
| R8 | **Cancel** a scheduled or running recording (same as the admin Cancel button: stops, deletes the partial file, auto-record will not re-add it) | P T | 1 | App API (wraps existing cancel logic) |
| R9 | **Edit** a scheduled recording (times, title) with the overlap check | P | 2 | App API |
| R10 | **Delete** finished recordings (on the Pi; on srv01 only when the owner allows it) | P T | 2 | App API |
| R11 | **Download to phone** for offline viewing (flights, bad hotel Wi-Fi) | P | 3 | none (Range download) |
| R12 | **Share a clip**: pick start/end, the server cuts it with ffmpeg stream copy (no re-encoding) and returns a file to share | P | 4 | App API `clips` (ffmpeg -c copy) |
| R13 | **Storage view**: Pi disk free, reserve, what the cleanup will remove when; srv01 disk | P | 2 | App API `status` |
| R14 | **Recording quality report**: drops, restarts, channel switches (from the recorder's notes) | P | 2 | App API `library` (error field) |
| R15 | **Thumbnails** (one frame per recording, from before kick-off) | P T | 3 | ffmpeg single frame on srv01 at sync time |

### 3.4 Auto-record

| Id | Feature | Dev. | Phase | Server |
|---|---|---|---|---|
| A1 | **Rules list** with on/off switch (same as `/admin/autorecord`) | P | 2 | App API `rules` |
| A2 | **Coming up** from all rules, next 30 days, with *conflict* explanations ("overlaps F1 race, priority 10") | P T | 1 | App API `upcoming` |
| A3 | **Skip this one** for a planned item (writes `skipped` like `autorecord skip`) | P T | 1 | App API |
| A4 | **Un-skip** (undo a skip) | P | 2 | App API |
| A5 | **Plan now** button (runs the planner instead of waiting 30 min) | P | 2 | App API |
| A6 | **New rules** from the phone: team (pick from ESPN team search), F1, TV-guide title, with priority and margins | P | 3 | App API `rules` POST |
| A7 | **Priority editor**: drag rules into order (lower number wins) | P | 3 | App API |
| A8 | **Team pages**: PSV fixtures for the coming weeks with "recorded / not in guide yet / skipped" per match | P T | 2 | App API (ESPN data already fetched by the planner) |

### 3.5 Phone extras

| Id | Feature | Phase |
|---|---|---|
| X1 | **Home-screen widget**: stream status (free / watching / recording), next recording, one-tap cancel | 2 |
| X2 | **Quick Settings tile**: "Stream: free" / "Recording: PSV – AZ until 22:05" | 2 |
| X3 | **App shortcuts** (long-press icon): Favourites, Guide, Recordings, Upcoming | 1 |
| X4 | **Remote for the Android TV app**: browse on the phone, "play on TV" sends the item to the TV app on the same account | 3 |
| X5 | **Share a playlist link** with family (owner): creates a viewer with a short code and shows a QR code | 3 |
| X6 | **Pair the TV** by scanning the code the TV shows (see [§9.2](#92-signing-in-on-a-tv-without-typing)) | 1 |

### 3.6 Android TV extras

| Id | Feature | Phase |
|---|---|---|
| T1 | **Leanback/Google TV launcher** entry with banner | 1 |
| T2 | **Home screen rows** (Watch Next): "Continue watching" recordings and "New recordings" | 2 |
| T3 | **Voice search** through the remote ("PSV", "ESPN 1") | 2 |
| T4 | **Channel numbers** and number-key zapping | 1 |
| T5 | **Start on live TV**: open the app straight into the last channel (like a set-top box) | 2 |
| T6 | **Screensaver-safe playback** (keep screen on while playing, normal screensaver when paused) | 1 |
| T7 | **Frame-rate matching** (50 Hz European sport stays 50 Hz) where the box supports it | 2 |

### 3.7 Owner / system (only for the admin account)

| Id | Feature | Phase |
|---|---|---|
| S1 | **System status**: Pi CPU load, temperature, RAM, disk, services up/down (tv-proxy, recorder, media, cloudflared), srv01 reachable, last nightly sync | 2 |
| S2 | **Provider status**: account active, expiry date (04-09-2027), connections in use (0/1) | 2 |
| S3 | **Viewers**: list, enable/disable, new token / new short code, allowed channels by group | 3 |
| S4 | **Logs**: recorder (retries, failovers, cancels), auto-record runs, cleanup runs | 3 |
| S5 | **Restart a service** (with confirmation) | 3 |
| S6 | **Cleanup report** (what the next run will delete) and "run now" | 3 |
| S7 | **Security**: active app devices, revoke a device, admin logins | 2 |

---

## 4. Screens — phone

Bottom navigation with five tabs. Material 3 with dynamic colour off (fixed dark
theme, like the web pages: dark blue background, cyan and green accents).

### 4.1 Live

```
┌──────────────────────────────────────┐
│  ● Stream free                ⚙     │  ← L8 status chip (tap: details)
├──────────────────────────────────────┤
│  ★ Favourites                        │
│  [ESPN 1]  [ESPN 2]  [Viaplay]  [+]  │  ← horizontal cards, now-playing line
├──────────────────────────────────────┤
│  Netherland – Sport            (64)  │
│   ESPN 1    Eredivisie: PSV – AZ  ▓▓░ │
│   ESPN 2    NAC – Ajax            ▓░░ │
│   Ziggo Sport  ...                   │
│  Türkiye                       (120) │
│   ...                                │
└──────────────────────────────────────┘
```

Tap a channel → player. Long-press → choose quality, add to favourites, open
in guide, record now (until end of programme).

### 4.2 Player (phone)

Full screen landscape; portrait shows the player on top and now/next plus
nearby channels below. Controls: play/pause (live: only when timeshift is
available), audio track, quality variant, PiP, sleep timer, cast-to-TV-app
(X4), stream health. Swipe up/down = next/previous channel. Double-tap left/right
= −10/+30 s on recordings.

Jump-point buttons appear above the seek bar on recordings: **▶ Aftrap**,
**▶ 2e helft**; the seek bar shows small marks at those points.

### 4.3 Guide

Grid with sticky channel column and time header; pinch to change the time
scale; "Now" button; day chips (Today, Sun, Mon, ...). Toggle Favourites / All /
Sport. Programmes that will be recorded show a red dot; partial in amber;
reruns in blue (same colours as the auto-record page).

### 4.4 Recordings

Segmented: **Library** | **Upcoming**.

- Library: cards with title (spoiler-free), date in local time, length, source
  icon (Pi cloud / home), watched state, badges. Filters: unwatched, football,
  F1, other. Swipe left = delete (with undo).
- Upcoming: timeline of the next days. Running recording on top with live size
  and "Cancel". Waiting/conflict/skipped items explained in one sentence.

### 4.5 More

Auto-record rules, team pages, storage, settings, owner section, about.

---

## 5. Screens — Android TV

Built with Compose for TV (`androidx.tv:tv-material`, stable since 1.0) and
designed for a D-pad: everything reachable with up/down/left/right/OK/back, no
touch required, focus always visible.

### 5.1 Home

Rows (like the Google TV home screen):

1. **Continue watching** (recordings with resume points)
2. **Favourites live** (channel cards with now-playing and progress)
3. **New recordings**
4. **Coming up** (next recordings, conflicts in red)
5. **Groups** (Netherland – Sport, Türkiye, ...)

A status strip at the top: stream free / in use by a recording, time, and
Dutch time if different.

### 5.2 Live player (TV)

- OK: mini guide overlay (L7) with now/next for the channel list.
- Up/down or CH+/CH−: zap. Digits: channel number. Back: hide overlay, second
  back leaves the player.
- Left/right on a recording: −10 s / +30 s; long-press: scrub.
- Menu / settings key: audio track, quality variant, sleep timer, stream
  health.

### 5.3 Guide (TV)

The grid from §4.3 with large focusable cells; OK on a programme opens details
with **Watch**, **Record**, **Remind** buttons.

### 5.4 Recordings and upcoming (TV)

Same content as the phone. Opening a football recording shows three big
buttons: **From the start**, **▶ Aftrap**, **▶ 2e helft**.

---

## 6. Playback in detail

The player is AndroidX Media3 ExoPlayer for every kind of content.

### 6.1 Live channels

- Primary URL: the media relay `https://tv.berrie.uk/tv/<code>/<slug>.ts`
  (same as the LG TV uses). It gives a 64 MB RAM buffer on the Pi, a 5 s
  pre-buffer, and enforces recording priority.
- The provider sends **continuous MPEG-TS even behind `.m3u8` URLs**. The app
  must therefore build a `ProgressiveMediaSource` with the TS extractor
  explicitly instead of trusting the file extension (an HLS source would fail,
  exactly as SS IPTV on the LG did before the `.ts` URLs).
- Enable `FLAG_DETECT_ACCESS_UNITS` on the TS payload reader factory: some
  provider channels have no access-unit delimiters, which makes playback stall
  otherwise.
- Load control tuned for live: start after ~2 s of buffer, keep up to 30 s.
- If the relay answers 503 or plays the busy clip, the app does not show the
  clip but its own busy screen (§7).
- Fallback: `/live/<slug>.m3u8?token=` through tv-proxy (no buffer, no
  priority logic), used only when the media service is down.

### 6.2 Recordings

- Progressive MPEG-TS with HTTP Range: seekable. Recordings that were joined
  from parts have timestamp jumps; ExoPlayer's seek bar can then be wrong (one
  srv01 copy reports 34 minutes for a 2-hour match). The app therefore takes the
  **length and positions from the server** (recording start/end and the byte
  index in `markers.json`) and seeks **by byte position** using the `skip`
  endpoint when the stream's own timestamps cannot be trusted. Jump points
  always use `skip`, so they are exact.
- Source order: srv01 (if reachable within 1 s) → Pi. A recording that only
  exists on srv01 is shown with a home icon and is playable only at home or
  over Tailscale.

### 6.3 Jump points

From `<recording>.markers.json` (written by `app/markers.py`):

```json
{"markers": [{"label": "Aftrap", "at": 1795888006.0, "byte": 3760000000},
             {"label": "2e helft", "at": 1795891657.0, "byte": 7520000000}],
 "index": [[1795887310.1, 1048576], ...]}
```

The `index` (time → bytes every 10 s) also lets the app show a correct clock
on the seek bar ("18:47" instead of a broken stream time) and seek to any
wall-clock moment exactly.

### 6.4 Watching a recording that is still running

While the recorder writes `name.partN.ts`, the app can play that growing file
(L10/L11): it costs no provider connection. Needs a small server endpoint that
serves the current part and keeps the response open while the file grows
("tail -f" over HTTP). This is the cheap way to watch and record the same
channel at the same time, and it gives pause/rewind for free.

### 6.5 Codecs and formats on the devices

| Content | S9 (Exynos 9810 / SD845) | S21 (Exynos 2100 / SD888) | Android TV |
|---|---|---|---|
| H.264 1080p50 (most channels) | hardware | hardware | hardware |
| HEVC 2160p (ESPN 4K, Ziggo 4K) | hardware, but heavy on Wi-Fi/mobile; default off | hardware | box dependent |
| AC-3 / E-AC-3 audio | not on all phones → ExoPlayer FFmpeg audio extension | same | passthrough to TV/soundbar where possible |
| MP2 audio (some DVB channels) | FFmpeg extension | same | same |

Shipping the Media3 FFmpeg audio decoder extension avoids "video but no
sound" on channels with AC-3 audio.

---

## 7. The one-stream rule in the app

The app is the first client that can *explain* the limit instead of failing.

**Status model** (from the App API, pushed as events):

```
stream: free | watching(device, channel) | recording(id, title, until) | starting_soon(id, title, at)
```

Rules the app follows:

1. Before playing a live channel, the app checks `status`. If a recording runs
   or starts within 2 minutes, it says so and offers: *watch the recording live*
   (L10), *watch something recorded*, or *cancel the recording* (owner).
2. While playing, the app listens for `starting_soon`. One minute before a
   recording takes the stream, it shows a full-width notice on the player with
   the title and time. The server stays in charge: at the start time the relay
   stops the stream as it does now.
3. When the stream is taken, the player switches to the app's busy screen
   (title, end time, progress) and returns to the channel by itself when the
   recording ends.
4. Two devices: if the phone starts watching while the TV is watching, the
   provider refuses (one connection). The app shows "In use on *Woonkamer TV*"
   instead of an error, with *take over* (stops the other device's stream).
5. Recording from the guide or the app always runs the overlap check from
   `app/conflicts.py`, and shows its message before saving.

No interactive "who gets the stream" question is asked; recordings keep their
priority (see [§18](#18-deliberately-left-out)).

---

## 8. Server changes needed (App API)

A new sub-application `/api/app/v1` in tv-proxy, next to the management API.
It is scoped to **one viewer** and authenticated with **device tokens** (one
per phone/TV, revocable), not with the viewer's playlist token and not with the
admin cookie.

### 8.1 Authentication

| Endpoint | Purpose |
|---|---|
| `POST /api/app/v1/pair/start` | TV/phone asks for a pairing code → `{code: "K7Q-4MD", poll_id, expires_in: 600}` |
| `POST /api/app/v1/pair/approve` | Called by an already signed-in phone (or the admin page) with the code → links it to a viewer |
| `POST /api/app/v1/pair/poll` | The new device polls with `poll_id` → `{device_token}` once approved |
| `POST /api/app/v1/login` | Alternative for the first phone: viewer short code + admin approval |
| `DELETE /api/app/v1/devices/{id}` | Revoke a device |

Device tokens: 32 random bytes, stored hashed (SHA-256, like `api_tokens`),
sent as `Authorization: Bearer`. Each request records `last_seen` and the
device name ("Galaxy S21", "Woonkamer TV").

### 8.2 Data endpoints

| Method + path | Returns |
|---|---|
| `GET /me` | viewer name, role (viewer/owner), short code, time zone preference |
| `GET /channels?since=` | allowed channels: id, slug, name, group, logo, number, base name + quality (for L4); ETag so unchanged lists cost nothing |
| `GET /guide?from=&to=&channels=` | programmes, paged per channel set; ETag |
| `GET /guide/now` | now/next for all allowed channels (one small call) |
| `GET /guide/search?q=` | matches across 5 days |
| `GET/PUT /favorites` | channel ids |
| `GET /status` | stream state (§7), Pi disk, next recording |
| `GET /events` | Server-Sent Events: `status`, `recording.started/finished/failed/cancelled`, `planner.changed` |
| `GET /library` | recordings: id, title, start/end UTC, length, size, status, badges, notes, sources `[{where: "pi", url}, {where: "home", url}]`, markers, watched/progress |
| `GET /upcoming?days=30` | scheduled + auto-record items with state and explanation |
| `POST /recordings` | schedule (channel, start, end or programme id, padding) → 201, or 409 with the conflict message |
| `PATCH /recordings/{id}` | change times/title (overlap check) |
| `POST /recordings/{id}/cancel` | same logic as the admin Cancel button |
| `DELETE /recordings/{id}` | delete a finished recording |
| `POST /autorecord/skip` / `unskip` | by rule + match key |
| `GET/PATCH /autorecord/rules` | list, on/off, priority (owner) |
| `POST /autorecord/run` | plan now (owner) |
| `PUT /progress/{recording_id}` | `{position_byte, position_s, watched}`; `GET /progress` for all |
| `GET /system` | owner only: services, CPU, temperature, RAM, disk, srv01, sync, provider account |
| `GET /app/latest` | latest APK version and download URL (§15) |

### 8.3 Cost on the Pi

- All list endpoints are filtered by the viewer's allowed channels in SQL
  (never load all ~86k channels).
- ETags on channels and guide; the app caches both in Room and refreshes the
  guide at most every 6 hours (it only changes when the EPG import runs).
- `/events` is one long-lived connection per device with a heartbeat every
  30 s; the server pushes only small JSON messages.
- No thumbnails or transcoding on the Pi; thumbnails (R15) are made on srv01.

---

## 9. Security

### 9.1 Prerequisites on the server

1. **Fix the admin session cookie first** (it is unsigned today; anyone who
   knows the admin email can forge it) and set a real `TVPROXY_CSRF_SECRET`.
   The App API must not reuse the admin cookie at all.
2. Rate-limit pairing and login (the management API's failure counter can be
   reused).
3. Viewer playlist tokens stay as they are for the LG TV; the app never needs
   or stores them except to build media URLs, which the App API returns.

### 9.2 Signing in on a TV without typing

The TV shows a short code and a QR code. The phone (already signed in) scans
it or types the code → `pair/approve`. The TV receives its own device token.
No passwords on the TV, and the TV can be revoked separately.

### 9.3 On the device

- Device token stored with Jetpack DataStore, encrypted with a key from the
  Android Keystore (Google Tink AEAD). `EncryptedSharedPreferences` is not used:
  the `androidx.security:security-crypto` library is deprecated.
- Android backup excluded for the token (`dataExtractionRules`), so a restored
  phone must pair again.
- Network security config: HTTPS only for `tv.berrie.uk`; cleartext HTTP
  allowed **only** for the srv01 addresses (`192.168.1.35`, `100.92.103.112`),
  because the home media service has no TLS. Media URLs contain a token, so
  they are never logged by the app.
- Optional app lock with the phone's fingerprint/face (BiometricPrompt) for
  the owner section.

---

## 10. App architecture

### 10.1 Stack

| Area | Choice |
|---|---|
| Language | Kotlin, coroutines + Flow |
| UI phone | Jetpack Compose, Material 3 |
| UI TV | Compose for TV (`androidx.tv:tv-material`) |
| Player | AndroidX Media3 (ExoPlayer, MediaSession, UI), FFmpeg audio extension |
| Network | OkHttp + Retrofit (kotlinx.serialization), OkHttp SSE for `/events` |
| Storage | Room (channels, guide, library cache), DataStore (settings, encrypted token) |
| Background | WorkManager (guide refresh, downloads, widget updates) |
| DI | Hilt |
| Images | Coil (channel logos, cached) |
| Build | Gradle with version catalog; minSdk 29, targetSdk/compileSdk = current |

### 10.2 Modules

```
app/                  one APK; phone and TV entry activities
core/model            data classes (Channel, Programme, Recording, Marker, StreamStatus)
core/network          App API client, SSE client, source probing (srv01 vs Pi)
core/data             repositories, Room database, sync, offline cache
core/player           Media3 setup (TS extractor flags, load control, byte seeking,
                      jump points, busy screen logic), MediaSessionService
core/security         token store (DataStore + Tink), pairing
feature/live          channel list, favourites, zapping
feature/guide         grid, search, details, reminders
feature/recordings    library, upcoming, cancel, downloads
feature/autorecord    rules, team pages
feature/system        owner screens
ui/phone              phone screens + navigation
ui/tv                 TV screens + navigation (Compose for TV)
```

### 10.3 Data flow

- On start: cached channels and guide are shown immediately; the network
  refresh happens in the background (ETag → usually "304 Not Modified").
- `/events` keeps status, upcoming and library live; when the connection drops,
  a 60 s poll of `/status` takes over.
- Progress (R4) is saved every 15 s while playing and on pause/stop; conflicts
  between devices: the newest timestamp wins.

---

## 11. Device specifics: S9, S21, Android TV

### Samsung Galaxy S9

- **Android 10 is its final version**, so the app's minSdk is 29.
- 4 GB RAM: keep the guide in Room and page it; never hold 5 days × 774
  channels in memory. Limit the image cache.
- Picture-in-picture works (Android 8+). Notification permission is not a
  runtime permission on Android 10.
- Default to HD instead of FHD on mobile data; 4K off.

### Samsung Galaxy S21

- Android 15 (One UI 7) is its last major version; Samsung's security
  updates for the regular S21 ended in early 2026. The app must still run, but
  the phone itself no longer gets fixes.
- Android 13+: ask for the notification permission (`POST_NOTIFICATIONS`).
- Android 14+: foreground services must declare their type —
  `mediaPlayback` for the player service, `dataSync` for downloads.
- 120 Hz display: keep animations simple so the guide scrolls smoothly.

### Both Samsung phones

- **Battery optimisation**: Samsung puts apps it considers unused into
  "sleeping apps", which kills background work. The app asks the user to set
  it to "Unrestricted" when notifications are enabled, and explains why.
- Samsung's own video enhancer and "edge" features can be ignored.
- Edge-to-edge layout with proper insets (punch-hole camera on the S21).

### Android TV / Google TV

- Manifest: `android.software.leanback` *not required* (one APK for phone and
  TV); `android.hardware.touchscreen` required=false; a TV activity with the
  `LEANBACK_LAUNCHER` category; a 320×180 banner.
- Every screen works with a D-pad only; focus restored when coming back.
- Watch Next integration for "Continue watching" (T2).
- Overscan-safe margins (48 dp sides, 27 dp top/bottom).
- Weak boxes: limit buffer size; HEVC 4K only if the box reports a decoder.
- Note: the living-room LG TV runs webOS, not Android; it keeps using the M3U
  playlist. The Android TV app is for an Android TV/Google TV box (or a TV that
  runs Google TV).

---

## 12. Notifications

Delivery without Google Firebase (no Google project or keys needed, works on
de-Googled devices):

1. **Primary: the `/events` stream** while the app is open or playing.
2. **Background: a self-hosted ntfy server** (small, could run on srv01) or
   UnifiedPush; the Pi posts one HTTPS message per event. If that is not wanted,
   WorkManager polls `/status` every 15 minutes (less timely, uses more battery).

Notification types (each can be switched off):

| Type | Example | Default |
|---|---|---|
| Recording started | "Recording *PSV – AZ* on ESPN 1 FHD" | on |
| Recording finished | "*PSV – AZ* recorded, 2 h 15 min — ▶ Aftrap" (no score) | on |
| Recording failed / partial | "*F1 Race* only partly recorded: stream dropped 3×, switched to HD" | on |
| Channel switched | "Recording switched from ESPN 1 FHD to ESPN 1 HD" | off |
| Planner news | "PSV – AZ (Sat 20:00) is now in the guide and will be recorded" | on |
| Conflict | "F1 qualifying and PSV overlap; F1 has priority, PSV recorded partly" | on |
| Reminder (G5) | "*Studio Sport* starts in 5 min" | per item |
| System (owner) | "Pi disk below 15 GB", "srv01 sync failed", "provider account expires in 30 days" | on |

Notification text follows the spoiler rule: no scores, ever.

---

## 13. Offline and downloads

- Download a recording (R11) to the phone's app storage with WorkManager and a
  `dataSync` foreground service; resumable with HTTP Range.
- Downloads use srv01 when at home (no Cloudflare limits, faster), otherwise
  the Pi with a size warning (a match is 3–7 GB).
- Option: download only from a jump point (e.g. from kick-off), using the
  `skip` endpoint — saves 10–20 minutes of pre-match.
- Downloaded files play with the same player, including jump points (the
  markers are stored with the download).
- Automatic delete after watching, or after N days.

---

## 14. Settings

| Setting | Values |
|---|---|
| Spoiler-free mode | on (default) / off |
| Time shown | phone time zone (default), Dutch time, both |
| Default quality | FHD / HD / SD / automatic by network |
| On mobile data | allow live / recordings only / ask |
| Home detection | automatic (srv01 reachable) / always Pi / always srv01 |
| Start screen (TV) | home / last channel |
| Audio language | per channel, default Dutch |
| Notifications | per type (§12) |
| App lock | off / owner section / whole app |
| Downloads | location, auto-delete |
| Advanced | stream health overlay, buffer sizes, log export |

---

## 15. Distribution and updates

- Not on the Play Store (private system, provider content). The APK is signed
  with our own key and installed by sideloading ("install unknown apps" for the
  browser or file manager).
- Self-update: the Pi serves the latest APK and `GET /api/app/v1/app/latest`;
  the app checks once a day and offers the update (Android shows the install
  dialog; silent updates are not possible without the Play Store).
- On Android TV: install once via a file manager or `adb install` over the
  network; later updates through the same in-app updater.
- Version scheme: `yyyy.mm.n`; the server can mark a minimum version when the
  App API changes.

---

## 16. Testing plan

| Area | How |
|---|---|
| Unit | repositories, status model, byte↔time mapping from `markers.json`, conflict messages |
| UI | Compose UI tests for phone; D-pad navigation tests for TV (focus order) |
| Player | test streams: a recorded TS with joined parts and timestamp jumps, a TS without access-unit delimiters, AC-3 audio, HEVC 4K |
| One-stream | scripted: start live on phone → start live on TV → recording begins → recording ends; expected screens at every step |
| Devices | S9 (Android 10), S21 (Android 15), Android TV emulator (API 34) and one real Google TV box |
| Networks | home Wi-Fi (srv01), mobile data in Turkey (Pi via Cloudflare), Tailscale on, hotel Wi-Fi with captive portal, flight mode with downloads |
| Server | the existing pytest suite + tests for every App API endpoint (same style as `tests/test_admin.py`) |
| Soak | 3-hour live playback on the S9 (memory, heat), full F1 weekend with recordings and watching |

---

## 17. Roadmap and effort

Effort is for one developer familiar with Kotlin, Compose and Media3, and
includes server work. "Weeks" are full-time weeks.

| Phase | Content | Effort |
|---|---|---|
| 0 — server first | Fix admin cookie and CSRF secret; App API skeleton with device tokens and pairing; `channels`, `guide`, `status`, `library`, `upcoming`, `cancel`; tests | 1.5–2 weeks |
| 1 — usable app | Phone + TV: live (L1–L5, L8, L9, L12, L13, L18), guide (G1–G4, G6, G8), recordings (R1–R3, R6–R8), auto-record view + skip (A2, A3), pairing (X6), TV launcher and D-pad (T1, T4, T6) | 5–7 weeks |
| 2 — comfort | Resume and watched (R4, R5), events + notifications, widget and tile, mini guide, last channel, sleep timer, storage and status, rules on/off, team pages, Watch Next, voice search, owner status | 4–5 weeks |
| 3 — power features | Watching a running recording / live pause (L10, L11), downloads, rule editor, remote "play on TV", sharing playlists with QR, thumbnails on srv01, owner viewers/logs/restart | 4–6 weeks |
| 4 — later | Clip sharing, subtitles (see §18) | open |

Phase 0 is valuable on its own: the security fix and a clean JSON API also
make the existing web pages faster and safer.

---

## 18. Deliberately left out

Decisions already taken for this system:

- **Interactive "who gets the stream" prompt** — not wanted; recordings keep
  their priority and the app only informs (§7).
- **Ad detection / Comskip on srv01** — not wanted; jump points cover what
  matters for football and F1.
- **Subtitles / translation (whisper on srv01)** — not now; can come back in
  phase 4.
- **Catch-up from the provider's archive** — impossible: none of the 5,411
  channels has an archive (checked 29-11-2026).
- **Chromecast** — the LG TV and the planned Android TV app cover the TV; Cast
  would need a separate receiver app.
- **Transcoding** — the Pi cannot, and srv01 would only be needed for very low
  bandwidth; not planned.

---

## 19. Open questions

1. Which Android TV device will be used (Google TV Streamer, Chromecast with
   Google TV, Nvidia Shield, a Philips/Sony Google TV)? It decides 4K/HEVC and
   frame-rate matching.
2. Who else gets the app (family members as separate viewers)? That decides how
   much of the owner section is needed.
3. Notifications: run a small ntfy server on srv01, or accept 15-minute
   polling?
4. Should deleting recordings from the app also delete the srv01 copy, or is
   srv01 the permanent archive?
5. Language of the app: Dutch, English, or both (recording titles are Dutch
   anyway)?
6. Is the app developed by us here (with Claude doing the server parts and the
   Kotlin code), or handed to an Android developer with this document?
