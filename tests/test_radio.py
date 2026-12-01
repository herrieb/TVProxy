"""Radio: the list on the website, the App API, now playing from the stream (ICY)."""
import asyncio
import re
import sqlite3

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import admin as admin_mod
from app import radio

API = "/api/app/v1"


def test_the_song_title_from_the_metadata_block():
    assert radio.parse_title(b"StreamTitle='Calum Scott - Dancing';StreamUrl='';\0\0\0") == "Calum Scott - Dancing"
    assert radio.parse_title("StreamTitle='Güneş - NKBİ';".encode()) == "Güneş - NKBİ"
    assert radio.parse_title("StreamTitle='Café';".encode("latin-1")) == "Café"
    assert radio.parse_title(b"\0\0") == ""


def test_the_list_seeded_once_kept_in_order_and_checked():
    db = sqlite3.connect(":memory:")
    first = radio.stations(db)
    assert [s["name"] for s in first][:3] == ["NPO Radio 1", "NPO Radio 2", "NPO 3FM"]
    assert {"Kempen FM", "Power FM", "Radio 538", "Radio Veronica"} <= {s["name"] for s in first}
    assert next(s for s in first if s["name"] == "Kral FM")["hls"] is True
    for s in first:
        radio.delete(db, s["id"])
    assert radio.stations(db) == []                                 # not seeded again
    a = radio.add(db, {"name": "A", "country": "NL", "stream_url": "https://a/x.mp3"})
    b = radio.add(db, {"name": "B", "stream_url": "http://b/y"})
    radio.move(db, b, -1)
    assert [s["name"] for s in radio.stations(db)] == ["B", "A"]
    radio.set_enabled(db, a, False)
    assert [s["name"] for s in radio.stations(db)] == ["B"]
    assert len(radio.stations(db, only_enabled=False)) == 2
    with pytest.raises(ValueError):
        radio.add(db, {"name": "C", "stream_url": "ftp://x"})
    with pytest.raises(ValueError):
        radio.update(db, a, {"name": "", "stream_url": "https://x"})


@pytest.fixture
async def icy_station():
    """A station sending 'StreamTitle' every 64 bytes, like Icecast does."""
    async def stream(request):
        r = web.StreamResponse(headers={"icy-metaint": "64", "Content-Type": "audio/mpeg"})
        await r.prepare(request)
        meta = b"StreamTitle='Kempen Artist - Song';"
        meta += b"\0" * (-len(meta) % 16)
        if request.headers.get("Icy-MetaData") == "1":
            await r.write(b"A" * 64 + bytes([len(meta) // 16]) + meta + b"A" * 64)
        else:
            await r.write(b"A" * 200)
        return r
    app = web.Application()
    app.router.add_get("/stream", stream)
    server = TestServer(app)
    await server.start_server()
    radio._NOW.clear()
    yield f"http://127.0.0.1:{server.port}/stream"
    await server.close()


async def test_now_playing_is_read_from_the_stream_and_kept_briefly(icy_station):
    assert await radio.read_now(icy_station) == "Kempen Artist - Song"
    assert await radio.now_playing(icy_station) == "Kempen Artist - Song"
    radio._NOW[icy_station] = (radio._NOW[icy_station][0], "cached")
    assert await radio.now_playing(icy_station) == "cached"               # within 20 s: no new read
    assert await radio.now_playing("http://127.0.0.1:9/none") == ""        # unreachable: empty, no error


@pytest.fixture
async def admin(full_app):
    client, stores, seed = full_app
    data = await seed()
    await stores["admin_users"].create("twan@x.nl", "Twan", "geheim1", "owner")
    admin_mod.LOGIN_FAILURES.clear()
    r = await client.post("/admin/login", data={"email": "twan@x.nl", "password": "geheim1"}, allow_redirects=False)
    assert r.status == 302
    return client, stores


async def test_the_website_list_is_what_the_apps_get(admin, icy_station):
    client, stores = admin
    page = await (await client.get("/admin/radio")).text()
    assert "Kempen FM" in page and "Power FM" in page
    token = re.search(r'name="_csrf" value="([^"]+)"', page).group(1)
    r = await client.post("/admin/radio", data={"_csrf": token, "name": "Test FM", "country": "Nederland",
                                                "stream_url": icy_station})
    assert r.status == 200 and "Added Test FM" in await r.text()
    bad = await client.post("/admin/radio", data={"_csrf": token, "name": "X", "stream_url": "nope"})
    assert "must start with http" in await bad.text()
    r = await client.post(f"{API}/login", json={"email": "twan@x.nl", "password": "geheim1", "device_name": "TV"})
    auth = {"Authorization": "Bearer " + (await r.json())["token"]}
    items = (await (await client.get(f"{API}/radio", headers=auth)).json())["items"]
    test_fm = next(i for i in items if i["name"] == "Test FM")
    assert test_fm["stream_url"] == icy_station and items[0]["name"] == "NPO Radio 1"
    now = await (await client.get(f"{API}/radio/{test_fm['id']}/now", headers=auth)).json()
    assert now["title"] == "Kempen Artist - Song"
    page = await (await client.get(f"/admin/radio?test={test_fm['id']}")).text()
    assert "Now playing: <b>Kempen Artist - Song</b>" in page
    await client.post(f"/admin/radio/{test_fm['id']}/toggle", data={"_csrf": token})
    items = (await (await client.get(f"{API}/radio", headers=auth)).json())["items"]
    assert "Test FM" not in {i["name"] for i in items}
    assert (await client.get(f"{API}/radio/{test_fm['id']}/now", headers=auth)).status == 404


async def test_the_logo_is_fetched_once_and_served_without_a_token(admin, tmp_path, monkeypatch):
    client, stores = admin
    monkeypatch.setenv("TVPROXY_RADIO_LOGOS", str(tmp_path))
    calls = []
    async def pic(request):
        calls.append(1)
        return web.Response(body=b"\x89PNG" + b"x" * 100, content_type="image/png")
    app = web.Application(); app.router.add_get("/logo.png", pic)
    server = TestServer(app); await server.start_server()
    try:
        page = await (await client.get("/admin/radio")).text()
        token = re.search(r'name="_csrf" value="([^"]+)"', page).group(1)
        await client.post("/admin/radio", data={"_csrf": token, "name": "Logo FM", "stream_url": "https://x/s.mp3",
                                                "logo_url": f"http://127.0.0.1:{server.port}/logo.png"})
        r = await client.post(f"{API}/login", json={"email": "twan@x.nl", "password": "geheim1", "device_name": "TV"})
        auth = {"Authorization": "Bearer " + (await r.json())["token"]}
        items = (await (await client.get(f"{API}/radio", headers=auth)).json())["items"]
        st = next(i for i in items if i["name"] == "Logo FM")
        path = "/" + st["logo"].split("/", 3)[3]
        for _ in range(2):
            r = await client.get(path)                     # no token: an <img> sends none
            assert r.status == 200 and r.headers["Content-Type"] == "image/png"
            assert (await r.read()).startswith(b"\x89PNG")
        assert len(calls) == 1
        assert next(i for i in items if i["name"] == "Radyo D")["logo"] == ""
        r538 = next(i for i in items if i["name"] == "Radio 538")["logo"]
        r = await client.get("/" + r538.split("/", 3)[3])
        assert r.status == 200 and r.headers["Content-Type"] == "image/png"
    finally:
        await server.close()


def test_an_existing_list_gets_the_built_in_logos_and_arrow_once():
    db = sqlite3.connect(":memory:")
    db.executescript(radio.SCHEMA)
    now = 1.0
    rows = [("Radio 538", "", 10), ("Kempen FM", "https://www.kempenfm.nl/wp-content/uploads/2018/08/cropped-Logo-copy-192x192.png", 20),
            ("Sky Radio", "https://example.com/my-own.png", 30), ("Sublime", "", 40), ("Radyo D", "", 50)]
    for name, logo, sort in rows:
        db.execute("INSERT INTO radio_stations (name, stream_url, logo_url, sort, created_at) VALUES (?,?,?,?,?)",
                   (name, "https://x/" + name, logo, sort, now))
    db.execute("INSERT INTO radio_meta VALUES ('seeded', '1')")
    db.commit()
    got = {s["name"]: s for s in radio.stations(db)}
    assert got["Radio 538"]["logo_url"] == "builtin:radio-538"
    assert got["Kempen FM"]["logo_url"] == "builtin:kempen-fm"           # the old cropped one replaced
    assert got["Sky Radio"]["logo_url"] == "https://example.com/my-own.png"  # set by hand: kept
    assert got["Radyo D"]["logo_url"] == ""
    order = [s["name"] for s in radio.stations(db)]
    assert order.index("Arrow Classic Rock") == order.index("Sublime") + 1
    radio.delete(db, next(s["id"] for s in radio.stations(db) if s["name"] == "Arrow Classic Rock"))
    assert "Arrow Classic Rock" not in {s["name"] for s in radio.stations(db)}   # not added again
    assert radio.logo_version({"logo_url": "builtin:kempen-fm"}) != radio.logo_version({"logo_url": "builtin:slam"})


def test_belgium_and_roslo_reach_an_existing_list_once_in_their_place():
    db = sqlite3.connect(":memory:")
    db.executescript(radio.SCHEMA)
    for i, name in enumerate(["Kempen FM", "BNR Nieuwsradio", "Power FM"]):
        db.execute("INSERT INTO radio_stations (name, country, stream_url, sort, created_at) VALUES (?,?,?,?,1)",
                   (name, "Türkiye" if name == "Power FM" else "Nederland", "https://x/" + name, (i + 1) * 10))
    db.executemany("INSERT INTO radio_meta VALUES (?, '1')", [("seeded",), ("v2",)])
    db.commit()
    got = radio.stations(db)
    mine = ["Kempen FM", "Roslo Radio", "BNR Nieuwsradio", "MNM", "Studio Brussel", "Power FM"]
    assert [s["name"] for s in got if s["name"] in mine] == mine
    names = [s["name"] for s in got]
    assert len(names) == 6 + 23 + 7                                 # and the stations of v4 and v5
    assert names.index("Klara") < names.index("Power FM") and names.index("Alem FM") > names.index("Power FM")
    assert {s["name"]: s["country"] for s in got}["MNM"] == "België"
    assert all(s["logo_url"].startswith("builtin:") for s in got if s["name"] in ("MNM", "Studio Brussel", "Roslo Radio"))
    radio.delete(db, next(s["id"] for s in got if s["name"] == "MNM"))
    assert "MNM" not in {s["name"] for s in radio.stations(db)}


def test_v5_turkish_stations_come_first_in_the_chosen_order():
    db = sqlite3.connect(":memory:")
    db.executescript(radio.SCHEMA)
    for i, (name, c) in enumerate([("NPO Radio 1", "Nederland"), ("Power FM", "Türkiye"), ("Süper FM", "Türkiye"),
                                   ("Virgin Radio Türkiye", "Türkiye"), ("TRT FM", "Türkiye")]):
        db.execute("INSERT INTO radio_stations (name, country, stream_url, sort, created_at) VALUES (?,?,?,?,1)",
                   (name, c, "https://x/" + name, (i + 1) * 10))
    db.executemany("INSERT INTO radio_meta VALUES (?, '1')", [(k,) for k in ("seeded", "v2", "v3", "v4")])
    db.commit()
    got = radio.stations(db)
    tr = [s["name"] for s in got if s["country"] == "Türkiye"]
    assert tr == ["Slow Türk", "Kafa Radyo", "Virgin Radio Türkiye", "Power FM", "PowerTürk", "Pal FM", "Pal Nostalji",
                  "Radyo 45'lik", "Fenomen Türk", "Süper FM", "TRT FM"]
    assert [s["name"] for s in got][0] == "NPO Radio 1"
    assert all(s["logo_url"].startswith("builtin:") for s in got if s["name"] in dict(radio.ADDED)["v5"])
    # once: moving one afterwards stays
    radio.move(db, next(s["id"] for s in got if s["name"] == "TRT FM"), -1)
    assert [s["name"] for s in radio.stations(db) if s["country"] == "Türkiye"][-2:] == ["TRT FM", "Süper FM"]
