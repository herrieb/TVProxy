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

## Split screen on the TV: one combined video (12 Dec night, `app/split.py`, `app/compose.py`)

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
3. srv01 (`app/compose.py`) runs **one ffmpeg**: both inputs (VAAPI decode on the Intel HD 630, deinterlace and
   scale on the GPU), the screens laid out on the backdrop in software, H.264 on the GPU (`h264_vaapi`, 6 Mbit,
   50 frames/s) + AAC, written as HLS (2 s segments) in a private temp folder. No VAAPI, or VAAPI fails: x264
   veryfast at 25 frames/s. A Turkish channel is read from srv01's own `/live/…?lk=` over 127.0.0.1 (its stream
   slot, its HLS proxy); a recording on srv01 from its file (`-ss` = the position); recordings are read at their
   own speed (`-re`). The answer (after the first two segments, up to 25 s) is
   `https://tv2.berrie.uk/api/app/v1/compose/<random token>/index.m3u8`: the TV plays that in its one `<video>`.
4. Backdrops: black; theme (the TV sends its two theme colours: a diagonal gradient); blurred picture (the
   selected screen, small, blurred and darker); club colours (the two clubs' colours left/right); scoreboard and
   live info (a dark gradient; the TV puts the scoreboard / the goals line over the picture, side by side only).
5. A change of layout, sound (◀ ▶ moves the sound with the selection), backdrop, the big screen (OK on the small
   one), the second screen, or a jump in a recording (◀ ▶ ⏪ ⏩ on a recording screen) = `POST /split/update` =
   a new ffmpeg with the new options and positions and a **new URL**. The old video **keeps playing** until the new
   one has pictures (srv01 keeps the replaced compose running and answering its URL; the TV plays on and changes
   over when the new URL comes). If the new video does not come, the old one stays and the answer says
   `kept: true` with the reason: the TV keeps its picture and shows why the change did not work. The TV
   keeps each screen's position from the combined video's clock (progress, "Ended" with Replay/Close).
   Pause/rewind are not available while combined (the TV says so).
6. It ends with `POST /split/stop` (Back, Close second screen, Stop), when nobody fetched the playlist or a
   segment for 30 s (60 s before the first fetch), or when a newer one replaces it. **One at a time** on srv01:
   a second TV gets `409 COMPOSE_BUSY` ("Turkey: This server already combines two screens (since 21:05, for
   twan). Only one at a time."); the same TV replaces its own.
7. Provider B refuses a new stream for a moment after the previous one ended: ffmpeg is retried (3 s apart, up
   to 6 runs that made nothing). When the TV played a Turkish channel itself, it stops it before asking.
8. Errors to the TV: `503 SPLIT_NEEDS_PARTNER` (no partner, or srv01 does not answer), `409 STREAMS_BUSY`,
   `409 COMPOSE_BUSY`, `502 COMPOSE_FAILED`. The TV then shows the reason, screen 1 goes on alone, and the match
   info panel opens when there is a match. An older Pi without `/split/start` (404): the TV uses its two
   `<video>`s as in 1.35.
9. srv01 needs the GPU inside tv-proxy's sandbox: `deploy/srv01/tv-proxy-vaapi.conf` (a systemd drop-in:
   `SupplementaryGroups=render`, `BindPaths=/dev/dri/renderD128`, `DeviceAllow=… rw`), installed by
   `deploy/update-srv01.sh`. `GET /compose/status` (owner/partner) says `"vaapi": true` when it can open it.
   Nothing logs a URL with a token: ffmpeg's messages are masked (`http://host/…`).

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
