# Today page, Series, Continue watching (spec, 1 Dec 2026)

Server first (app/, live on the Pi), then the LG webOS app (webos/app), later Android + desktop.
All under `/api/app/v1`, Bearer token, JSON, times in Unix seconds. Lists that the app keeps on the
device use `_delta_response` (ETag + `?delta=1`), like /films.

## 0. TMDB on the Pi

The TMDB key lives on srv01 (app/library.py settings, set via Admin → Media). The Pi needs it too:
`settings` key `tmdb_key` on the Pi; the Admin → Media form saves it on both (srv01 as now + Pi).
TMDB answers are cached in a Pi table `tmdb_cache (kind, query, year, answer_json, fetched_at)`
(found: 30 days, not found: 7 days), at most ~4 requests/s. Covers go through `/img` (`_img_url`).

## 1. Series (provider, American only for now)

Playlist entries with a `…/series/…` link are episodes (like `/movie/` = films): they leave
`/channels` too. Groups used now: `Series: Netflix`, `Series: HBO `, `Series: Apple TV+`, `Series: Other`
(only the episodes in the viewer's playlist count, like films).

Episode names: `Under Salt Marsh (2026) S01 E02`, `Beyond Paradise (2023) S01 E00`, `Show S01E04`,
`My Life with the Walter Boys (NE) S03 E07`. Show = title (+ year); season/episode numbers from
`S(\d+)\s*E(\d+)`. Group all episodes of a show (across groups, deduplicated by season+episode).

American only: TMDB `search/tv` (title, first_air_date_year) → `origin_country` contains "US". Shows TMDB
does not know (yet) are left out. TMDB also gives poster, overview, rating (vote_average), and the
episode names (`tv/{id}/season/{n}`, optional, cached).

`GET /series` (delta, id `id`):
```json
{"items": [{"id": "s3f9a…", "title": "The Simpsons", "year": "1989", "poster": "https://…/img/…", "overview": "…",
  "rating": 8.7, "seasons": [{"season": 1, "episodes": [
     {"id": "p123", "vod": 123, "season": 1, "episode": 1, "title": "Simpsons Roasting on an Open Fire",
      "container": "mkv", "progress": {"position_s": 0, "duration_s": 0, "watched": 0, "updated_at": 0} | null}]}]}]}
```
Seasons and episodes sorted by number. Playing: `/vod/<vod>` (also for `/series/` links), progress
`PUT /films/p<id>/progress` (as provider films).

## 2. Continue watching

`GET /continue` → the last 20 things this account started and did not finish, newest first:
```json
{"items": [{"kind": "episode" | "provider" | "film" | "recording", "id": "p123" | "<film id>" | "r45",
  "title": "The Simpsons", "subtitle": "S05 E03 · Homer Goes to College", "poster": "…" | "",
  "position_s": 812, "duration_s": 1320, "updated_at": 1764612345,
  "vod": 123 | null, "film_id": "aaaaaaaaaaaa" | null, "recording_id": 45 | null, "show_id": "s3f9a…" | null}]}
```
From `app_film_progress` (provider films, episodes, home films) and `app_progress` (recordings):
position > 30 s and not watched. A finished episode (watched) is replaced by the next episode of
that show (position 0) when there is one. Items that no longer exist are skipped.

## 3. Today

`GET /today` (no delta; the app asks when Today opens and every 5 min):
```json
{"date": "2026-12-01", "generated_at": 1764612345,
 "weather": {"place": "Weert", "temp_c": 6.1, "min_c": 2.0, "max_c": 8.4, "code": 61, "text": "Light rain",
             "rain_mm": 3.2, "wind_kmh": 18, "hours": [{"t": 1764612000, "temp_c": 6, "code": 61}]} | null,
 "tip": {"kind": "match" | "film" | "highlight", "title": "Ajax – PSV", "subtitle": "Eredivisie · 20:00 · ESPN 1",
         "reason": "Top match today", "poster": "" , "ref": {"match": 0} | {"film": 0} | {"highlight": true}},
 "matches": [{"competition": "Eredivisie" | "Süper Lig" | "F1", "title": "Ajax – PSV", "home": "Ajax", "away": "PSV",
              "start": 1764615600, "end": 1764622800, "live": true,
              "channels": [{"channel_id": 12, "name": "NL: ESPN 1"}], "program_id": 99881,
              "recording": {"id": 5, "state": "planned" | "recording" | "completed"} | null}],
 "films": [{"title": "Meg 2: The Trench", "year": "2023", "genre": "Actie", "start": …, "end": …,
            "channel_id": 31, "channel": "NL: Veronica HD", "program_id": 4433, "poster": "…", "rating": 6.6,
            "overview": "…", "recording": null}],
 "highlight": {"id": "p555", "vod": 555, "title": "The Godfather", "year": "1972", "poster": "…", "rating": 8.7,
               "overview": "…", "reason": "Best films: one every day"} | null,
 "new_recordings": [{"id": 45, "title": "F1: GP Qatar", "end": 1764570000}]}
```
- **Matches** (today, local time Europe/Amsterdam, from now − 2 h to midnight; tomorrow 00:00–02:00 too):
  guide programmes on channels in the viewer's playlist whose title has two teams of the Eredivisie
  2026-27 or the Süper Lig 2026-27 (team names with their spellings: "Fenerbahce", "Fenerbahçe", "FENERBAHCE",
  "Go Ahead Eagles", "GA Eagles", "Başakşehir", "Basaksehir", …) separated by " - ", " – ", " vs ";
  and F1 (titles with "Formule 1"/"Formula 1"/"F1" + race/kwalificatie/qualifying/sprint/Grand Prix/GP).
  Left out: reruns and summaries ("samenvatting", "highlights", "BANT", "tekrar", "özet", "herhaling",
  "(h)", "magazine", "studio" alone), programmes < 45 min. One entry per match (the quality variants and
  channels of the same programme together; `channels` best first, `program_id` of the best).
  `live`: on now. Competition from the teams (both Eredivisie → "Eredivisie", both Süper Lig →
  "Süper Lig", else the competition word in the title, else "Football"). Sorted by start.
- **Films tonight** (today 18:00 – 01:00, from now): free-to-air channels NL (NPO 1-3, RTL 4/5/7/8, SBS6,
  SBS9, Net5, Veronica) and TR (TRT 1, ATV, Show TV, Star TV, Kanal D, NOW, TV8, Kanal 7) in the playlist;
  programmes ≥ 80 min whose title (Dutch genre word at the end stripped: Thriller, Actie, Komedie, Drama,
  Horror, Avontuur, Familie, Romantiek, Sciencefiction, Western, Misdaad, Animatie, Fantasy, Oorlog,
  Romantische komedie, Biografie, Muziek, Documentaire) is a TMDB film (search/movie, title match).
  RTL 7 and Veronica first, then by start. One entry per film.
- **Highlight** ("best films", one every day): the provider films in the viewer's playlist that are in
  TMDB's top rated (pages 1–25 of `movie/top_rated`, cached for a week), matched by title + year;
  pick by day number (`date.toordinal() % len(list)`), so it changes every day.
- **Tip of the day**: the biggest match (both teams in the top list: Ajax, PSV, Feyenoord, AZ, Twente,
  Fenerbahçe, Galatasaray, Beşiktaş, Trabzonspor) or an F1 race/qualifying; else the best-rated film
  tonight (rating ≥ 7); else the highlight.
- **Weather**: Open-Meteo (no key): `https://api.open-meteo.com/v1/forecast?latitude=…&longitude=…&current=temperature_2m,weather_code,wind_speed_10m&daily=temperature_2m_min,temperature_2m_max,precipitation_sum,weather_code&hourly=temperature_2m,weather_code&timezone=Europe%2FAmsterdam&forecast_days=1`,
  cached 30 min. The place is a website setting (Admin → Settings: "Weather place", looked up once with
  Open-Meteo geocoding → name, lat, lon). No place set → `weather: null`.
- **new_recordings**: recordings completed in the last 24 h (the viewer's).
- `recording` on matches/films: a planned/running/finished recording of that programme (by program_id or
  channel + overlap). Recording = the existing `POST /recordings {"program_id": …}`.

## 4. webOS app

- The app opens on **Today** (new first menu item; the old Home goes or merges). Rows, top to bottom:
  weather card (place, now, min/max, rain, icon from the code) + date; **Tip of the day** (big card:
  Watch / Record); **Continue watching** (posters with progress bars; OK plays at the position; the next
  episode for finished ones); **Matches today** (time, competition, teams, channel, ● LIVE; OK = watch
  when live, else a dialog Watch / Record / Cancel recording; ⏺ when recording is planned);
  **Live now** (favourites with what is on: from guide-now); **Films tonight** (poster, title, channel,
  time, rating; OK = dialog Watch (when on) / Record); **Best film of the day** (the highlight; plays the
  provider film); **New recordings**; **Radio** (last station).
- **Series**: in Films, a tab "Series" (after Provider): show posters A–Z with search; a show opens a
  page: poster, title, year, rating, overview, a **season selector** (dropdown/buttons), the episodes of
  that season (number, title, progress, ✓ watched); OK plays; at the end of an episode the next one
  starts (with a 10 s "Next episode" countdown that Back cancels).
- Record buttons everywhere a programme is shown (match, film, tip).
