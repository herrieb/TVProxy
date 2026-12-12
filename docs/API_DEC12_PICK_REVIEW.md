# Berrie's weekly pick and the Year in review (12 Dec 2026)

Server: `app/weekly_pick.py`, `app/review.py`, `app/watch_log.py`. All paths are under the App API
(`/api/app/v1`), signed in as usual (`Authorization: Bearer <device token>`, `X-Profile: <id>` for a
family profile). "The person" is the account or the family profile (`app_api._who`), like Berrie picks.

## Changes

- 12 Dec: first version.

---

## 1. Berrie's weekly pick

One surprising film per person per week. The week runs **Friday to Thursday** (local time,
Europe/Amsterdam); a new pick appears on Friday. The week id is the ISO week of that Friday
(`"2026-W50"` is Friday 11 Dec to Thursday 17 Dec 2026).

The film: rated highly (TMDB 7.0 or more), fits the person's taste (Berrie picks votes, liked films,
what they watched), but is a bit outside the usual (a genre they watch less, an older film, or a
film in another language). Never one they voted on or watched. Films the provider has (playable)
come first. Kids profiles only get films with a known age rating within their age.

### GET /weekly-pick?lang=en|nl|tr

```json
{
  "week": "2026-W50",
  "film": {
    "tmdb_id": 11216,
    "title": "Cinema Paradiso",
    "year": "1988",
    "overview": "A filmmaker recalls his childhood ...",
    "poster": "https://tv.berrie.uk/api/app/v1/img/<sig>?u=...",
    "backdrop": "https://tv.berrie.uk/api/app/v1/img/<sig>?u=...",
    "rating": 8.4,
    "runtime": 155,
    "genres": ["Drama", "Romance"],
    "trailer": "C2-GX0Tltgw",
    "vod_id": 412345
  },
  "reason": "Because you liked The Shawshank Redemption: a bit different, an Italian film from 1988.",
  "reasons": {"en": "Because you liked ...", "nl": "Omdat je ... leuk vond: ...", "tr": "... beğendiğin için: ..."},
  "kind": "foreign"
}
```

- `film` is `null` when there is nothing to pick yet (no TMDB key, empty film table, or the
  pick is still being made: then `"pending": true`; ask again in a minute):
  `{"week": "2026-W50", "film": null}`.
- `trailer`: a YouTube key or `null`. Open `https://www.youtube.com/watch?v=<key>`.
- `vod_id`: the provider film's id in **this viewer's playlist**, playable with the existing
  `GET /vod/{vod_id}` (and `/vod/{vod_id}/info`), or `null` when the playlist does not have it.
- `poster`/`backdrop`: through this server's image cache, may be `""`.
- `rating`: TMDB 0-10, one decimal. `runtime`: minutes, `0` when unknown. `genres`: names in `lang`.
- `reason`: one sentence in `lang` (default: the profile's language, else English). With Ollama
  configured the server may let Berrie write it (short, in the language); otherwise a template.
  `reasons` has the template in all three languages (the Ollama one replaces the asked language).
- `kind`: why it is "a bit different": `"genre"`, `"older"`, `"foreign"` or `"taste"` (nothing
  special, just a strong fit). Informational only.

### POST /weekly-pick/skip?lang=

"Not for me". Stores a **dislike** vote for the film in Berrie picks (`taste_votes`, the same as
the dislike button there) and returns a **new pick for the same week**, same shape as GET. If
nothing else fits: `{"week": ..., "film": null}`. No body needed.

### In GET /today

`"weekly_pick"`: the same object as GET /weekly-pick (with `reason` in the profile's language and
`reasons` for all three), or `null`. Today only **reads** what is ready: the pick is made in the
background (the Today warm-up asks for it; the first Today of the week may still show `null`, the
next one has it). Today is not slower.

### Expected client behaviour

- On Today, a card **"Berrie's pick of the week"** high on the page (after the tip / matches of
  today, before the suggestions): backdrop (or poster), title, year, rating, runtime, genres, the
  `reason` (or `reasons[ui language]` when the UI language differs).
- Buttons:
  - **Play** only when `vod_id` is not null (the normal VOD player, `/vod/{vod_id}`).
  - **Trailer** only when `trailer` is not null (YouTube, like Berrie picks).
  - **Not for me**: `POST /weekly-pick/skip`, replace the card with the answer (hide the card when
    `film` is null).
- Hide the card when `weekly_pick` is null. The pick stays the same all week, so the device may keep
  it with its Today copy.

---

## 2. Year in review

### GET /review?year=2026&lang=en|nl|tr

`year` defaults to the current year (in January: the previous year). Only what the server really
logs is counted; a section that has nothing is `null`; numbers are never invented. Hours have one
decimal.

```json
{
  "year": 2026,
  "lang": "en",
  "hours_total": 312.5,
  "by_month": [10.5, 8.0, 12.0, 20.1, 25.0, 30.2, 18.0, 22.4, 31.0, 40.0, 45.3, 50.0],
  "busiest_day": {"date": "2026-12-05", "hours": 7.5},
  "tv": {
    "hours": 41.0,
    "since": "2026-12-12",
    "shared": true,
    "top_channels": [{"id": 12, "name": "NPO 1 HD", "logo": "https://...", "hours": 12.5}]
  },
  "films": {
    "count": 42, "hours": 88.0,
    "top": [{"title": "Heat", "year": "1995", "poster": "https://...", "hours": 2.8}]
  },
  "series": {
    "episodes": 120, "hours": 95.0,
    "top": [{"title": "Severance", "year": "2022", "poster": "https://...", "episodes": 19, "hours": 15.2}]
  },
  "recordings": {
    "watched": 30, "hours": 70.0, "recorded": 64,
    "top": [{"title": "Studio Voetbal", "count": 9}]
  },
  "radio": {"recordings": 3, "top_stations": [{"id": 4, "name": "Radio 538", "logo": "https://...", "recordings": 2}]},
  "sport": {"matches_recorded": 14, "matches_watched": 9, "hours": 18.0, "top_teams": ["Fenerbahçe", "Ajax"]},
  "berrie": {"votes": 230, "liked": 80, "superliked": 6, "disliked": 120, "ratings": 15, "top_genre": "Thriller"},
  "facts": ["You watched 42 films, 88 hours in all.", "Your channel: NPO 1 HD (12.5 hours)."]
}
```

What each number is (and is not):

| Section | Source | Notes |
|---|---|---|
| `films` | `app_film_progress` (the app's film progress, per person) | One row per film: a film counts once, in the month of its **last** play. Counted when watched or played 10+ min. Hours = the runtime when watched, else the position reached. Rewatches are not counted twice. |
| `series` | `app_film_progress`, episodes of provider series | Same rules per episode. `top` by hours. |
| `recordings` | `app_progress` (per person) + `recordings` | `watched`/`hours`: recordings this person played (10+ min or watched). `recorded`: the recordings made for this **viewer** (household line) that year (completed). A deleted recording still counts in `watched`/`hours`, but has no title in `top`. |
| `tv` | **new log** `tv_watch` (since 12 Dec 2026) | Live TV minutes per channel per day, per **viewer** (the household line, not per person: the live stream does not know the profile), so `shared: true`. Streams under 1 minute are not counted. `null` when nothing is logged. `since` = the first logged day. |
| `radio` | `recordings` with a radio station | Only radio recordings. **Listening is not logged** (the apps play the stations directly), and the song history is per station, not per person: no hours, no top songs. |
| `sport` | recordings (and their progress) whose title is a match (`today.parse_match`) | Live matches watched without recording are only in `tv` (channel hours), not here. |
| `berrie` | `taste_votes`, `watch_ratings` | Votes whose time falls in the year (a vote changed later moves to its new time). `top_genre` = the genre of most liked films (name in `lang`), or null. |
| `by_month`, `hours_total`, `busiest_day` | the sum of films + series + recordings + tv | A film/episode/recording counts on the day of its last play. `busiest_day` null when there is nothing. |
| `facts` | built from the numbers above, in `lang` | 0-6 short sentences. |

Not in the review because it is not logged: radio listening, timeshift use, how long the guide
or the apps were open, adult videos.

### In GET /today

`"review": {"year": 2026, "available": true}` from 1 December to 31 January (in January the year
is the previous year), else `null`.

### Expected client behaviour

- On Today, between 1 Dec and 31 Jan: a small card **"Your 2026 in review"** (only when `review`
  is not null); opening it calls `GET /review?year=<year>&lang=<ui>`.
- The review screen: one page (TV: a vertical list of sections, phone: swipeable cards), in this
  order, each section only when not null:
  1. Headline: `hours_total` hours, a bar chart of `by_month` (Jan..Dec), `busiest_day`.
  2. Films (`count`, `hours`, posters of `top`).
  3. Series (`episodes`, `hours`, `top`).
  4. Live TV (`hours`, `top_channels` with logos; small note "since <since>, whole household").
  5. Recordings (`watched`, `hours`, `recorded`).
  6. Sport, 7. Radio, 8. Berrie (`votes`, `liked`, `top_genre`).
  9. `facts`, one per line.
- When every section is null and `hours_total` is 0: "Not much to show yet."
