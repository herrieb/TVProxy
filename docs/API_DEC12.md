# App API additions of 12 December 2026: goal alerts, followed teams, no spoilers, phone as remote

Base: `/api/app/v1`, the same auth as every App API call (`Authorization: Bearer <device token>`, and
`X-Profile` for a family profile). "Per person" means per account, or per family profile when the
request has `X-Profile` (the server's `_who`). Times are Unix seconds (UTC). Errors are
`{"error": {"code": "...", "message": "..."}}` with a matching HTTP status.

The weekly pick (D) and the year in review (F) are in `docs/API_DEC12_PICK_REVIEW.md` (other work).

## Changes

- 12 Dec (after the implementation, no shape changes): `/remote/next` should always send `name` and `kind`
  (a TV without a hello and without `kind` is not listed as a remote target); the exact spoiler and table
  rules are spelled out (which recordings count, which matches a table looks at); a goal scored in the last
  minute before the scoreboard says "post" can be missed (A).

---

## A. Goal alerts

### Setting

Per person, `goal_alerts` is one of:

| value | alerts for |
|---|---|
| `"off"` (default) | nothing |
| `"teams"` | goals in matches where a followed team (section B) plays |
| `"all"` | goals in every live match of the person's competitions (the ones chosen with `PUT /leagues`; the national teams always count) **and** of the followed teams |

Read and change it with `GET`/`PUT /sport/prefs` (section B). The apps show it as an option on the Sport
page: "Goal alerts: Off / My teams / All my competitions".

### How the server finds goals

Every time the scoreboards refresh (every minute for a league with a live match), a score that went up
for a match in state `"in"` is a goal; it is stored with the score after the goal, the minute and the
player (from ESPN's details; may be empty). After a server restart the first look at a match is only
remembered, never alerted (no false alerts from a cold cache). A goal that is disallowed later is **not**
taken back (the score goes down; nothing is sent). Goals are kept one day.

### `GET /sport/goals?since=<unix s>`

The goals after `since` (exclusive) and at most 10 minutes old, filtered by the person's `goal_alerts`
(with `"off"`: always an empty list). Oldest first. `since` missing or 0: the last 10 minutes.

```json
{
  "now": 1765560123.4,
  "goal_alerts": "teams",
  "goals": [
    {
      "id": 812,
      "match_id": "401875528",
      "at": 1765560100.2,
      "side": "home",
      "minute": "39'",
      "player": "Tolu Arokodare",
      "home": {"id": "148", "name": "PSV Eindhoven", "short": "PSV", "logo": "https://tv.berrie.uk/api/app/v1/img/0f3c..."},
      "away": {"id": "139", "name": "Ajax Amsterdam", "short": "AJA", "logo": "https://tv.berrie.uk/api/app/v1/img/77ab..."},
      "home_score": 1,
      "away_score": 0,
      "league": "Eredivisie",
      "league_id": "eredivisie",
      "mine": true,
      "spoiler": false
    }
  ]
}
```

- `side`: the team that scored (`"home"` or `"away"`); for an own goal it is the team that got the goal.
- `mine`: a followed team plays in this match.
- `spoiler`: this person has a recording of this match they have not watched (section C): the client shows
  **no** alert for it (or only a neutral "Goal in a match you recorded", without teams that scored or score).
- `id` grows; a client may also remember the ids it showed to never show one twice.

### Client behaviour

- Only when `goal_alerts` is not `"off"`: poll `GET /sport/goals?since=<last now>` **every 30 s** while
  the app is in the foreground (also during playback). The first poll after the app starts uses the
  `now` of a first call without showing its goals (or `since` = the start time of the app), so old goals
  are not shown at start.
- Use the answer's `now` as the next `since` (server time; do not use the device clock).
- Show a banner for ~8 s per goal, one at a time (queue them).
- **Hidden scores** (the person's "Show scores" setting is off): the banner only says
  "Goal in PSV – Ajax" (`home.short or home.name` – `away.short or away.name`, logos allowed), no score,
  no scorer, no minute, no side.
- Scores shown: "GOAL! PSV 1–0 Ajax · 39' Arokodare" (the side that scored in bold).
- `spoiler: true`: no banner (or "Goal in a match you recorded" without team names), whatever the
  "Show scores" setting says.
- Pressing the banner (OK on a TV) opens the match page (`/sport/match/{match_id}`).

---

## B. Followed teams (and recording them)

### `GET /sport/prefs`

```json
{
  "goal_alerts": "teams",
  "can_record": true,
  "teams": [
    {"team_id": "148", "name": "PSV Eindhoven", "short": "PSV", "logo": "https://.../img/0f3c...",
     "league": "eredivisie", "league_name": "Eredivisie", "record": true, "rule_id": 41},
    {"team_id": "432", "name": "Galatasaray", "short": "GS", "logo": "https://.../img/91aa...",
     "league": "super lig", "league_name": "Süper Lig", "record": false, "rule_id": null}
  ]
}
```

- `teams` is in the person's order; the order is the **recording priority** (first = most important).
- `rule_id`: the automatic recording rule (`GET /autorecord/rules`) that records this team, or null.
- `can_record`: whether this person may switch `record` on (everyone who may schedule a recording; today
  that is every signed-in account and profile).

### `PUT /sport/prefs`

Any of the two keys; a key that is left out stays as it is.

```json
{
  "goal_alerts": "all",
  "teams": [
    {"team_id": "148", "name": "PSV Eindhoven", "short": "PSV", "league": "eredivisie", "record": true},
    {"team_id": "432", "name": "Galatasaray", "short": "GS", "league": "super lig", "record": true}
  ]
}
```

- `teams` replaces the whole list (so: add, remove and reorder by sending the new list). At most 20
  teams; `team_id` is ESPN's team id (from the search below or from a match: `home.id` / `away.id`).
  `name` is required, `short` and `league` are optional (the server fills in the logo and the league
  from its cache when it knows the team).
- Answer: `200` with the same object as `GET /sport/prefs` (the new `rule_id`s are in it).
- Errors: `422 VALIDATION_ERROR` (unknown `goal_alerts` value, `teams` not a list, a team without
  `team_id`/`name`, more than 20 teams).
- `record: true` makes (or keeps) an automatic recording rule of kind `team` for the request's viewer;
  `record: false`, or leaving the team out, switches that rule off and removes it (its planned
  recordings are cancelled; running and finished recordings stay). After a change the server plans the
  recordings in the background (like `POST /autorecord/run`); they appear in `/upcoming` within a minute
  (the planner asks ESPN for the team's fixtures).

**Priorities** (who wins when two matches overlap; the provider gives one stream at a time):

1. manual recordings (always first, never moved by a rule);
2. Formula 1 rules (priority 10);
3. team rules made by hand on the server (`python -m app.autorecord add-team`, priority 20);
4. **the followed teams with `record: true`, in the person's order**: priority 30, 31, 32 … (PSV over
   Galatasaray when PSV is first);
5. guide (title) rules (priority 100).

A lower match is trimmed around a higher one (it can become two parts) or cancelled when nothing
useful is left, as the planner always did. When two people of one account follow the same team with
`record: true`, there is one rule (the one made first) and its priority is the place of the team in the
list of the person who saved last. A team rule that already existed for the same viewer and team (made by
hand) is taken over: it gets the person's priority, and `record: false` switches it **off** (it is not
deleted, because it was not made by the app).

### `GET /sport/teams/search?q=<text>`

Teams from the cached standings and scoreboards of all leagues the server knows (not only the person's).
Ranked: name or short name starts with `q`, then a word of the name starts with `q`, then the name
contains `q` (accents and case do not matter: `fener` finds Fenerbahçe); within each: the person's
competitions first, then by name. At most 20. With `q` empty: **all** teams of the person's competitions
(in the order of the competitions, then by name; up to 200, usually ~60-100), for a browse list.

```json
{"items": [
  {"team_id": "148", "name": "PSV Eindhoven", "short": "PSV", "logo": "https://.../img/0f3c...",
   "league": "eredivisie", "league_name": "Eredivisie", "followed": true}
]}
```

A team that plays in a domestic league and in Europe has its domestic league as `league`.

### `mine` on matches

Every match in `GET /sport/day`, in the `games` of `GET /today` and the match page `GET /sport/match/{id}`
has `"mine": true` when a followed team plays (else `false`). Client: within a league show the `mine`
matches first or highlighted (a small star); that is up to the client.

---

## C. No spoilers for a match you recorded

### When is a match a spoiler

A match is `"spoiler": true` for a person when **all** of these hold:

- the request's viewer has a recording of this match: a recording that the automatic recorder made for
  one of the match's guide programmes (whatever its title), or a recording on one of the match's guide
  channels (any quality variant) that starts before kickoff + 2 h, ends after the kickoff and has one of the
  two team names in its title (club names compared as in the guide: "Ajax" = "Ajax Amsterdam"); the
  recording is `planned`, `recording` or `completed` (incl. `processing`/`uploading` on the server). The
  match must be linked to the guide (it has `channels`): a match without a channel never has a recording;
- this person has **not watched** it: their progress on the recording (`PUT /progress/{id}`) is not
  `watched: true` and its position is below 85 % of its duration;
- this person did **not open the match page** of this match since (see "reveal" below).

Watching the recording to the end (`watched: true` or position ≥ 85 %) ends the spoiler; so does
opening the match page.

### Where `spoiler` appears

| Endpoint | Field |
|---|---|
| `GET /sport/day` | every match: `"spoiler": bool` |
| `GET /today` → `games[].matches[]` | every match: `"spoiler": bool` |
| `GET /sport/match/{id}` | `"spoiler": false` after the reveal (see below), `"was_spoiler": bool` |
| `GET /sport/table/{league}` | `"spoiler": bool` and `"spoiler_matches": ["401875528", ...]` |
| `GET /sport/goals` | every goal: `"spoiler": bool` |

The server always sends the scores; the **client hides** them.

### Client rules (hidden-score rules)

- A match with `spoiler: true` is shown **as if "Show scores" were off**, whatever the setting: no score,
  no live clock that gives it away is fine to show ("Live" / "Finished" is fine), no goals, no red cards,
  no "winner" styling. Show a small "recorded – no spoilers" mark (a film-reel icon) instead of the score.
- The table looks at the matches of its league of yesterday, today and tomorrow that have started
  (`spoiler_matches`); an older recorded match (its result is already in ESPN's table) does not count.
- A table with `spoiler: true` is shown as with hidden scores: the table **before** the matches of today
  (`live: false` rows, i.e. ignore `rows[].live`, `rows[].move` and use the plain ranks), and no "live
  table" toggle. Simplest: show the table as the client already does with "Show scores" off.
- A goal with `spoiler: true`: no alert (see A).
- The "Show scores" button of a list does **not** reveal a spoiler match; only opening its match page
  does.

### The match page reveals: `GET /sport/match/{id}`

Opening the match page means "I want to know": the server marks the match revealed for this person
(table `sport_revealed`) and answers `spoiler: false`, plus `"was_spoiler": true` when this call ended a
spoiler. Then the normal "Show scores" setting of the client applies. Client: when `was_spoiler` is true
and "Show scores" is on, it may first show "You recorded this match. Show the score?" with a Watch button
(the recording) and a Show button; that is up to the client.

- `?reveal=0` gets the page **without** revealing (for prefetching; then `spoiler` is the real value and
  `was_spoiler` is false). Clients must only call without `reveal=0` when the user really opens the page.

### The recording on the match

Every match (`/sport/day`, `/today` games, `/sport/match/{id}`) has `"recording"`: null or

```json
{"id": 512, "state": "completed", "watchable": true}
```

- `state`: `"planned"` (scheduled), `"recording"` (being recorded now), `"completed"` (done; also while
  the file is processed or uploaded).
- `watchable`: `state` is `recording` or `completed`. Play it like any recording: a `completed` one via
  `GET /recordings/{id}/file`, a `recording` one via `GET /recordings/{id}/live` (as the library does).
- Since 12 Dec a recording that is processed after recording (`processing`) is also found (it was not).

### Example (match in a list)

```json
{"id": "401875528", "kickoff": 1765546200, "state": "post", "status": "FT", "clock": "90'",
 "home": {"id": "139", "name": "Ajax Amsterdam", "short": "AJA", "logo": "...", "score": 4, "winner": true, "color": "", "form": ""},
 "away": {"id": "1915", "name": "FC Utrecht", "short": "UTR", "logo": "...", "score": 0, "winner": false, "color": "", "form": ""},
 "goals": [{"team": "home", "minute": "39'", "player": "...", "own_goal": false, "penalty": false}],
 "reds": [], "venue": "Johan Cruijff Arena", "note": "", "league": "eredivisie", "slug": "ned.1",
 "channels": [{"channel_id": 12, "name": "NL: ESPN 1 HD", "start": 1765545300, "end": 1765552500}],
 "program_id": 99812, "recording": {"id": 512, "state": "completed", "watchable": true},
 "mine": true, "spoiler": true}
```

### Example (table)

```json
{"league": "eredivisie", "name": "Eredivisie", "season": "2026-27", "live": true, "updated": 1765559000,
 "live_matches": 2, "spoiler": true, "spoiler_matches": ["401875528"],
 "groups": [{"name": "", "rows": [{"team_id": "148", "team": "PSV Eindhoven", "rank": 1, "move": 0, "live": null, "...": "..."}]}]}
```

---

## E. The phone as a remote control

Uses the device registry of casting (`POST /devices/hello`, `GET /cast/devices`). A TV is "online" when it
said hello or long-polled `/remote/next` in the last **60 s**.

### TV side: `GET /remote/next?device_id=<id>&wait=25&name=<name>&kind=<webos|androidtv>`

A long poll. Returns at once when a command is waiting, else after `wait` seconds (0..30, default 25)
with an empty command. Each answer carries **one** command (oldest first); `more: true` means another
one is waiting: poll again at once.

```json
{"keys": ["down", "down", "ok"], "text": null, "from": "Twan's phone", "more": false}
```
```json
{"keys": [], "text": null, "from": "", "more": false}
```

- `device_id`: the same id the TV uses for casting (`/devices/hello`, `/cast/next`). **Always send `name`
  and `kind`** (`webos` or `androidtv`): they register the TV when it did not say hello (yet, or since a
  server restart); a TV without a known `kind` is not listed in `/remote/devices`.
- Polling also marks the TV online (it becomes a remote target).
- Client: keep one long poll open while the app runs (foreground); start the next one as soon as the
  answer is handled; after an error wait 5 s. HTTP timeout on the client: `wait` + 10 s.
- Commands older than 10 s are dropped by the server (a late key press must not move the TV later).
- Execute `keys` in order, as if the remote's key was pressed (same focus handling, ~80 ms apart), then
  `text`.
- `text` (string, may be empty): put it into the focused text field, **replacing** its content, and fire
  the field's input/change handling (search as you type). When no text field is focused, open the search
  screen with this text. `null` = no text.

### Phone side: `GET /remote/devices`

The account's TVs that are online now (seen < 60 s), by name.

```json
{"items": [{"device_id": "webos-5c1a9e", "name": "LG TV living room", "kind": "webos", "seen_at": 1765560120.1}]}
```

Only kinds `webos` and `androidtv`. Same account only (also across viewers/profiles of that account).

### Phone side: `POST /remote/send`

```json
{"device_id": "webos-5c1a9e", "keys": ["up", "ok"], "text": null, "from_device_id": "phone-77ab"}
```

- `keys`: 0..20 of: `up`, `down`, `left`, `right`, `ok`, `back`, `home`, `play_pause`, `stop`, `rewind`,
  `forward`, `ch_up`, `ch_down`, `vol_up`, `vol_down`, `mute`, `info`, `guide`, `red`, `green`, `yellow`,
  `blue`, `0`, `1`, `2`, `3`, `4`, `5`, `6`, `7`, `8`, `9`.
- `text`: optional string (≤ 200 characters) or null. At least one key or a text is required.
- `from_device_id`: optional, the phone's own device id (its name is shown as `from`).
- Answer `202 {"ok": true, "queued": 1}` (`queued`: commands waiting for that TV now).
- Errors: `422 VALIDATION_ERROR` (no keys and no text, an unknown key, too many keys; the message names
  the key), `404 NOT_FOUND` (that TV is not online for this account).
- The server keeps at most 20 commands per TV.

Key meaning on the TV: `home` = the app's home screen (Today); `guide` = the guide; `info` = the info /
player buttons; `ch_up`/`ch_down` = next/previous channel; `play_pause`, `stop`, `rewind`, `forward` = the
player; `vol_up`/`vol_down`/`mute`: the app's own volume if it has one, else ignore (the webOS app cannot
change the TV's volume); colour keys as on the remote; digits as the number keys (channel number).

Phone client: a remote screen (More → Remote, and a button on the player/cast menu) with a D-pad, OK,
Back, Home, the player keys, CH±, colours, digits and a text field ("Type on TV") that sends `text` (on
each change, debounced 400 ms, or on Send). Pick the TV from `GET /remote/devices` (refresh every 15 s
while the screen is open). Send each key press at once (one request per press, `keys` of one item); on
404 show "The TV is not open" and refresh the list.
