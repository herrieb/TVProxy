# More features (spec, 1 Dec 2026): details & trailers, subtitles, search + reminders, cast, downloads, mini player, song history

Order: server (app/, then deploy to the Pi) and the webOS app (1.15.0); Android + desktop (2026.12.18, versionCode 18)
in parallel against this contract. All under `/api/app/v1`, Bearer token, JSON, times in Unix seconds.
Unknown / not available → empty lists or `null`, never an error the app has to special-case.

## 0. Play/pause (done on webOS in c6a113e)
Films, series episodes, recordings, locked videos: a visible ⏸/▶ button on the player bar; OK (TV) or a tap
pauses/plays; while paused the bar stays visible with "Paused". Android TV: D-pad centre pauses (not only the
media key). Phone and desktop: a clear play/pause button on the player controls, Space on desktop.

## 1. Film details & trailer (TMDB, cached on the Pi as today)
`GET /details?film=<home film id>` | `?vod=<provider vod id>` | `?show=<series show id>` →
```json
{"tmdb_id": 238, "kind": "movie" | "tv", "title": "The Godfather", "year": "1972", "overview": "…", "rating": 8.7,
 "runtime_min": 175, "genres": ["Drama", "Crime"], "director": "Francis Ford Coppola",
 "cast": [{"name": "Marlon Brando", "character": "Don Vito Corleone", "photo": "https://…/img/…" | ""}],
 "trailer": {"youtube": "UaVTIH8mujA", "url": "https://www.youtube.com/watch?v=UaVTIH8mujA", "name": "Official Trailer"} | null,
 "subtitles": true}
```
TMDB `movie/{id}?append_to_response=credits,videos` (`tv/{id}` for shows); max 10 cast; trailer = the first
YouTube video of type Trailer (official first, then any language: prefer en, nl, tr). Not found → 404 NOT_FOUND.
Apps: a details page/dialog for films and series (poster, facts, overview, cast row, buttons Play / Trailer /
Subtitles). Trailer: webOS launches the YouTube app (`com.webos.applicationManager/launch`, id
`youtube.leanback.v4`, `params: {contentTarget: "https://www.youtube.com/tv?v=<key>"}`); Android starts an
ACTION_VIEW intent with the url (YouTube app or browser); desktop opens the url in the browser.

## 2. Subtitles (OpenSubtitles REST API, key in the Pi `settings` as `opensubtitles_key`, set via Admin → Media)
`GET /subtitles?film=…|vod=…` → `{"available": true, "items": [{"id": "1234567", "lang": "nl", "name": "Nederlands",
"release": "The.Godfather.1972.1080p…", "downloads": 52000}]}` — languages nl, en, tr (that order, best 3 per
language by download count). No key → `{"available": false, "reason": "NO_KEY", "items": []}`. Search by TMDB id
(`tmdb_id` for films, `parent_tmdb_id` + season + episode for episodes) and cache the list 7 days.
`GET /subtitles/<id>.vtt` → WebVTT (text/vtt), converted from SRT on the Pi and kept on disk (small; delete after
60 days unused). The download needs `POST /download` with the key; OpenSubtitles limits downloads per day: on
429/quota answer 503 `SUBTITLE_LIMIT` with a message. `/subtitles/<id>.vtt` is a media path (signed link via
`/media-link` like `/vod/`) because `<track>` cannot send headers.
Apps: player option "Subtitles: Off / NL / EN / TR …"; remember the last language per account on the device
and turn it on by itself for the next film when that language exists. webOS: `<track kind="subtitles">` with the
signed link. Android: Media3 `SubtitleConfiguration` (MimeTypes.TEXT_VTT). Desktop: mpv `sub-add`.

## 3. Search everything + reminders
`GET /search?q=` (≥ 2 letters) → one search over channels, guide (now → 7 days), provider + home films, series
and radio stations of this viewer:
```json
{"channels": [{"channel_id": 12, "name": "NL: ESPN 1"}], "programmes": [ …as /guide/search items…, plus
 "recording": {"id": 5, "state": "planned"|"recording"|"completed"} | null, "reminder": true|false ],
 "films": [{"id": "p555" | "<film id>", "vod": 555 | null, "title": "…", "year": "…", "poster": "…"}],
 "series": [{"id": "s3f…", "title": "…", "year": "…", "poster": "…"}],
 "radio": [{"id": 4, "name": "Slow Türk", "logo": "…"}]}
```
Max 20 per kind, folded matching (accents, case, word order) like the apps' film search.
Reminders: `GET /reminders` → `{"items": [{"program_id", "channel_id", "channel", "title", "start", "end"}]}`
(future only), `POST /reminders {"program_id"}`, `DELETE /reminders/<program_id>`. Per viewer, a table on the
Pi; past ones are deleted. Apps: a Remind me / Record button on every programme (search, guide, Today);
2 minutes before the start: TV/desktop show a dialog "Starts in 2 min — Watch / Close"; Android phone a
notification (AlarmManager, exact if allowed else inexact) that opens the channel; Android TV the dialog
while the app is open. The existing guide search UI moves to this one search (a Search item in the menu).

## 4. Cast (play on another device of the same account)
Every app that can play announces itself: `POST /devices/hello {"device_id": "<random, kept on the device>",
"name": "Living room TV", "kind": "webos"|"androidtv"|"phone"|"desktop", "can_play": true}` every minute while
open. `GET /devices` → `{"items": [{"device_id", "name", "kind", "seen_at", "playing": "…"|""}]}` (seen in the
last 3 min, same account, without the asking device via `?self=<device_id>`).
`POST /cast {"device_id": "…", "item": {"kind": "live", "channel_id": 12} | {"kind": "film", "film_id": "…"} |
{"kind": "provider", "vod": 555} | {"kind": "episode", "vod": 556, "show_id": "s3f…"} |
{"kind": "recording", "recording_id": 45} | {"kind": "radio", "station_id": 4}, "position_s": 812}` → 202.
`GET /cast/next?device_id=…` → `{"item": {…} | null, "position_s": 0, "from": "Twan's phone"}`, polled every
4 s by a device while its app is open (TV, Android TV, desktop, phone); one item is taken once and expires after
60 s. Commands live in memory on the Pi (no table). The receiving app starts it at once with a toast
"From <from>". Apps: a "Play on…" button (cast icon) on the player and on details pages; shows the devices list;
on the phone after casting, the phone stops playing.

## 5. Downloads (Android phone/tablet only)
Films, episodes and recordings: "Download" on the details page → the app asks `/media-link` and downloads with
Range/resume into app storage (`getExternalFilesDir("downloads")`), one at a time, Wi-Fi only by default (setting),
with a progress notification (foreground service / WorkManager). A Downloads screen (More → Downloads): size,
delete, play offline. Offline play saves progress locally and sends it (`PUT …/progress`) when online again.
Show the free space; refuse when less than the file size + 500 MB. No server change.

## 6. Mini player
Android phone: picture-in-picture (enterPictureInPictureMode on Home / user leave, 16:9, play/pause action)
for live, films and recordings. Desktop: a "Mini player" button: small always-on-top window (mpv `ontop`,
`geometry=480x270-24-24`, no border) and back to full.

## 7. Radio song history
The Pi keeps what each station played: whenever `/radio/<id>/now` finds a title that differs from the last one,
it is added to `radio_history (station_id, title, at)` (keep 50 per station). Also while a viewer listens nobody
else polls, so this costs nothing extra. `GET /radio/<id>/history` → `{"items": [{"title": "Song", "artist":
"Artist", "raw": "Artist - Song", "at": 1764612345}]}` newest first, max 30, the current one included.
Apps: the radio screen shows "Played before" (time, artist – song); phone/desktop: tap → Spotify search
(`https://open.spotify.com/search/<artist song>`) or YouTube (`https://www.youtube.com/results?search_query=…`),
TV: list only.

## Server notes (as built, 1 Dec 2026)
- **`GET /devices` keeps its old meaning** (the device-management list of signed-in devices) unless the query has
  `self` (or `cast`): `GET /devices?self=<device_id>` is the cast list above. `GET /cast/devices[?self=…]` is the
  same cast list. Apps: always send `?self=<own device_id>`.
- `POST /devices/hello` may also send `"playing": "NL: ESPN 1"` (shown in the list, else `""`). The device_id is
  4–80 characters of letters, digits, `_ . : -`.
- `POST /cast` may also send `"from_device_id": "<own device_id>"`: `from` is then the name from that device's hello
  (else the signed-in device name). 404 `NOT_FOUND` when the target has not said hello in the last 3 minutes;
  422 for an unknown kind or a missing id (`channel_id` / `film_id` / `vod` / `recording_id` / `station_id`).
- `POST /reminders` → 201 `{"item": {…as in the list…}}`; 404 unknown programme, 422 already started.
  `DELETE /reminders/<program_id>` → 204.
- `/search` programme items also have `"channel": "NL: ESPN 1 FHD"`. Matching: every word typed is the start of a
  word in the title (accents and case folded). Programmes: titles only, from now to 7 days ahead.
- `/details` also has `"poster"` (through `/img`). `subtitles` is true when the server has an OpenSubtitles key.
- `/subtitles`: with a key but no TMDB match → `{"available": true, "reason": "NOT_FOUND", "items": []}`;
  OpenSubtitles down → `reason: "UPSTREAM"`. Only ids from a `/subtitles` list can be fetched as `.vtt`.
- `/radio/<id>/history`: `title`/`artist` split at the first " - " (no " - " → artist `""`).
