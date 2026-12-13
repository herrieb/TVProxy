# Two (or more) provider streams: split screen, overlapping recordings

Base: `/api/app/v1`, the same auth as every App API call (`Authorization: Bearer <device token>`, and
`X-Profile` for a family profile). Times are Unix seconds (UTC). App API errors are
`{"error": {"code": "...", "message": "..."}}` with a matching HTTP status.

## Changes

- 13 Dec, **the TV's split screen goes on while it changes** (docs/PARTNER.md "The live compositor"): srv01 makes
  the combined video with a live compositor; additive fields (old clients: unchanged):
  - `POST /split/update` with `"inplace": true` (webOS 1.38): when srv01 runs the live compositor the running video
    changes: `200 {…, "same": true, "url": <unchanged>, "id": <unchanged>, "changed": [screen indexes opened again],
    "inputs": [{"state": "loading"|"playing"|"reconnecting"|"ended"|"failed", "error"}, …]}`. Keep the `<video>`
    (do not load it again when the URL is the same). A screen is opened again only when it is another channel or
    recording, or when it says `"seek": true` (a jump in it: `{"recording": 7, "offset": 300, "seek": true}`).
    Without `inplace`, or with srv01's ffmpeg fallback, an update is a new video with a new URL as before.
  - Answers of `/split/start` and `/split/update`: `"live": true` (the live compositor: in-place changes work),
    `"tracks": ["both", "1", "2"]` (the video's sound tracks in order: the mix, screen 1, screen 2).
  - `"tracks": true` in the body: the client switches the sound tracks itself (`video.audioTracks`); track 1 is
    then both screens (the selected one loud). Without it track 1 follows `"audio"` (srv01 changes the mix).
  - The channels in the TV's running combined video count as free for its own update only when it is in place
    (`inplace: true` and the running video is `live`: srv01 closes the old screen first). A replacement (no
    `inplace`, or srv01 on ffmpeg) keeps the old video and its streams until the new one plays, so a swap that needs
    the stream it holds is refused (`409 STREAMS_BUSY`); channels that stay the same need no stream.
  - A replacement counts as working only when its screens show pictures (not only the backdrop): else `kept: true`.
- 12 Dec (night), **the TV's split screen as one video** (docs/PARTNER.md "Split screen on the TV"): an LG plays
  one `<video>` at a time, so webOS 1.36.0 asks the Pi `POST /split/start` and plays the one URL it gets (a
  combined 1920x1080 HLS made on srv01). New App API calls on the Pi, additive (Android and desktop keep their two
  players and do not use them):
  - `POST /split/start` `{"a": screen, "b": screen, "layout": "side"|"pip-br"|"pip-bl"|"pip-tl"|"pip-tr"|"big"|"stack",
    "big": 0|1, "backdrop": "black"|"theme"|"blur"|"clubs"|"score"|"info", "audio": "1"|"2"|"both", "sel": 0|1,
    "colors": ["#rrggbb", …], "playing": [channel ids this TV plays now]}`; a screen is `{"channel": id}`,
    `{"recording": id, "offset": s}` or (being recorded) `{"recording": id, "at": unix}` / `{"recording": id,
    "start": true}` → `200 {"id", "url", "encoder": "vaapi"|"software", "ready", "server": "Turkey", "layout",
    "backdrop", "audio"}`. The URL needs no header (a random token in the path; CORS on).
  - `POST /split/update` (same body, plus `"id"`): a new combined video with the new look / sound / positions
    (a **new URL**; the old one ends). `POST /split/stop` `{"id"}` ends it (also: nobody fetching for 30 s).
  - The check is the one of section 4 per source (a Dutch channel needs a Pi stream, a Turkish one srv01's,
    recordings none); the channels in `playing` count as free (the TV lets them go).
  - Errors: `503 SPLIT_NEEDS_PARTNER` (no partner, or it does not answer), `409 STREAMS_BUSY` (with the uses),
    `409 COMPOSE_BUSY` ("Turkey: This server already combines two screens … Only one at a time."), `502
    COMPOSE_FAILED`, `404 NOT_ON_SERVER`, `403 CHANNEL_NOT_ALLOWED`.
  - On srv01 (partner token or owner): `POST /compose/start`, `POST /compose/stop`, `GET /compose/status`,
    output `GET /api/app/v1/compose/<token>/index.m3u8` + segments.
- 12 Dec (evening), **the partner server** (docs/PARTNER.md): the Pi can show a second server's channels (srv01,
  provider B, its own stream). New fields, all additive (nothing old changes meaning when no partner is set up):
  - `/channels` items: `"source": "local" | "partner"`, `"source_name"` (`""` or e.g. `"Turkey"`); a partner
    channel's `group` starts with `"Turkey · "`; its `streams.direct` is a normal URL on the Pi that answers
    **302** to srv01 (players follow it; the video comes from srv01); `streams.ts` is `""`.
  - `/streams/status`: `"sources": [{"source", "name", "reachable", "total", "in_use", "free", "uses"}]` (always
    the `local` one, plus `partner` when set up) and `uses[].source`. The top-level `total`/`in_use`/`free`/`uses`
    are the **sums** of both (1 + 1 = 2), so check `free` **of the source of the channel** you want to open
    (section 4).
  - `/library` items and `/upcoming` items: `"source": "local" | "partner"`; a partner recording's `sources` entry
    has `"where": "partner"` (use `/media-link` as always; the answer is a URL on srv01 with
    `"source": "partner"`). `POST /recordings` answers `recording.source`.
  - Match channels in `/today` and `/sport` (`channels[]`): `"source"`; a partner channel is its own entry even
    when the Pi has a channel of the same name.
  - New errors: live `502 {"error": "partner-unreachable", "code": "PARTNER_UNREACHABLE", "message": …}`; App API
    `503 PARTNER_UNREACHABLE` / `PARTNER_OFF`, `502 PARTNER_REFUSED`; `409 RECORDING_CONFLICT` with
    "Turkey: Only one stream at a time: …" when srv01's own stream is taken then.
- 12 Dec, after the server work: (1) with **one** slot the server refuses and ends nothing, exactly as
  before (the provider decides); only with 2+ slots does it refuse (503) and let a recording end a viewer
  stream (sections 1 and 3). (2) The `uses` in an error answer have no `who`/`mine`. (3) Pause live TV
  keeps **one** channel at a time on the server (not one per split-screen half, section 4).
  (4) `/vod/{id}/info` never answers STREAMS_BUSY: it says `"known": false` instead.
- 12 Dec: first version (written before the server work, so the client work can start).

---

## 1. The model (what the server does)

- The provider allows **N streams at a time** ("slots"). N comes from the provider connection in the
  admin page (Connections → Edit → "Streams"): every extra login the user adds gives one more slot, and
  "streams per login" says how many streams one login may open (normally 1). Until the user adds the
  second login nothing changes: **N = 1**, everything behaves as before.
- **One slot = one provider stream.** The same channel watched on two TVs, or watched and recorded at the
  same time, is still **one** slot (the server shares one provider stream, as before). Two different live
  channels = 2 slots; a film from the provider = 1 slot; pause-live-TV (timeshift), ears-only (audio),
  Google Cast of a channel = the slot of that channel (shared with a TV on the same channel).
- A slot is taken when the provider stream opens and given back the moment the last viewer of it leaves.
- **Recordings win** (2+ slots). A recording that starts while all slots are taken by viewers takes one:
  the most recently opened stream that is not a recording is ended (that player gets end-of-stream). A
  viewer can never push a recording off.
- **One slot = as before.** With N = 1 the server never refuses and never ends a stream itself: a second
  channel is opened anyway and the provider decides (as it always did). The slots are only counted
  (`/streams/status` shows `in_use` 2 of `total` 1 then), and when the provider refuses the live stream
  the answer gets `"code": "STREAMS_BUSY"` (section 3).
- Two recordings at the same time are fine when N ≥ 2; the third overlapping one is blocked (by hand) or
  trimmed (auto-record), as the second one was with N = 1.

## 2. `GET /streams/status`

What is open on the provider right now.

```json
{
  "total": 2,
  "in_use": 2,
  "free": 0,
  "uses": [
    {"kind": "recording", "channel_id": 31, "channel": "ESPN 1 FHD", "title": "PSV – Ajax",
     "who": "Twan", "mine": true, "viewers": 1, "since": 1765558800.0},
    {"kind": "live", "channel_id": 12, "channel": "NPO 1", "title": null,
     "who": null, "mine": false, "viewers": 2, "since": 1765560012.5}
  ]
}
```

| field | meaning |
|---|---|
| `total` | slots (N). 1 until the user adds the second login. |
| `in_use` | provider streams open now. Never more than `total` (except for a moment while one closes). |
| `free` | `max(0, total - in_use)`. |
| `uses[]` | one entry per open provider stream, oldest first. |
| `uses[].kind` | `live` (a TV/phone/PC watching), `recording`, `film` (a provider film or episode), `timeshift` (pause live TV), `audio` (ears-only), `cast` (Google Cast). A stream that is recorded **and** watched is `recording` (the strongest use). |
| `uses[].channel_id`, `channel` | the channel (or film) name. |
| `uses[].title` | the recording's title for `recording`, else `null`. |
| `uses[].who` | the viewer name(s) using it, comma separated; **only** for managers (owner/admin accounts) and for your own use, else `null`. |
| `uses[].mine` | the viewer of this request uses it. |
| `uses[].viewers` | how many players/recorders share this one stream. |
| `uses[].since` | when the provider stream opened. |

Everybody may call it; non-managers see every stream's kind/channel/title (as `/status` already shows the
running recording), but not who watches.

## 3. When no slot is free

The request that would open a new provider stream is refused with HTTP **503**:

- App API endpoints (`/vod/{id}`, `/audio/live/{id}`, `/timeshift/{id}/…`, `/cast/google`):

  ```json
  {"error": {"code": "STREAMS_BUSY",
             "message": "Both streams are in use: ESPN 1 FHD (recording 'PSV – Ajax'), NPO 1 (watching).",
             "total": 2, "uses": [ … as in /streams/status … ]}}
  ```

  (`uses` here: `kind`, `channel_id`, `channel`, `title`, `viewers`, `since`; no `who`/`mine`.)

- The live stream itself (`/live/{slug}.m3u8?token=…` and `/tv/{code}/{slug}.m3u8`, what players open):

  ```json
  {"error": "streams-busy", "code": "STREAMS_BUSY",
   "message": "Both streams are in use: ESPN 1 FHD (recording 'PSV – Ajax'), NPO 1 (watching)."}
  ```

  With one slot the server does not refuse; when the provider then refuses the stream the answer is
  HTTP 502 `{"error": "upstream-non-200", "code": "STREAMS_BUSY", "message": "The stream is in use: …"}`
  (`error` as before, so old clients see no change).

  A video element cannot read that body, so after a live playback error the app calls
  `GET /streams/status`: `free == 0` and the channel is not in `uses` → it was this. Show
  "Both streams are in use: …" built from `uses` (the `message` text is the same thing in English).

The message says "The stream is in use: …" when N = 1, "Both streams are in use: …" when N = 2 and
"All N streams are in use: …" above that. The server first waits up to ~5 s for a slot to come free (a
TV that switches channel closes the old stream a moment after it asks for the new one), so zapping works.

Joining a channel that is already open never needs a slot and is never refused.

## 4. Opening a second live stream (split screen)

- Same endpoints as a normal live channel: the `streams.direct` URL from `/channels`
  (`/live/{slug}.m3u8?token=…`). Open two players, one per channel; mute one.
- Before opening the second one: `GET /streams/status`.
  - **With a partner** (`sources` has two entries): every channel has a `source`. Look at the entry of
    `sources` with the second channel's `source`: `reachable` false → "<name> is not reachable"; the channel in
    its `uses` → fine (shared); its `free >= 1` → open it; else "busy" from its `uses`. A Dutch channel (local)
    next to a Turkish one (partner) needs one free slot on **each** server; two channels of the same server need
    two slots there. Suggest the other source's channels when one side is full.
  - `total < 2` → do not offer split screen ("Split screen needs a second stream from the provider").
  - the second channel is already in `uses` (same `channel_id`) → fine, it is shared, no slot needed.
  - `free >= 1` → open it.
  - `free == 0` → do not open; show "Both streams are in use: …" from `uses` (with `who` when given).
- The first player already counts: when the app shows channel A and wants A + B, it needs one free slot.
- A recording that starts later may end one of the two (recordings win, section 1): the player gets
  end-of-stream; reconnect once, and if that fails check `/streams/status` and show the message.
- Pause live TV (timeshift) takes no extra slot (it joins the channel's stream), but the server keeps
  **one** channel at a time: `POST /timeshift/{id}` for the second half stops the buffer of the first.
  Keep pause/rewind on the main (sound) half only.

## 5. Recordings

- `POST /recordings` and the other recording routes keep their errors (`RECORDING_CONFLICT`, 409). With
  N = 2 two recordings on different channels may overlap; the third one that overlaps both is refused
  with a message like "All 2 streams are in use then: this overlaps 'A' and 'B' …". With N = 1 the
  message stays "Only one stream at a time: …".
- Auto-record trims a lower-priority recording only where all N slots are already taken.

## 6. Expectations (what to test with the real second login)

- 2 different live channels = 2 slots; the same channel twice = 1 slot.
- Live A + recording B = 2 slots; live A + recording A = 1 slot.
- With N = 2 and both slots in use, a third channel → 503 `STREAMS_BUSY` within ~5 s.
- Closing one of the two players frees its slot at once (`free` goes up on the next `/streams/status`).

## 7. Two servers (the partner, docs/PARTNER.md)

```json
{"total": 2, "in_use": 1, "free": 1,
 "uses": [{"kind": "live", "channel_id": 905, "channel": "TR: TRT 1", "title": null, "who": null, "mine": false,
           "viewers": 1, "since": 1765558800.0, "source": "partner"}],
 "sources": [
   {"source": "local", "name": "", "reachable": true, "total": 1, "in_use": 0, "free": 1, "uses": []},
   {"source": "partner", "name": "Turkey", "reachable": true, "total": 1, "in_use": 1, "free": 0,
    "uses": [ … the same entry … ]}]}
```

- `uses[].channel_id` of the partner is the Pi's id of that channel (the one in `/channels`), or `null` for a
  channel of srv01 the Pi does not list. `who` is always `null` and `mine` `false` for the partner (srv01 only
  knows "the Pi").
- `reachable: false` → that source has `total` 0: no stream there now.
- The STREAMS_BUSY answers of the Pi only ever talk about the Pi's own slot; srv01's own refusals come back on
  the redirected player (a video error), so check `/streams/status` after a playback error as in section 3.
