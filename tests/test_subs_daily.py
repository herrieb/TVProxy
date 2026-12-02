"""The nightly job that spends the leftover OpenSubtitles downloads (app/subs_daily.py)."""
import datetime as dt
import time

import pytest
from aiohttp import web

from app import more, subs_daily, today
from test_today import _films_db, add_channel, cache, movie_answer
from test_more import fake, SRT


@pytest.fixture(autouse=True)
def _fresh():
    saved = dict(more._OS)
    more._OS.update(token="", base="", at=0.0, who="", remaining=None, reset="", blocked_until=0.0, login_error="")
    yield
    more._OS.clear()
    more._OS.update(saved)


def test_next_run_is_shortly_before_the_reset():
    noon = dt.datetime(2026, 12, 2, 12, 0, tzinfo=dt.timezone.utc).timestamp()
    midnight = dt.datetime(2026, 12, 3, 0, 0, tzinfo=dt.timezone.utc).timestamp()
    assert subs_daily.next_run(noon, "") == midnight - subs_daily.RUN_BEFORE
    assert subs_daily.next_run(noon, "2026-12-02T18:00:00.000Z") == midnight - 6 * 3600 - subs_daily.RUN_BEFORE
    assert subs_daily.next_run(midnight - 60, "") == midnight - 60                   # already in the window: now


async def test_leftover_downloads_go_to_the_highlight_first_then_the_rest_never_twice(tmp_path, monkeypatch):
    d = _films_db(tmp_path)
    path = str(tmp_path / "f.db")
    gf = add_channel(d, "NL: The Godfather - 1972", "Movies: NL", "http://p/movie/u/p/1.mkv")
    add_channel(d, "EN: The Godfather - 1972", "Movies: EN", "http://p/movie/u/p/9.mkv")       # the same film again
    add_channel(d, "NL: Pulp Fiction (1994)", "Movies: NL", "http://p/movie/u/p/2.mkv")
    add_channel(d, "NL: Some Film - 2001", "Movies: NL", "http://p/movie/u/p/4.mkv")           # not top rated
    add_channel(d, "NL: Unknown Film - 2003", "Movies: NL", "http://p/movie/u/p/5.mkv")        # TMDB does not know it
    cache(d, "top_rated", "1", "", {"results": [movie_answer(238, "The Godfather", "1972", 8.7),
                                                movie_answer(680, "Pulp Fiction", "1994", 8.5)]})
    cache(d, "movie_y", "some film", "2001", {"id": 77, "title": "Some Film"})
    cache(d, "movie_y", "unknown film", "2003", None)
    d.execute("INSERT OR REPLACE INTO settings (key, value, updated_at) VALUES ('opensubtitles_key', 'oskey', 1)")
    d.commit()
    now = time.time()
    hl = today.pick_highlight(today.best_films(d, [], lambda u: u), today.local_now(now).date())
    first, second = (238, 680) if hl["tmdb_id"] == 238 else (680, 238)
    state = {"remaining": 4}
    calls = []

    async def search(request):
        tid = int(request.query["tmdb_id"])
        calls.append(("search", tid))
        langs = {238: ("nl", "en", "tr"), 680: ("en", "nl"), 77: ("en",)}.get(tid, ())
        return web.json_response({"data": [
            {"id": f"{tid}{lang}", "attributes": {"language": lang, "download_count": 100 - k, "release": f"{tid}-{lang}-{k}",
                                                  "files": [{"file_id": tid * 100 + j * 10 + k, "file_name": "x.srt"}]}}
            for j, lang in enumerate(langs) for k in range(2)]})

    async def download(request):
        fid = (await request.json())["file_id"]
        if state["remaining"] <= 0:
            return web.json_response({"message": "limit", "remaining": 0,
                                      "reset_time_utc": "2999-01-01T00:00:00.000Z"}, status=406)
        state["remaining"] -= 1
        calls.append(("download", fid))
        return web.json_response({"link": str(request.url.with_path("/file/x.srt")), "remaining": state["remaining"],
                                  "reset_time_utc": "2999-01-01T00:00:00.000Z"})

    async def file(request):
        return web.Response(body=SRT.encode())
    server = await fake([("GET", "/subtitles", search), ("POST", "/download", download), ("GET", "/file/{name}", file)])
    monkeypatch.setattr(more, "OPENSUBTITLES_API", str(server.make_url("")).rstrip("/"))
    monkeypatch.setenv("TVPROXY_SUBTITLES_DIR", str(tmp_path / "subs"))
    try:
        # night 1: 4 downloads left -> today's highlight first (the best one per language), then the next highlight
        out = await subs_daily.run_once(path, now)
        got = [c[1] for c in calls if c[0] == "download"]
        firsts = {238: [23800, 23810, 23820], 680: [68010, 68000]}      # nl, en, tr
        assert got == (firsts[first] + firsts[second])[:4], got
        assert out["downloaded"] == 4 and out["stopped"] == "none left"
        assert len(list((tmp_path / "subs").glob("*.vtt"))) == 4
        # night 2: new downloads; nothing a film already has is fetched again (the Godfather is in twice: once)
        more._OS.update(remaining=None, blocked_until=0.0, reset="")
        state["remaining"] = 10
        calls.clear()
        out = await subs_daily.run_once(path, now)
        night1 = (firsts[first] + firsts[second])[:4]
        got = [c[1] for c in calls if c[0] == "download"]
        assert sorted(got) == sorted(set(firsts[238] + firsts[680] + [7700]) - set(night1)), got
        assert not [c for c in calls if c[0] == "search" and c[1] in (238, 680)]    # lists kept, no new searches
        assert out["stopped"] == ""                                                # everything there is, done
        # night 3: nothing new to fetch at all
        calls.clear()
        out = await subs_daily.run_once(path, now)
        assert out["downloaded"] == 0 and not [c for c in calls if c[0] == "download"]
        # no key: nothing
        d.execute("UPDATE settings SET value='' WHERE key='opensubtitles_key'")
        d.commit()
        assert (await subs_daily.run_once(path, now))["stopped"] == "no key"
        assert gf
    finally:
        await server.close()
