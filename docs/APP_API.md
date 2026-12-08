# App API reference (`/api/app/v1`)

The API the Android app (phone and Android TV) uses. Code: `app/app_api.py`,
tests: `tests/test_app_api.py`. Design background: `docs/ANDROID_APP.md`.

Base URL: the server's public URL, e.g. `https://tv.berrie.uk/api/app/v1`
(Pi) or srv01's address. The same code runs on both servers; each has its own
accounts, channels and recordings.

## Conventions

- JSON in and out. Times are **Unix seconds (UTC)**; show them in the phone's
  time zone. Recording titles are Dutch.
- Errors: `{"error": {"code": "RECORDING_CONFLICT", "message": "…"}}` with a
  matching HTTP status. Show `message` to the user as is.
- Auth: `Authorization: Bearer <device token>` on every call except `/login`.
  401 means the device was signed out: go back to the login screen.
- Lists with an `ETag` header (`/channels`, `/guide`, `/library`): send it back
  as `If-None-Match`; `304` means use the cached copy.
- Roles: `owner` and `admin` can do everything below; `viewer` accounts are
  app-only (no `/admin`), always act as their linked viewer, and cannot use the
  owner/admin endpoints (marked **M**).

## Sign in

### `POST /login`
```json
{"email": "twan@…", "password": "…", "device_name": "Galaxy S21",
 "platform": "phone", "app_version": "2026.12.1", "viewer_id": null}
```
- `201` → `{"token": "…", "device": {...}, "account": {"id","email","name","role"},
  "viewer": {"id","name","short_code","short_enabled"}}`. Store the token
  encrypted (DataStore + Tink); never log it.
- `409 CHOOSE_VIEWER` (owner/admin with several viewers and no obvious match):
  `error.viewers = [{"id","name"}]`; ask the user and repeat with `viewer_id`.
- `401 INVALID_LOGIN`, `403 NO_VIEWER` (viewer account not linked),
  `429 RATE_LIMITED` (10 failures per 15 min per address).

### `POST /logout` → 204 (this device's token stops working)
### `GET /devices` → `{"items": [{id, name, platform, last_seen_at, last_ip, app_version, email, viewer, current}]}`
### `DELETE /devices/{id}` → 204 (own devices; owner: any)

## Me

### `GET /me`
```json
{"account": {...}, "viewer": {...}, "device": {"id", "name", "platform"},
 "server": {"name": "tv.berrie.uk", "public_url": "https://tv.berrie.uk", "api_version": "1",
            "time_zone": "Europe/Amsterdam", "recording_time_zone": "Europe/Amsterdam",
            "live_ts_relay": true, "home_copies": true, "max_recording_hours": 24}}
```
### `GET /viewers` **M** · `PUT /me/viewer {"viewer_id"}` **M** (switch this device)

## Channels and favourites

### `GET /channels?limit=2000&offset=0` (ETag)
```json
{"items": [{"id": 3573, "number": 1, "slug": "nl-espn-1-fhd", "name": "NL: ESPN 1 FHD",
            "group": "Netherland - Sport", "logo": "https://…",
            "base_name": "nl: espn 1", "quality": "FHD", "quality_rank": 0, "favorite": true,
            "streams": {"ts": "https://tv.berrie.uk/tv/abcd/nl-espn-1-fhd.ts",
                        "direct": "https://tv.berrie.uk/live/nl-espn-1-fhd.m3u8?token=…"}}],
 "total": 774, "offset": 0}
```
- Group channels with the same `base_name` into one entry; default to the
  lowest `quality_rank` (FHD > HD > plain > 4K > SD).
- Play `streams.ts` when present (Pi: buffered relay that respects recording
  priority). It is **continuous MPEG-TS**: use a progressive TS source with
  `FLAG_DETECT_ACCESS_UNITS`, not HLS. `direct` is the fallback (also MPEG-TS
  behind an `.m3u8` name on this provider).

### `GET /favorites` → `{"channel_ids": [...]}` · `PUT /favorites {"channel_ids": [...]}`

## Guide

### `GET /guide?from=&to=&channel_ids=1,2` (ETag; at most 7 days per call)
`{"items": [{"id", "channel_id", "start", "end", "title", "description"}], "from", "to"}`
### `GET /guide/now` → `{"items": [{"channel_id", "now": {…}|null, "next": {…}|null}], "at"}`
### `GET /guide/search?q=PSV` → up to 200 programmes in the coming 7 days

## Stream status (the one-stream rule)

### `GET /status`
```json
{"state": "free|watching|recording",
 "streams": [{"kind": "recorder|viewer", "channel_id", "channel", "since", "client", "mine"}],
 "recording": {"id", "title", "channel", "start", "end"} ,
 "next_recording": {...}, "starting_soon": false,
 "disk": {"free_bytes", "reserve_bytes", "recording_space_available"}, "at": 0}
```
- `recording`: a recording holds the provider stream until `recording.end`;
  live TV will show the server's busy clip. Offer "watch the recording live"
  (`/recordings/{id}/live`) instead.
- `starting_soon`: a recording starts within 2 minutes and will take the stream.

### `GET /events` (Server-Sent Events, one per device while the app is open)
Events: `status` (data = the `/status` JSON), `library` and `upcoming`
(data = `{"version": "…"}`: reload that list). Comment lines (`: ping`) every
20 s keep the connection alive; reconnect after 5 s when it drops.

## Recordings

### `GET /library` (ETag)
```json
{"items": [{"id": 148, "title": "Eredivisie: PSV - AZ", "channel": "NL: ESPN 1 FHD",
            "start", "end", "duration_s", "time_zone", "badges": ["partial", "rerun", "channel_switched"],
            "note": "…",
            "sources": [{"where": "server", "url": "…/recordings/148/file", "auth": true, "size": 7035534716},
                        {"where": "home", "url": "http://192.168.1.35:8090/…/files/thuis/…ts", "auth": false,
                         "verified": true}],
            "markers": [{"label": "Aftrap", "at": 1795888006, "byte": 3760000000},
                        {"label": "2e helft", "at": 1795891657, "byte": 7520000000}],
            "progress": {"position_s", "position_byte", "duration_s", "watched", "updated_at"} }]}
```
- Source order: `home` first when reachable (probe `GET <origin>/health` with a
  1 s timeout; only at home or on Tailscale), otherwise `server`. `auth: true`
  means: send the device token header.
- Jump points: play `…/file?skip=<byte>` (server) — the file then starts at
  that point and is seekable on its own. Labels never contain scores.

### `GET /recordings/{id}/file[?skip=<byte>]` — the recording (Range supported)
### `GET /recordings/{id}/live[?from=start]` — a **running** recording as a live
MPEG-TS stream, ~8 MB behind the edge (or from the start of the current part).
Costs no provider connection: use it to watch the channel that is being recorded.

### `GET /audio/live/{channel_id}` — the channel's sound only (ears-only)
MPEG-TS with only the first audio track (`Content-Type: video/mp2t`; ffmpeg `-vn -c:a copy`, no
transcoding), streamed until the client disconnects. Joins the channel's shared provider stream (a TV or
recording on the same channel: still one provider connection). Bearer token or a signed link
(`/media-link?path=/audio/live/<id>`). 404 unknown/not allowed channel; 409 `RECORDING` when a recording on
another channel needs the provider now (also ends a running audio stream); 503 `BUSY` when 2 audio-only
streams already run; 502 `UPSTREAM` when the provider refuses.

CORS: every App API answer, media included (also 206), has `Access-Control-Allow-Origin: *` and exposes
`Content-Length, Content-Range, Accept-Ranges` — so the webOS app can use `crossOrigin="anonymous"`
(Web Audio). The live streams (`/live/…`, `/tv/<code>/….m3u8`, `/proxy`, the relay's `/tv/<code>/<slug>.ts`)
and home media files carry the same headers.

### `POST /cast/google {"item": {…as /cast…}, "position_s": 0}` — Google Cast (Nest Hub, Chromecast)
→ `{"url", "content_type", "stream_type", "title", "subtitle", "image", "seekable"}`: a signed https HLS URL
(`/cg/<exp>-<hmac>/<session>/index.m3u8`, no header needed, CORS `*`) or, for radio, the station URL / a
signed relay `/cg/<exp>-<hmac>/radio/<id>`. 422 `NOT_CASTABLE` (HEVC/4K only). One cast at a time; it stops
60 s after the last fetch. Seeking a film = a new call with `position_s`. Details: docs/MORE-FEATURES.md §12.

### `GET /upcoming[?all=1]` (`all` **M**)
`{"items": [{"kind": "recording|autorecord", "id", "title", "channel", "channel_id", "start", "end",
"state": "scheduled|waiting|recording|cancelling|conflict|skipped", "note", "viewer", "badges",
"rule": {"id", "name", "key"}|null, "can_cancel", "can_edit"}]}`

### `POST /recordings`
`{"program_id": 123}` (guide entry; 5 min before and after) or
`{"channel_id", "start", "end", "title"}`. `201` → `{"recording": {...}, "note": "…"}`
(`note`: e.g. an automatic recording will be trimmed). `409 RECORDING_CONFLICT`
(one stream at a time; show the message), `422 TOO_LONG` (viewer accounts 4 h,
owner/admin 24 h), `403 CHANNEL_NOT_ALLOWED`.

### `PATCH /recordings/{id} {"start", "end", "title"}` — scheduled only, same checks
### `POST /recordings/{id}/cancel` — scheduled: removed; running: stopped and the
partial file deleted; auto-record will not schedule it again
### `DELETE /recordings/{id}` — a finished recording (file on this server too)

### `PUT /progress/{id} {"position_s", "position_byte", "duration_s", "watched"}` · `GET /progress`
Save every ~15 s while playing and on pause/stop. Progress is per account, so it
follows the user from phone to TV.

## The radio

### `GET /radio` → the stations (ETag): `{"items": [{id, name, country, stream_url, logo, hls}]}`
### `GET /radio/{id}/now` → `{"id", "title", "at"}` (the song that plays now)
### `GET /radio/{id}/history` → the songs the station played (the last 50)
### `POST /radio/{id}/record {"start", "end"}` — **record the station**
`201` → `{"recording": {"id", "title", "start", "end", "radio_id", "station"}, "song": "…", "until_stopped": true}`.
The title is the station and the song that was playing ("NPO Radio 1 - ABBA -
SOS"; a station that already puts its own name in the song title is not
repeated). The Pi takes the station's **own** stream, so this does **not** take
the provider's connection: a TV recording goes on at the same time. The
recording has no channel (`radio_id` instead of `channel_id`). **Without an
`end` the recording stops after an hour** (the standard); with an `end` it
stops then (`422 TOO_LONG` when it is longer than 4 h for a viewer account,
24 h for owner/admin). `{"until_stopped": true}` records until the user stops
it (no end). The user can stop it sooner with
`POST /recordings/{id}/stop` (below). `409 RECORDING_CONFLICT` (the same
station is already being recorded), `404 NOT_FOUND` (no such station).

### `POST /recordings/{id}/stop` — **end a running recording, keep the file**
`{"stopped": 42, "was": "recording", "kept": true}`. The recorder stops
ffmpeg (within 10 s), joins the parts and keeps the recording in the library.
Cancelling a radio recording (`POST /recordings/{id}/cancel`) does the same:
the music that was recorded is kept.

## The locked section (Adult)

A separate part of the app, behind a PIN that is set on the website
(Admin → Adult). The PIN is asked for once; the server gives the device a key
that goes in the header `X-Adult-Key` on every request below. The key is good
for 12 hours and belongs to that one device.

### `GET /adult` → `{"available": true, "unlocked": false, "categories": []}`
`available` is false when no category is switched on or no PIN is set: the app
then hides the menu item. The categories only come with a key.

### `POST /adult/unlock {"pin": "1234"}` → `{"key": "<exp>.<signature>", "expires": 1796178846}`
403 `WRONG_PIN` when the PIN is not right.

### `GET /adult/items?category=<id>&page=1` → `{"category": {"id", "name"}, "items": [{id, title, duration_s, category, poster}], "total"}`
100 videos per category are kept on the server, in the order of the site. An
empty category is filled in the background.

### `GET /adult/search?q=…` → `{"items": [...]}`
The titles of the videos that are already on the server (at least 2 letters).

### `POST /adult/refresh {"category": "<id>"}` → `{"categories": 1, "videos": 100, "failed": []}`
Fetches the videos of that category again. Without a category it fills all of
them: **M** only.

### `GET /adult/stream/{id}` — the video (Range supported)
The `<video>` element cannot send a header, so ask for a signed link first:
`GET /media-link?path=/adult/stream/<id>` (with the key in `X-Adult-Key`).

## Auto-record

### `GET /autorecord/rules` → `{"items": [{id, name, kind, priority, enabled, before_min, after_min, viewer_id, description}]}`
### `PATCH /autorecord/rules/{id} {"enabled", "priority"}` **M**
### `POST /autorecord/skip {"rule_id", "key"}` · `POST /autorecord/unskip {...}`
`key` comes from `/upcoming` (`rule.key`).
### `POST /autorecord/run` **M** — run the planner now → `{"report": [...]}`

## System **M**

### `GET /system`
`{"load": [1.2, 0.9, 0.8], "cpu_temp_c": 51.5, "memory": {...}, "disk": {...},
"services": {"tv-proxy": "active", …}, "home": [{"url", "reachable"}],
"provider": [{"connection", "status", "expires", "max_connections", "active_connections"}], "uptime_s"}`

## App updates

### `GET /app/latest` → `latest.json` from `TVPROXY_APP_DIR` plus a download `url`
```json
{"version": "2026.12.1", "code": 3, "file": "tvproxy-2026.12.1.apk", "sha256": "…",
 "min_code": 1, "notes": "…", "url": "https://…/api/app/v1/app/download/tvproxy-2026.12.1.apk"}
```
404 `NO_RELEASE` until an APK is published. Check the `sha256` before installing.

## Server configuration (environment, `/etc/tv-proxy.env`)

| Variable | Meaning |
|---|---|
| `TVPROXY_MEDIA_RELAY=1` | the media service serves `/tv/<code>/<slug>.ts` here (Pi) |
| `TVPROXY_HOME_FILES_URLS` | srv01 media file URLs for copies, comma-separated (LAN first, then Tailscale) |
| `TVPROXY_DISPLAY_TZ` | the household's time zone shown by default |
| `TVPROXY_SERVICES` | services listed in `/system` |
| `TVPROXY_APP_DIR` | folder with `latest.json` and the APK files (default `/var/lib/tv-proxy/app`) |
| `TVPROXY_SESSION_SECRET` | optional; otherwise `session.key` next to the database |
