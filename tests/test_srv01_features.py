"""Features that came from srv01's copy: movies, direct provider URLs, the
viewer's own schedule pages, the soft record page, browsers at / go to the admin."""

import time

from app import main as main_mod

MAC = "Mozilla/5.0 (Macintosh)"


async def test_movies_in_playlist_and_served_with_range(full_app, tmp_path):
    client, stores, seed = full_app
    data = await seed()
    token = data["viewer"]["token"]
    movies = tmp_path / "movies"
    (movies / "sub").mkdir(parents=True)
    (movies / "sub" / "Big Movie.mp4").write_bytes(b"0123456789" * 100)
    (movies / ".hidden.mp4").write_bytes(b"x")
    await stores["settings"].set("movie_dir", str(movies))
    main_mod._MOVIE_CACHE.update(stamp=0.0, files=[])

    m3u = await (await client.get(f"/playlist.m3u?token={token}")).text()
    assert '#EXTINF:-1 group-title="Movies",Big Movie' in m3u
    assert f"/movie/0?token={token}" in m3u
    listing = await (await client.get(f"/movies/list?token={token}")).json()
    assert [m["name"] for m in listing] == ["Big Movie"]
    r = await client.get(f"/movie/0?token={token}", headers={"Range": "bytes=10-19"})
    assert r.status == 206 and await r.read() == b"0123456789"
    assert (await client.get("/movie/0?token=bad")).status == 403


async def test_original_provider_urls_option(full_app):
    client, stores, seed = full_app
    data = await seed()
    token = data["viewer"]["token"]
    m3u = await (await client.get(f"/playlist.m3u?token={token}")).text()
    assert "/live/nl-npo-1.m3u8?token=" in m3u
    await stores["settings"].set("m3u_original_urls", "1")
    m3u = await (await client.get(f"/playlist.m3u?token={token}")).text()
    assert "http://prov.example/u/p/nl-npo-1" in m3u and "/live/nl-npo-1.m3u8" not in m3u


async def test_viewer_schedule_list_edit_delete(full_app):
    client, stores, seed = full_app
    data = await seed()
    token, ch = data["viewer"]["token"], data["channels"]
    now = time.time()
    a = await stores["recordings"].create(data["viewer"]["id"], ch[0]["id"], "PSV - AZ", now + 3600, now + 7200, "UTC")
    b = await stores["recordings"].create(data["viewer"]["id"], ch[2]["id"], "Journaal", now + 9000, now + 9600, "UTC")
    items = (await (await client.get(f"/schedule/upcoming?token={token}")).json())["items"]
    assert [i["title"] for i in items] == ["PSV - AZ", "Journaal"] and items[0]["editable"]

    def local(ts):
        return time.strftime("%Y-%m-%dT%H:%M", time.gmtime(ts))
    # moving Journaal onto PSV - AZ is refused: one stream at a time
    r = await client.post(f"/schedule/{b['id']}/edit?token={token}", json={
        "title": "Journaal", "start_at": local(now + 3900), "end_at": local(now + 4500), "timezone": "UTC"})
    assert r.status == 422 and "Only one stream at a time" in (await r.json())["error"]
    r = await client.post(f"/schedule/{b['id']}/edit?token={token}", json={
        "title": "Journaal laat", "start_at": local(now + 10800), "end_at": local(now + 11400), "timezone": "UTC"})
    assert r.status == 200 and (await stores["recordings"].get(b["id"]))["title"] == "Journaal laat"
    assert (await client.post(f"/schedule/{a['id']}/delete?token=bad")).status == 403
    assert (await client.post(f"/schedule/{a['id']}/delete?token={token}")).status == 200
    assert await stores["recordings"].get(a["id"]) is None
    assert (await client.get(f"/schedule/{b['id']}/edit?token={token}")).status == 200


async def test_record_page_style_setting(full_app):
    client, stores, seed = full_app
    token = (await seed())["viewer"]["token"]
    classic = await (await client.get(f"/rec/{token}")).text()
    assert "Plan recording" in classic
    await stores["settings"].set("record_page_style", "soft")
    soft = await (await client.get(f"/rec/{token}")).text()
    assert "My Recordings" in soft and "Upcoming recordings" in soft


async def test_root_shows_the_website(full_app):
    client, stores, _ = full_app
    r = await client.get("/", headers={"User-Agent": MAC}, allow_redirects=False)
    assert r.status == 302 and r.headers["Location"] == "/setup"           # a fresh server: the first run
    await stores["admin_users"].create("a@x.com", "A", "secret", "owner")
    r = await client.get("/", headers={"User-Agent": MAC}, allow_redirects=False)
    assert r.status == 200 and "Your own TV server" in await r.text()        # the website
    r = await client.get("/login", allow_redirects=False)
    assert r.status == 302 and r.headers["Location"] == "/admin/dashboard"
    for path, kind in (("/setup.html", "text/html"), ("/style.css", "text/css"), ("/img/berrie-icon.svg", "image/svg+xml")):
        r = await client.get(path)
        assert r.status == 200 and r.headers["Content-Type"].startswith(kind), path
    assert (await client.get("/img/..%2F..%2Fapp%2Fmain.py")).status == 404
    assert (await client.get("/img/nothing.webp")).status == 404
    r = await client.get("/", headers={"User-Agent": "BerrieWorld-Monitor/0.1"})
    assert "Status: running" in await r.text()


async def test_expired_viewer_gets_an_empty_playlist(full_app):
    client, stores, seed = full_app
    v = (await seed())["viewer"]
    assert "#EXTINF" in await (await client.get(f"/playlist.m3u?token={v['token']}")).text()
    await stores["viewers"].update(v["id"], v["name"], "", v["allowed_channel_ids"], 1, time.time() - 60, False)
    assert await (await client.get(f"/playlist.m3u?token={v['token']}")).text() == "#EXTM3U\n"
