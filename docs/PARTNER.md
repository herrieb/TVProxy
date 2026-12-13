# The partner server: two servers, two providers, one set of apps

Written 12 Dec 2026. Code: `app/partner.py` (the leading server's side), `app/split.py` + `app/compose.py` (the
TV's split screen as one video, below), `app/admin_partner.py` (Admin → Partner on
both servers), the partner's side is the normal App API plus `GET /live-link/{id}` and `GET /recordings/state`
(`app/app_api.py`) and signed live links in `app/main.py`. Tests: `tests/test_partner.py` (two real app instances).

## Why

| | the Pi (`tv.berrie.uk`, the Netherlands) | srv01 (`tv2.berrie.uk`, Turkey) |
|---|---|---|
| provider | A (`cdn-rocketstream.club:8080`, MPEG-TS) | B (`s168.h57k89.com:8080`, HLS since 12 Dec) |
| streams | 1 | 1 |
| geolock | only the Pi may fetch A | only srv01 may fetch B |
| role | **leading**: the household's accounts, profiles, settings; the apps talk only to it | **partner**: a back-end for provider B and its own disk |

The user wants both streams at once (a Dutch match next to a Turkish one in split screen) and srv01's channels in
the apps. A stream of provider B must be fetched by srv01, one of provider A by the Pi.

## Facts found (12 Dec)

- srv01's tv-proxy listens on `127.0.0.1:8082`; `https://tv2.berrie.uk` reaches it through srv01's cloudflared
  (the tunnel's hostname is managed in the Cloudflare dashboard, it is not in `/etc/cloudflared/config.yml`).
  srv01's `public_url` setting is `https://tv2.berrie.uk`. `/health` answers `OK` from outside; the App API
  answers 401 without a token, as it should.
- srv01 has 573 live channels after the re-import of 12 Dec (TR: Spor 87, TR: Ulusal 32, TR: beIN Sports External
  23, … and German groups "DEU: …"); names like `HD: beIN Sports 1`, `TR: TRT 1`, `4K: beIN Sports 1`. **No films or
  series**: provider B's list (type `adv_m3u_icon`) has only live channels, so there is nothing to merge there.
- srv01 has its own guide: ~16 000 programmes on 59 channels (the Turkish guides of `app/epg_auto.py`).
- Provider B with `output=hls` sends its segments from another host (an IP address) than the playlist. srv01's
  `/proxy` refused those ("upstream-blocked"): fixed (the signed address is enough; private addresses stay blocked).
  Provider B also refuses a new stream for a short while after one ended (its one-stream limit counts the
  HLS session): a quick second try gives 502.
- srv01 accounts: the owner `meyer@…`, viewers `tugce`, `twan`; no app device was signed in on srv01.
- Bandwidth: the Pi has ~100 Mbit and a small CPU. So the video of a srv01 channel goes **srv01 → player**, never
  through the Pi; the Pi only answers a redirect.

## How it works

### The link

On srv01 (Admin → Partner → "Make a token") the owner makes a token. It is an app device of the owner's account
(platform `partner`) that watches as a new viewer **"Partner server"** (all channels). Only its sha256 is stored;
the page shows the token once. Revoke it under Admin → Partner (or Admin → Admins → App devices).

On the Pi (Admin → Partner → "Use a partner server") the owner enters srv01's public URL, a name for its channels
(e.g. `Turkey`) and that token, ticks "Use it", saves. The token is kept in the Pi's settings table
(`partner_token`, like `tmdb_key`; the management API shows it as `"set"`); it is never shown or logged again.
Everything else uses the normal App API of srv01 with that token.

### What the Pi does with it (`app/partner.py`, a background task every 30 s)

1. **Channels** (every 6 h, and on Save / "Sync now"): srv01's `/channels` → rows in the Pi's own `channels`
   table under one hidden, **disabled** connection `partner://tv2.berrie.uk` (so the Pi's own stream code, the
   channel check, the films importer and the slot count never use it). They get normal new local ids (no clash);
   `partner_channels` maps them to srv01's ids. `upstream_path` is `partner:<srv01 id>`. New partner channels are
   added to every viewer's channel list that is a list (Admin → Viewers can take them out again per viewer).
   A channel gone on srv01 is disabled on the Pi. Switching the partner off disables all of them.
2. **Guide** (every 30 min): srv01's `/guide` for 3 h back to 48 h ahead → `epg_programs` on the Pi
   (`guide_channel_id = 'partner'`). Unchanged programmes keep their id (the apps record by programme id); future
   programmes srv01 no longer has are removed. So guide, now/next, search, Today, Sport (`link_channels`) and
   auto-record see them like any channel.
3. **Live**: the app plays a partner channel with the same `streams.direct` URL as any channel
   (`/live/<slug>.m3u8?token=<viewer token>` on the Pi). The Pi answers **302** to a signed URL on srv01
   (`https://tv2.berrie.uk/live/<slug>.m3u8?lk=<viewer>.<exp>.<slug>.<sig>`, from srv01's `GET /live-link/{id}`;
   valid 6 h to start, the playlist and segments 18 h longer). No token in that URL; srv01's segment URLs carry the
   same link. The 302 has the CORS headers (webOS). If srv01 is down: 502
   `{"error": "partner-unreachable", "code": "PARTNER_UNREACHABLE", "message": "Turkey is not reachable."}`.
   srv01 enforces its own one stream (with 1 slot: the provider decides; busy shows in `/streams/status`).
4. **`/streams/status`** on the Pi: its own slots **plus** srv01's (`sources[]`, `uses[].source`), see
   docs/API_SPLIT.md. 1 + 1 = `total` 2.
5. **Recordings of partner channels are made on srv01** (its recorder, its disk, its one-stream check):
   - `POST /recordings` on the Pi for a partner channel → the Pi creates its row and sends it to srv01 at once;
     srv01's conflict check answers (409 `RECORDING_CONFLICT` "Turkey: Only one stream at a time: …" comes back
     to the app). Rows made another way (auto-record / Sport team rules, Ask Berrie, the guide web page) are sent
     by the background round within 30 s; refused ones become `failed` with srv01's reason. srv01 not reachable:
     the row waits (`error` "waiting: Turkey is not reachable …", shown as `waiting`) and goes when it answers.
   - The Pi's row is a mirror (`partner_recordings` links it): its state, times and error follow srv01's every
     30 s (`GET /recordings/state?ids=`); gone on srv01 → `failed` "gone from Turkey".
   - The Pi's recorder, its conflict check, the media relay's priority, `/status` and the channel check **ignore**
     the partner's recordings (they do not use the Pi's stream); auto-record counts the Pi's and srv01's streams
     separately. srv01 knows nothing of the Pi's recordings either.
   - Library: a finished one has `"source": "partner"` and a source `{"where": "partner", "url":
     ".../recordings/<id>/file", "auth": true, "size": n}`. `/media-link?path=/recordings/<id>/file` on the Pi
     returns srv01's own signed link (`"source": "partner"`), and `GET /recordings/<id>/file` (or `/live`) with the
     header answers 302 to it: the file goes srv01 → player. srv01 accepts a valid signed link even when the
     player still sends the Pi's `Authorization` header after the redirect.
   - Cancel / stop / change / delete on the Pi are sent to srv01 first (srv01 down: 503 `PARTNER_UNREACHABLE`,
     nothing changes).
   - srv01's **own** finished recordings (made on srv01 directly) are added to the Pi's library of the viewer
     with the **same name** (srv01 `twan` → Pi `twan`; note "recorded on Turkey"), every 30 min.
   - Progress, favourites, ratings stay on the Pi (by the Pi's recording id).
6. Not mirrored: srv01's timeshift (pause live TV), ears-only, Google Cast and the TS relay of partner
   channels (they answer an error on the Pi; play the channel normally instead); films/series (srv01 has none).

Without a partner (no URL/token, or "Use it" off) nothing changes; `/streams/status` only gets the
`sources` list with the one local source, and channels/recordings get `"source": "local"`.

## Split screen on the TV: one combined video (12 Dec night, live since 13 Dec: `app/split.py`, `app/compose.py`, `app/gst_compose.py`)

An LG TV plays **one `<video>` at a time** (LG's FAQ; a second one turns the first black). So the TV's split
screen (webOS 1.36.0) is made on srv01 as **one** video; Android and desktop keep their two real players.

1. The TV asks the Pi `POST /api/app/v1/split/start` with both screens (a channel, a recording with its position,
   or a recording being recorded with its moment), the layout (the TV's names: side, pip-br/bl/tl/tr, big,
   stack, plus which one is big), the backdrop, the sound (screen 1, screen 2, both: the selected one at 100 %,
   the other at 40 %) and the channels it plays itself now.
2. The Pi checks the streams per source (as `/streams/status`: a Dutch channel needs the Pi's stream, a Turkish
   one srv01's, a recording none; a channel already open is shared; the TV's own channel makes way). It turns
   each screen into something srv01 can open: a **Pi channel** = a signed live link on `https://tv.berrie.uk`
   (`/live/<slug>.m3u8?lk=…`, the same as the partner's live links: no token in it), a **Pi recording** = a signed
   media link to `/recordings/<id>/file?skip=<byte>` (or `/live?at=`), a **Turkish channel or a recording on
   srv01** = srv01's own id. Then it calls srv01 `POST /compose/start` with the partner token.
3. srv01 (`app/compose.py`) makes the video with its **live compositor** (13 Dec, see "The live compositor" below):
   both screens decoded, deinterlaced and scaled on the Intel HD 630, laid out on the backdrop, H.264 on the GPU
   (6 Mbit, 50 frames/s) + three AAC sound tracks, written as HLS (2 s segments) in a private temp folder. The
   fallback (no GStreamer, or it makes nothing) is the 12 Dec way: **one ffmpeg** (VAAPI decode, overlays in
   software, `h264_vaapi`; x264 veryfast at 25 frames/s without VAAPI; a recording on srv01 from its file with
   `-ss`, recordings at their own speed with `-re`). A Turkish channel is read from srv01's own `/live/…?lk=` over
   127.0.0.1 (its stream slot, its HLS proxy). The answer (after the first two segments, up to 25 s) is
   `https://tv2.berrie.uk/api/app/v1/compose/<random token>/index.m3u8`: the TV plays that in its one `<video>`.
4. Backdrops: black; theme (the TV sends its two theme colours: a diagonal gradient); blurred picture (the
   selected screen, small, blurred and darker); club colours (the two clubs' colours left/right); scoreboard and
   live info (a dark gradient; the TV puts the scoreboard / the goals line over the picture, side by side only).
5. A change of layout, sound (◀ ▶ moves the sound with the selection), backdrop, the big screen (OK on the small
   one), the second screen, or a jump in a recording (◀ ▶ ⏪ ⏩ on a recording screen) = `POST /split/update`.
   With the live compositor (webOS 1.38 sends `inplace: true`) the running video changes and the **URL stays**:
   only the screen that changed is opened again (another channel or recording, or `seek: true` on a jump), the
   other screen never drops; layout, backdrop and sound change in the running pictures. The ffmpeg fallback (or an
   older TV) = a new ffmpeg with the new options and positions and a **new URL**. The old video **keeps playing** until the new
   one has pictures (srv01 keeps the replaced compose running and answering its URL; the TV plays on and changes
   over when the new URL comes). If the new video does not come, the old one stays and the answer says
   `kept: true` with the reason: the TV keeps its picture and shows why the change did not work. The TV
   keeps each screen's position from the combined video's clock (progress, "Ended" with Replay/Close).
   Pause/rewind are not available while combined (the TV says so).
6. It ends with `POST /split/stop` (Back, Close second screen, Stop), when nobody fetched the playlist or a
   segment for 30 s (60 s before the first fetch), or when a newer one replaces it. **One at a time** on srv01:
   a second TV gets `409 COMPOSE_BUSY` ("Turkey: This server already combines two screens (since 21:05, for
   twan). Only one at a time."); the same TV replaces its own.
7. Provider B refuses a new stream for a moment after the previous one ended: the live compositor opens that
   screen again with backoff (1, 2, 3, 5, 8, 10 s, as long as the video lives; "Loading…" in its half), and a
   screen that drops shows "Reconnecting…" while the other goes on; ffmpeg is retried (3 s apart, up to 6 runs that
   made nothing). When the TV played a Turkish channel itself, it stops it before asking. The Pi lets the channels
   already in this TV's combined video make way on an update (a Turkish channel for another Turkish channel on
   srv01's one stream).
8. Errors to the TV: `503 SPLIT_NEEDS_PARTNER` (no partner, or srv01 does not answer), `409 STREAMS_BUSY`,
   `409 COMPOSE_BUSY`, `502 COMPOSE_FAILED`. The TV then shows the reason, screen 1 goes on alone, and the match
   info panel opens when there is a match. An older Pi without `/split/start` (404): the TV uses its two
   `<video>`s as in 1.35.
9. srv01 needs the GPU inside tv-proxy's sandbox: `deploy/srv01/tv-proxy-vaapi.conf` (a systemd drop-in:
   `SupplementaryGroups=render`, `BindPaths=/dev/dri/renderD128`, `DeviceAllow=… rw`), installed by
   `deploy/update-srv01.sh`. `GET /compose/status` (owner/partner) says `"vaapi": true` when it can open it.
   Nothing logs a URL with a token: ffmpeg's messages are masked (`http://host/…`).

### The live compositor (13 Dec, `app/gst_compose.py`)

The user: "make the input separate from the output: srv01 keeps generating the stream that is not being changed …
so 1 channel never drops", and "send both sound streams so switching can go instantly".

- **One GStreamer process per combined video** (`python3 app/gst_compose.py --out DIR --mode va|software`, the
  system's python3 with PyGObject, as the tvproxy user, started by `app/compose.py`). Control: JSON lines on its
  stdin (`input`, `clear`, `layout`, `audio`, `status`, `stop`), events on its stdout (`started`, per screen
  `loading | playing | reconnecting | ended | failed`). Nothing it prints has a URL path or query in it.
- **The output never restarts** while the session lives: a live `vacompositor` (GPU; `compositor` in software)
  with the backdrop (a small gradient picture, scaled up on the GPU; "blur" = the selected screen, tiny, scaled up
  and see-through over black), the two screens and their "Loading…"/"Reconnecting…" boxes → `vah264enc` 6 Mbit
  50 frames/s (x264 25 frames/s in software) → MPEG-TS → `hlssink` (2 s segments, 8 in the playlist). Same URL
  style as before (`/api/app/v1/compose/<token>/index.m3u8`).
- **Each screen is its own pipeline** (`uridecodebin3` → GPU decode, `vadeinterlace`, `vapostproc` to 1920x1080
  with borders → `clocksync` → `appsink`; sound → `interaudiosink`). Its pictures go to the output's `appsrc`
  (GPU memory, the same VA display: no copy) stamped with the output's clock; its sound comes in by
  `interaudiosrc` (silence when there is none). So a screen can be stopped, replaced, fail and reconnect without
  touching the output or the other screen. A recording of srv01 is read over srv01's own signed file link from
  the byte of its position (as the apps jump; GStreamer's time seek does not work on every recording).
- **Three sound tracks** in the TS: 1 = the mix (`mul`), 2 = screen 1 (`qaa`), 3 = screen 2 (`mis`). The TV
  switches tracks itself when `video.audioTracks` lists 3 (then it says `tracks: true` and track 1 is both
  screens, the selected one loud); else track 1 follows the chosen sound (`audiomixer` pad volumes, live: the
  change reaches the TV after the HLS delay, a few seconds).
- **Fallbacks**: `TVPROXY_COMPOSE_ENGINE=auto` (default: GStreamer when `gst_compose.py --probe` finds the
  elements), `gst` or `ffmpeg`. GPU fails → software in the same compose (same URL); GStreamer makes nothing →
  ffmpeg in the same compose. `TVPROXY_GST_PYTHON` = the python with PyGObject (default `/usr/bin/python3`).
- **Ready** = segments *and* the screens asked for play (the worker's `input … playing`); a replacement whose
  screens do not play is not ready, so the old video stays (`kept`). A first start whose screen still loads after
  the wait plays anyway (that half says "Loading…").
- **A worker that restarts** (it crashed, or GPU → software) writes into a new folder `r<run>/`; the playlist the TV
  gets is rewritten (`compose.rewrite_playlist`): the segment numbers and media sequence go on from the last run,
  with `EXT-X-DISCONTINUITY` before the new run's first segment (hlssink always starts at `s00000` / sequence 0).
- **A recording's position**: the seek is made after its first picture (the branch is linked then) and counts only
  when it worked (else the next picture tries again); the `playing` event says `pos` (the stream time shown first).
- **Timing**: each mode gets `FIRST_SEGMENT` (10 s) to write something; start waits `READY_WAIT` (25 s) and up to
  `MODE_GRACE` (15 s) more after a fallback (within the Pi's 50 s). GStreamer that made nothing at runtime is not
  used for new composes for 10 min (ffmpeg instead).
- `GET /compose/status` also says `"gst": true|false`; `/compose/start` answers `engine`, `live`, `tracks`,
  `inputs` (each screen's state), and on an in-place change `same: true` and `changed` (the screens opened again).
- Measured on srv01 (HANDOVER 7c): ready in ~6 s, 0.7 cores (ffmpeg: 1.07), a swap / layout change / jump keeps
  the segments coming every 2 s without a gap.
- Pitfall: provider B sometimes answers srv01's playlist refreshes with 403 for a while (seen with TRT 1); that
  screen then says "Reconnecting…" and is retried, the other one goes on (open item in HANDOVER 8).

## Setup (the user)

1. **On srv01**: open `https://tv2.berrie.uk/admin`, sign in as the owner, open **Partner** (menu "Configure").
   Under "This server as a partner", leave "For" as `Berrie Pi` and press **Make a token**. Copy the long token
   that is shown (it is shown only once).
2. **On the Pi**: open `https://tv.berrie.uk/admin` → **Partner** (needs the new server code on the Pi). Under
   "Use a partner server": URL `https://tv2.berrie.uk`, name `Turkey`, paste the token, tick **Use it**,
   press **Save**. The page says how many channels and programmes came over (or why not).
3. Done. The apps show the channels in groups "Turkey · TR: Spor" etc. after their next channel refresh.

To stop: untick "Use it" on the Pi (the channels disappear; recordings already on srv01 stay there). To cut the
link from srv01's side: Revoke the token there.

## What to check

- Pi Admin → Partner: "Last sync …: N channels, M programmes to come"; no red line.
- Play a Turkish channel in an app: the Pi's log shows the `/live/partner-….m3u8` request with status 302; srv01's
  log (`journalctl -u tv-proxy` on srv01) shows `/live/<slug>.m3u8` 200 and `/proxy` 200s.
- Split screen: a Dutch channel + a Turkish channel at once; `/streams/status` → `sources` both `in_use` 1.
- Record a Turkish programme from the guide: it appears on srv01 (Admin → Recordings there, viewer "Partner
  server") and in the app's Upcoming with `source: partner`.
- If Turkish channels do not play: srv01 reachable (`https://tv2.berrie.uk/health`)? provider B busy
  (`/streams/status` on the Pi, source partner)? the token revoked (Pi Admin → Partner shows "HTTP 401")?
