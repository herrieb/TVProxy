"""Family profiles (app/family.py): own progress and favourites, the kids profile's content, PIN and time limit."""
from app import family, today
from tests.test_today import API, H, add_channel, app, cache, db, tv_answer, movie_answer  # noqa: F401


def P(token, pid):
    return {**H(token), "X-Profile": str(pid)}


def test_age_ratings_from_tmdb():
    rd = {"results": [{"iso_3166_1": "US", "release_dates": [{"certification": "PG-13"}]},
                      {"iso_3166_1": "NL", "release_dates": [{"certification": ""}, {"certification": "12"}]}]}
    assert family.movie_age(rd) == 12, "Kijkwijzer first"
    assert family.movie_age({"results": [{"iso_3166_1": "US", "release_dates": [{"certification": "G"}]}]}) == 0
    assert family.movie_age({"results": [{"iso_3166_1": "NL", "release_dates": [{"certification": "AL"}]}]}) == 0
    assert family.movie_age({"results": []}) is None
    assert family.tv_age({"results": [{"iso_3166_1": "US", "rating": "TV-Y7"}]}) == 7
    assert family.tv_age({"results": [{"iso_3166_1": "US", "rating": "TV-MA"}]}) == 17
    assert family.tv_age({}) is None


async def test_profiles_and_the_parent_pin(app):  # noqa: F811
    client, stores, data, token = app
    r = await (await client.get(f"{API}/profiles", headers=H(token))).json()
    assert [p["id"] for p in r["items"]] == [0] and r["items"][0]["name"] == "Twan" and r["pin_set"] is False
    kid = await client.post(f"{API}/profiles", headers=H(token), json={"name": "Noor", "kind": "kid", "max_age": 9,
                                                                         "minutes_per_day": 60})
    assert kid.status == 201
    kid = await kid.json()
    assert kid["kind"] == "kid" and kid["max_age"] == 9 and kid["limit_s"] == 3600 and kid["left_s"] == 3600
    assert (await client.post(f"{API}/profiles", headers=H(token), json={"name": "X", "kind": "kid", "max_age": 7})).status == 422
    assert (await client.put(f"{API}/profiles/pin", headers=H(token), json={"pin": "12"})).status == 422
    assert (await client.put(f"{API}/profiles/pin", headers=H(token), json={"pin": "4321"})).status == 200
    # with a PIN: changes need it
    assert (await client.post(f"{API}/profiles", headers=H(token), json={"name": "Mam"})).status == 403
    mam = await client.post(f"{API}/profiles", headers=H(token), json={"name": "Mam", "pin": "4321"})
    assert mam.status == 201
    assert (await client.put(f"{API}/profiles/pin", headers=H(token), json={"pin": "1111", "old": "0000"})).status == 403
    # the kids profile cannot change anything, nor set the PIN
    assert (await client.post(f"{API}/profiles", headers=P(token, kid["id"]), json={"name": "Y", "pin": "4321"})).status == 403
    assert (await client.delete(f"{API}/profiles/{kid['id']}?pin=4321", headers=P(token, kid["id"]))).status == 403
    assert (await client.put(f"{API}/profiles/pin", headers=P(token, kid["id"]), json={"pin": "1111", "old": "4321"})).status == 403
    assert (await (await client.post(f"{API}/profiles/pin-check", headers=H(token), json={"pin": "4321"})).json()) == {"ok": True}
    family._WRONG.clear()
    for _ in range(5):
        assert (await client.post(f"{API}/profiles/pin-check", headers=H(token), json={"pin": "0000"})).status == 403
    assert (await client.post(f"{API}/profiles/pin-check", headers=H(token), json={"pin": "4321"})).status == 429, "locked"
    family._WRONG.clear()
    names = [p["name"] for p in (await (await client.get(f"{API}/profiles", headers=H(token))).json())["items"]]
    assert names == ["Twan", "Noor", "Mam"]
    assert (await client.delete(f"{API}/profiles/{(await mam.json())['id']}?pin=4321", headers=H(token))).status == 200


async def test_each_profile_its_own_progress_and_favourites(app):  # noqa: F811
    client, stores, data, token = app
    d = db(stores)
    film = add_channel(d, "NL: Coco - 2017", "Movies: NL - Kids", "http://prov.example/movie/u/p/77.mkv")
    mam = await (await client.post(f"{API}/profiles", headers=H(token), json={"name": "Mam"})).json()
    await client.put(f"{API}/films/p{film}/progress", headers=P(token, mam["id"]), json={"position_s": 900, "duration_s": 6000})
    mine = (await (await client.get(f"{API}/continue", headers=H(token))).json())["items"]
    hers = (await (await client.get(f"{API}/continue", headers=P(token, mam["id"]))).json())["items"]
    assert not mine and [c["title"] for c in hers] == ["Coco"]
    ch = data["channels"][0]["id"]
    await client.put(f"{API}/favorites", headers=P(token, mam["id"]), json={"channel_ids": [ch]})
    assert ch in (await (await client.get(f"{API}/favorites", headers=P(token, mam["id"]))).json())["channel_ids"]
    assert ch not in (await (await client.get(f"{API}/favorites", headers=H(token))).json())["channel_ids"]
    assert (await (await client.get(f"{API}/favorites", headers=P(token, 999))).json())["channel_ids"] == \
        (await (await client.get(f"{API}/favorites", headers=H(token))).json())["channel_ids"], "unknown profile: the main one"


async def test_the_kids_profile_sees_kids_content_only(app):  # noqa: F811
    client, stores, data, token = app
    d = db(stores)
    family._KIDS_CACHE.clear()
    nick = add_channel(d, "NL: Nickelodeon", "Netherland - Kinderen")
    pebble = add_channel(d, "NL: Pebble TV", "Netherland - Documentaires")            # a kids brand in another group
    event = add_channel(d, "[DisneySE] (4/9) 20:45 Real Betis - Real Madrid", "Sweden - Disney+")
    coco = add_channel(d, "NL: Coco - 2017", "Movies: NL - Kids", "http://prov.example/movie/u/p/1.mkv")
    scary = add_channel(d, "NL: Scary Kids - 2019", "Movies: Kids", "http://prov.example/movie/u/p/2.mkv")
    paddington = add_channel(d, "NL: Paddington - 2014", "Movies: Comedy", "http://prov.example/movie/u/p/3.mkv")
    heat = add_channel(d, "NL: Heat - 1995", "Movies: Action", "http://prov.example/movie/u/p/4.mkv")
    for t, y, i, age in [("scary kids", "2019", 11, 16), ("paddington", "2014", 12, 6), ("heat", "1995", 13, None)]:
        cache(d, "movie", t, y, movie_answer(i, t.title(), y))
        cache(d, "cert", str(i), "", {"age": age})
    bluey = add_channel(d, "Bluey (2018) S01 E01", "Series: Other", "http://prov.example/series/u/p/5.mkv")
    add_channel(d, "The Boys (2019) S01 E01", "Series: Other", "http://prov.example/series/u/p/6.mkv")
    cache(d, "tv", "bluey", "2018", tv_answer(70, "Bluey", "US", "2018"))
    cache(d, "tv", "the boys", "2019", tv_answer(71, "The Boys", "US", "2019"))
    cache(d, "tv_cert", "70", "", {"age": 0})
    cache(d, "tv_cert", "71", "", {"age": 17})
    kid = await (await client.post(f"{API}/profiles", headers=H(token), json={"name": "Noor", "kind": "kid", "max_age": 9})).json()
    K = P(token, kid["id"])
    names = {c["id"] for c in (await (await client.get(f"{API}/channels?limit=5000", headers=K)).json())["items"]}
    assert names == {nick, pebble}, "only kids channels (not the sports events)"
    films = {f["vod"] for f in (await (await client.get(f"{API}/films", headers=K)).json())["items"] if f.get("vod")}
    assert films == {coco, paddington}, "kids groups unless rated older; other films only rated young enough"
    shows = [s["title"] for s in (await (await client.get(f"{API}/series", headers=K)).json())["items"]]
    assert shows == ["Bluey"]
    assert (await client.get(f"{API}/vod/{heat}", headers=K)).status in (403, 404)
    everything = {c["id"] for c in (await (await client.get(f"{API}/channels?limit=5000", headers=H(token))).json())["items"]}
    assert event in everything and nick in everything, "the main profile: the whole playlist"
    assert bluey


async def test_the_kids_daily_time_limit(app):  # noqa: F811
    client, stores, data, token = app
    await client.put(f"{API}/profiles/pin", headers=H(token), json={"pin": "4321"})
    kid = await (await client.post(f"{API}/profiles", headers=H(token), json={"name": "Noor", "kind": "kid", "max_age": 6,
                                                                               "minutes_per_day": 2, "pin": "4321"})).json()
    K = P(token, kid["id"])
    r = await (await client.post(f"{API}/profiles/usage", headers=K, json={"seconds": 60})).json()
    assert r == {"used_s": 60, "limit_s": 120, "left_s": 60}
    r = await (await client.post(f"{API}/profiles/usage", headers=K, json={"seconds": 9999})).json()
    assert r["used_s"] == 240 and r["left_s"] == 0, "at most 3 minutes a report"
    family._WRONG.clear()
    assert (await client.post(f"{API}/profiles/{kid['id']}/extra", headers=K, json={"pin": "1", "minutes": 30})).status == 403
    r = await (await client.post(f"{API}/profiles/{kid['id']}/extra", headers=K, json={"pin": "4321", "minutes": 30})).json()
    assert r["limit_s"] == 120 + 1800 and r["left_s"] == 1680
    listed = [p for p in (await (await client.get(f"{API}/profiles", headers=H(token))).json())["items"] if p["id"] == kid["id"]][0]
    assert listed["used_s"] == 240 and listed["left_s"] == 1680
    assert (await client.post(f"{API}/profiles/usage", headers=H(token), json={"seconds": 60})).status == 404
    assert today.local_now


async def test_each_profile_its_own_language(app):  # noqa: F811
    client, stores, data, token = app
    await client.put(f"{API}/profiles/pin", headers=H(token), json={"pin": "4321"})
    tugce = await client.post(f"{API}/profiles", headers=H(token), json={"name": "Tugce", "lang": "tr", "pin": "4321"})
    assert tugce.status == 201 and (await tugce.json())["lang"] == "tr"
    assert (await client.post(f"{API}/profiles", headers=H(token), json={"name": "X", "lang": "de", "pin": "4321"})).status == 422
    assert (await client.put(f"{API}/profiles/0", headers=H(token), json={"lang": "nl"})).status == 403, "the PIN"
    main = await client.put(f"{API}/profiles/0", headers=H(token), json={"lang": "nl", "pin": "4321"})
    assert main.status == 200 and (await main.json())["lang"] == "nl"
    items = (await (await client.get(f"{API}/profiles", headers=H(token))).json())["items"]
    assert [(p["name"], p["lang"]) for p in items] == [("Twan", "nl"), ("Tugce", "tr")]
    await client.put(f"{API}/profiles/0", headers=H(token), json={"name": "Papa", "lang": "nl", "pin": "4321"})
    await client.put(f"{API}/profiles/0", headers=H(token), json={"lang": "en", "pin": "4321"})
    items = (await (await client.get(f"{API}/profiles", headers=H(token))).json())["items"]
    assert (items[0]["name"], items[0]["lang"]) == ("Papa", "en"), "its own name, kept when only the language changes"
