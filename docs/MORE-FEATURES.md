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

# Round 3 (2 Dec 2026): ears-only, equal volume (TV), subtitle settings, voice via the phone

## 8. Ears-only (Android phone)
A player button "Ears only" (headphones icon) for live TV (and films/recordings): the phone switches to sound only,
keeps playing with the screen off / app in the background (media notification with play/pause/stop and the
channel name, lock-screen controls), and back to the picture with one tap.
Server: `GET /audio/live/<channel_id>` → the channel's sound only (ffmpeg on the Pi: `-vn -c:a copy`, no
transcoding, output MPEG-TS audio-only or ADTS; `Content-Type` accordingly), Bearer token or a signed link via
`/media-link?path=/audio/live/<id>` (add to `_MEDIA_LINK_PATH`). It uses the same upstream connection rules as
normal live playback (the provider's connection limit: one upstream per channel, shared with the relay when
someone already watches it if that is how live works now; otherwise reuse the normal live upstream logic).
At most 2 audio-only sessions at a time (Pi 2); the ffmpeg process stops when the client disconnects.
For films/recordings the phone just disables the video track (Media3 `setTrackTypeDisabled(C.TRACK_TYPE_VIDEO)`).
Data shown: "≈ 0.1 GB/hour instead of ≈ 2–3 GB".

## 9. Equal volume (LG TV only, player option + setting)
webOS: Web Audio on the `<video>`: `createMediaElementSource` → `DynamicsCompressorNode` (+ gain) → destination.
Modes: Off / Even (threshold −24 dB, ratio 4, makeup gain) / Night (threshold −36 dB, ratio 12, stronger
makeup, quieter peaks). Player options (RED/GREEN) and Settings; remembered on the device. Cross-origin media
needs `video.crossOrigin = "anonymous"` and the server must answer media requests (live, vod, recordings, adult
stream) with `Access-Control-Allow-Origin` (also on 206 and redirects) — otherwise Web Audio outputs silence.
Safety: if the audio graph cannot be built, or no sound energy reaches an AnalyserNode within 6 s while the
video plays, switch the mode Off for this video with a toast "Equal volume does not work on this channel" (do
NOT leave the user without sound). Create the AudioContext once (resume on play).

## 10. Subtitle settings (all apps)
Settings → Subtitles: language order (NL, EN, TR; first available is used automatically) + "Off by default";
size (Small / Normal / Large / Extra large); style (White on dark box / White with shadow / Yellow with shadow);
position (Bottom / Slightly higher). Also reachable from the subtitles player option ("Subtitle settings…").
webOS via `::cue` CSS + `line` on cues; Android via `SubtitleView` style/fraction; desktop via mpv `sub-font-size`,
`sub-color`, `sub-back-color`, `sub-pos`. Stored per device.

## 11. Voice via the phone (Android phone)
A microphone button on the phone's Search and on a home-screen shortcut / quick settings tile ("Ask TV"):
Android `SpeechRecognizer`/`RecognizerIntent` (device language; nl, en, tr understood). The phone cleans the
text of command words (nl: "zet", "aan", "op", "de tv", "speel", "kijken", "ik wil"; en: "put on", "play",
"on the tv", "watch"; tr: "aç", "izle", "televizyonda", "koy") and the target ("on the TV" / "op de tv" /
"televizyonda" → the TV; "here"/"hier"/"burada" → this phone; otherwise the last device cast to, else the only
TV seen, else ask). Then `/search?q=`: best hit order = a programme on now (its channel) → channel → film →
series (next episode) → radio station. Shows "Playing <x> on <device>" with Undo for 5 s, then casts
(`POST /cast`). Several equal hits → a short pick list. Pure logic (parse + choose) in shared TvLogic with tests.

## 12. Google Cast from the phone (Nest Hub, Chromecast, Nest speakers) — must work on a Nest Hub
Sender: Android phone only (play-services-cast-framework, `MediaRouteButton` in the player bar and the radio
screen, next to "Play on…"; the Cast dialog lists Nest Hub / Chromecast / speakers / groups). Receiver: the
Default Media Receiver (`CC1AD845`), so no own receiver app. The Cast device fetches media itself from the
public https URL (`public_url`, e.g. https://tv.berrie.uk): every URL handed to Cast must be https, signed (no
headers possible), and served with CORS (`Access-Control-Allow-Origin: *`, incl. playlists and segments).
Nest Hub = H.264 (≤1080p, its screen is 1024×600) + AAC/MP3 only; no HEVC, no AC3/EAC3, no raw MPEG-TS stream.

Server: `POST /cast/google {"item": {as /cast items: live | film | provider | episode | recording | radio}, "position_s": 0}`
→ `{"url": "https://…/api/app/v1/cg/<sig>/<session>/index.m3u8" | "https://…/….mp3", "content_type":
"application/x-mpegURL" | "audio/mpeg" | "audio/aac" | "video/mp4", "stream_type": "LIVE" | "BUFFERED",
"title", "subtitle", "image"}` or 422 `NOT_CASTABLE` with a reason (e.g. HEVC film).
- Live: pick an H.264 variant (prefer HD/FHD, not 4K/HEVC: probe with ffprobe once, cache codec per channel);
  ffmpeg `-c:v copy`, audio copy if AAC/MP3 else `-c:a aac -b:a 128k -ac 2`, `-f hls -hls_time 4
  -hls_list_size 6 -hls_flags delete_segments` into tmpfs (`/run/tv-proxy/cast/<session>`), served under the
  signed path `/cg/<sig>/<session>/…` (signature in the PATH so relative segment URLs keep it). Reuse the
  provider-connection rules of live playback.
- Films/episodes/recordings: H.264 → HLS VOD-style remux the same way (or `video/mp4` direct when the file is
  already MP4 H.264+AAC), seek via `position_s` (`-ss`). HEVC → 422 NOT_CASTABLE "This film is HEVC; a Nest Hub
  cannot play it".
- Radio: the station URL when it is https and MP3/AAC; else through the Pi (`/cg/<sig>/radio/<id>` relaying the
  stream, or HLS→ffmpeg copy to ADTS for HLS stations).
- One Google-cast session at a time on the Pi 2 (a new one stops the old), stopped when no segment was fetched
  for 60 s; at most ~30 s of segments on tmpfs. Ears-only sessions count separately.
Phone: after casting, the phone shows a remote (play/pause, stop, volume, seek for films) via the Cast SDK's
`RemoteMediaClient`; the expanded controller; and the phone's own player stops. Title, subtitle and poster/logo
in the `MediaMetadata` (shown on the Nest Hub screen). Errors from 422 → a clear toast.

## Round 3 notes (as built, 2 Dec 2026)
- **8 server** `GET /audio/live/<channel_id>`: MPEG-TS audio-only (`video/mp2t`, first audio track) — chosen over
  ADTS because MPEG-TS carries AAC, MP2 and AC-3 alike. It joins the channel's shared provider stream
  (`sharing.py`; `main.join_live`), so a TV/recording on the same channel and an audio listener use ONE provider
  connection; it feeds ffmpeg through stdin (`-vn -c:a copy`). Only for a provider that answers with HLS does
  ffmpeg read the provider itself. Max 2 sessions (503 `BUSY`), 409 `RECORDING` when a recording on another
  channel has priority (same rule as the TV relay, checked every 5 s while streaming). ffmpeg is killed and
  reaped on disconnect (tested: no process left). Listed in `active_streams` (user agent `TVProxy-audio`).
- **9** CORS: the App API `_CORS` now exposes `ETag, Content-Length, Content-Range, Accept-Ranges, Content-Type`
  (all answers incl. 206/redirects, via on_response_prepare); main's `/live/`, `/tv/<code>/….m3u8`, `/proxy` and
  the relay's `.ts` + home media files get `Access-Control-Allow-Origin: *` too (`streaming.MEDIA_CORS`).
  webOS: Chromium's DynamicsCompressor applies its own makeup gain, so the gain after it only trims
  (Even 1.0, Night 0.9). A media element stays in its Web Audio graph for good, so the safety fallback (no
  graph / media error with crossOrigin / 6 s of playing without sound) swaps in a fresh `<video>` without
  crossOrigin and plays the same URL again; Off never touches Web Audio or crossOrigin (switching to Off
  mid-video bypasses the compressor; the next video gets a plain element).
- **10 webOS**: "Off by default" starts On (= the 1.15 behaviour, no subtitles until a language was chosen);
  a language picked in the player goes first in the order and turns "Off by default" off; Off in the player
  turns it on. The 1.15 per-account language is carried over once.

- **Android + desktop 2026.12.19** (versionCode 19):
  - **8 Android phone**: headphones button in the player bar (and "Ears only" in the options) for live, films,
    episodes and recordings (not Adult). Live plays `/audio/live/<channel_id>` (token header; format sniffed, so
    MPEG-TS or ADTS both work); on any error of that stream (404 on an older server, 503 BUSY, …) it falls back
    once to the normal stream with the video track disabled and says so once. Films/recordings: video track
    disabled. The background part reuses `RadioService` (the MediaSessionService of the radio): its session
    switches to the video player (ForwardingPlayer with the channel/film title), so the media notification and
    lock screen show play/pause/stop; Stop closes the player; starting the radio ends ears-only. PiP and
    keep-screen-on are off while ears-only is on.
  - **9 Android TV** (user request, not the phone): Equal volume Off / Even / Night in the TV player options and
    TV Settings, kept on the device (default Off). `android.media.audiofx.DynamicsProcessing` on the player's
    audio session: one compressor band (Even −24 dB 4:1 +6 dB makeup; Night −36 dB 12:1 +10 dB makeup and a
    limiter at −8 dB; `EqualVolume.params` in TvLogic). If the effect cannot be built: Off for this video with
    the toast. Released with the player. Sound passed through to an amplifier (AC-3 passthrough) is not changed.
  - **10**: `SubtitlePrefs` (order, offByDefault = true, size, style, position) in TvLogic, kept per device
    (Android DataStore, desktop settings.json). Choice: the language picked in the player (per account, as in
    2026.12.18) wins while the film has it; else nothing when "Off by default", else the first language of the
    order. Changing the settings forgets the per-account player choice. Android: SubtitleView `CaptionStyleCompat`
    + fraction + bottom padding (embedded styles off); desktop: mpv `sub-font-size`, `sub-color`,
    `sub-border-style` (0.37+), `sub-back-color`, `sub-shadow-*`, `sub-pos` (each set on its own).
  - **11 Android phone**: "Ask TV" = `VoiceActivity` (RecognizerIntent, no RECORD_AUDIO), opened from the
    launcher shortcut, the Quick Settings tile `AskTile` and a mic button on Search. `Voice.parse` strips command
    words only at the start/end (so "Op1" stays), the target phrases anywhere; `Voice.choose` / `Voice.where` /
    `Voice.item` as specified; channel names compared without "NL:" prefix and quality. A series plays its first
    unwatched episode (resume position). "Playing X on Y" with Undo / Now for 5 s, then `POST /cast` (or plays
    here). The device cast to last is remembered on the phone (every successful Play on…).
  - **12 Android phone**: Google Cast sender with play-services-cast-framework (Default Media Receiver). The
    device list is a Compose dialog on the Cast SDK's media route selector (not `MediaRouteButton`, which needs
    a FragmentActivity + AppCompat theme), so the existing activities stay as they are; selecting a route starts
    the Cast session, then `POST /cast/google` and `RemoteMediaClient.load` (HLS: TS segments; LIVE/BUFFERED;
    title, subtitle, image). Start position: HLS/live 0 (the server cuts with -ss), a file played as is
    (video/mp4, mp3) seeks to position_s. The phone's player (or radio) stops once the receiver accepted it, and
    the SDK's expanded controller opens; a Compose mini controller sits above the radio bar on every phone screen;
    the SDK's media notification is on. 422 → toast with the server's reason. Without Google Play services (or
    on Android TV) the Cast buttons are hidden. "Play on…" in the phone player bar now has a devices icon so the
    two buttons differ.

## 12 notes — Google Cast server (as built, 2 Dec 2026)
- `POST /cast/google {"item": {...as /cast...}, "position_s"}` → `{"url", "content_type", "stream_type", "title",
  "subtitle", "image", "seekable"}`. 422 `NOT_CASTABLE` (HEVC/4K only, no https `public_url`), 404 `NOT_FOUND` /
  `NOT_ON_SERVER`, 409 `RECORDING` (a recording on another channel needs the provider), 502 `UPSTREAM`.
- **Live: the LOWEST quality that is H.264** (user's choice): SD → plain → HD/720p → HD 50/60 → FHD; never a
  4K/UHD/HEVC name. A higher quality is only tried when the lower one is not H.264 (ffprobe, cached 7 days per
  channel) or its ffmpeg does not produce a playlist (does not start). Live joins the shared provider stream
  (one provider connection per channel, like the TV/recorder/ears-only) and feeds ffmpeg via stdin.
- Signed path: `/api/app/v1/cg/<exp>-<hmac>/<session>/index.m3u8` and `…/segNNNNN.ts`; radio relay
  `/cg/<exp>-<hmac>/radio/<id>`. Links last 12 h. CORS `*` on all of them (the App API's CORS hook).
- **Deviation: films/episodes/recordings are always HLS** (no `video/mp4` direct mode), remuxed at playing speed
  (`-re`) into a sliding window (6 × 4 s) — RAM on a 1 GB Pi cannot hold a whole film. So `stream_type` is `LIVE`
  and `"seekable": false` for every video cast: **to seek, the phone sends `POST /cast/google` again with
  `position_s`** (ffmpeg `-ss`). Home films (12-hex `film_id`) are read from the home server's file URL;
  recordings only when the file is on the Pi.
- Radio: https + `audio/mpeg|aac` (checked with one GET of the headers) → the station's own URL; otherwise
  relayed through the Pi (`audio/mpeg`, or ADTS `audio/aac` via ffmpeg `-c:a copy` for HLS stations).
- One session at a time (a new one stops the old: ffmpeg killed and reaped, folder removed); stopped after 60 s
  without a fetch, when ffmpeg ends, or when a recording on another channel takes priority (checked every 5 s).
- Segments folder (tmpfs): `$TVPROXY_CAST_DIR`, else `$RUNTIME_DIRECTORY/cast` (systemd `RuntimeDirectory=`),
  else `/run/tv-proxy/cast`, else `/dev/shm/tv-proxy-cast`, else the temp dir. The tv-proxy unit is not in the
  repo; on the Pi `/run/tv-proxy` is only writable with `RuntimeDirectory=tv-proxy` (recommended), but without
  it the `/dev/shm` fallback (also tmpfs) works, so no unit change is required.
