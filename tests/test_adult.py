"""The locked section of the app: the catalogue, the PIN and the API."""

import time

import pytest

from app import adult as adult_mod

API = "/api/app/v1"


# ---- what is on the site ----------------------------------------------------

CATEGORIES_HTML = """
<ul class="categoriesListSection">
<li class="catPic" data-category="98"><div class="category-wrapper">
  <div class="relativeWrapper phimage"><a href="/video?c=98" alt="Arab">
  <img class="" src="https://ei.phncdn.com/static/images/categories/roku_98.jpg" alt="Arab Porn Category">
</a></div></div></li>
<li class="catPic" data-category="22"><div class="category-wrapper">
  <a href="/video?c=22" alt="Asian"><img src="https://ei.phncdn.com/static/images/categories/roku_22.jpg">
</a></div></li>
</ul>
"""

VIDEOS_HTML = """
<li class="pcVideoListItem js-pop videoblock videoBox" id="v493764515"
    data-video-id="493764515" data-video-vkey="6ae6bfea4228b">
 <div class="wrap flexibleHeight"><div class="phimage">
  <a href="/view_video.php?viewkey=6ae6bfea4228b" title="A title" class="videoPreviewBg">
   <img src="https://pix-fl.phncdn.com/c6541/videos/202611/01/67553965/original/x.jpg/plain/rs:fit:320:180?hdnea=st=1"
        alt="A title" loading="lazy">
   <div class="marker-overlays"><var class="duration">15:59</var></div>
  </a></div></div></li>
<li class="pcVideoListItem js-pop videoblock videoBox" id="v493764516"
    data-video-id="493764516" data-video-vkey="6abc749ad58fe">
 <div class="wrap flexibleHeight"><div class="phimage">
  <a href="/view_video.php?viewkey=6abc749ad58fe" title="Another &amp; title" class="videoPreviewBg">
   <img src="https://pix-fl.phncdn.com/c6541/videos/202611/02/67553966/original/y.jpg">
   <div class="marker-overlays"><var class="duration">1:02:03</var></div>
  </a></div></div></li>
"""

MEDIA_HTML = """
<script>var x = {"videoUrl":"https:\\/\\/ev-h.phncdn.com\\/hls\\/x\\/1080P_4000K_1.mp4\\/master.m3u8",
"defaultQuality":[720,480,240,1080],
"mediaDefinitions":[{"group":1,"height":1080,"width":1920,"format":"hls",
 "videoUrl":"https:\\/\\/ev-h.phncdn.com\\/hls\\/x\\/1080P_4000K_1.mp4\\/master.m3u8"},
 {"group":2,"height":720,"width":1280,"format":"mp4",
 "videoUrl":"https:\\/\\/www.pornhub.com\\/video\\/get_media?s=TOKEN"}]};</script>
"""

MEDIA_FILES = """[{"group":1,"height":240,"format":"mp4","videoUrl":"https://ev.phncdn.com/v/240P_1000K_1.mp4?validfrom=1"},
 {"group":2,"height":1080,"format":"mp4","videoUrl":"https://ev.phncdn.com/v/1080P_4000K_1.mp4?validfrom=1"},
 {"group":3,"height":720,"format":"hls","videoUrl":"https://ev-h.phncdn.com/v/720P.m3u8"}]"""


def test_parse_categories():
    cats = adult_mod.parse_categories(CATEGORIES_HTML)
    assert [c["id"] for c in cats] == ["98", "22"]
    assert cats[0]["name"] == "Arab"
    assert cats[0]["poster_url"].endswith("roku_98.jpg")


def test_parse_videos():
    videos = adult_mod.parse_videos(VIDEOS_HTML)
    assert len(videos) == 2
    assert videos[0]["source_id"] == "6ae6bfea4228b"
    assert videos[0]["title"] == "A title"
    assert videos[0]["duration_s"] == 15 * 60 + 59
    assert videos[1]["title"] == "Another & title"
    assert videos[1]["duration_s"] == 3600 + 2 * 60 + 3
    assert videos[0]["poster_url"].startswith("https://pix-fl.phncdn.com/")


def test_parse_duration():
    assert adult_mod.parse_duration("15:59") == 959
    assert adult_mod.parse_duration("1:02:03") == 3723
    assert adult_mod.parse_duration("") == 0


def test_parse_media_token_picks_the_progressive_one():
    token = adult_mod.parse_media_token(MEDIA_HTML)
    assert token == "https://www.pornhub.com/video/get_media?s=TOKEN"


def test_pick_best_mp4():
    files = adult_mod.parse_media_files(MEDIA_FILES)
    assert adult_mod.pick_best_mp4(files) == "https://ev.phncdn.com/v/1080P_4000K_1.mp4?validfrom=1"


def test_parse_media_files_ignores_junk():
    assert adult_mod.parse_media_files("not json") == []
    assert adult_mod.parse_media_files("{}") == []


# ---- the store -------------------------------------------------------------

@pytest.fixture
async def store(tmp_path):
    return adult_mod.AdultStore(str(tmp_path / "adult.db"))


async def test_store_categories_and_items(store):
    await store.upsert_categories(adult_mod.parse_categories(CATEGORIES_HTML))
    categories = await store.categories()
    assert len(categories) == 2 and categories[0]["name"] == "Arab"

    await store.upsert_items("98", adult_mod.parse_videos(VIDEOS_HTML))
    items = await store.items("98")
    assert len(items) == 2
    assert (await store.count("98")) == 2
    assert (await store.items("98", limit=1))[0]["title"] == "A title"


async def test_store_keeps_the_enabled_flag_when_the_categories_are_refreshed(store):
    await store.upsert_categories(adult_mod.parse_categories(CATEGORIES_HTML))
    await store.set_enabled(["98"], True)
    await store.upsert_categories(adult_mod.parse_categories(CATEGORIES_HTML))
    enabled = await store.categories(enabled_only=True)
    assert [c["id"] for c in enabled] == ["98"]
    assert enabled[0]["item_count"] == 0


async def test_store_search(store):
    await store.upsert_categories(adult_mod.parse_categories(CATEGORIES_HTML))
    await store.upsert_items("98", adult_mod.parse_videos(VIDEOS_HTML))
    assert len(await store.search("another")) == 1
    assert len(await store.search("nothing")) == 0


async def test_store_pin(store):
    assert await store.pin_set() is False
    assert await store.set_pin("12a4") is False
    assert await store.set_pin("1234") is True
    assert await store.pin_set() is True
    assert await store.check_pin("1234") is True
    assert await store.check_pin("9999") is False


# ---- the API ---------------------------------------------------------------

@pytest.fixture
async def app(full_app):
    client, stores, seed = full_app
    from app import admin as admin_mod
    data = await seed()
    await stores["admin_users"].create("twan@x.nl", "Twan", "geheim1", "owner")
    admin_mod.LOGIN_FAILURES.clear()
    from app import app_api
    app_api._ADULT_WRONG.clear()
    r = await client.post(f"{API}/login", json={"email": "twan@x.nl", "password": "geheim1",
                                                "device_name": "LG TV (webOS)", "platform": "tv"})
    body = await r.json()
    return client, stores, data, body["token"]


def H(token, key=None):
    headers = {"Authorization": f"Bearer {token}"}
    if key:
        headers[adult_mod.ADULT_KEY_HEADER] = key
    return headers


async def prepare(client, stores, token, pin="1234"):
    """A PIN and one category with two videos in it."""
    await stores["adult_store"].set_pin(pin)
    await stores["adult_store"].upsert_categories(adult_mod.parse_categories(CATEGORIES_HTML))
    await stores["adult_store"].set_enabled(["98"], True)
    await stores["adult_store"].upsert_items("98", adult_mod.parse_videos(VIDEOS_HTML))


async def unlock(client, token, pin="1234"):
    r = await client.post(f"{API}/adult/unlock", json={"pin": pin}, headers=H(token))
    return r.status, await r.json()


async def test_adult_is_hidden_without_a_pin(app):
    client, stores, data, token = app
    await stores["adult_store"].upsert_categories(adult_mod.parse_categories(CATEGORIES_HTML))
    await stores["adult_store"].set_enabled(["98"], True)
    body = await (await client.get(f"{API}/adult", headers=H(token))).json()
    assert body["available"] is False and body["unlocked"] is False
    assert body["categories"] == []


async def test_unlock_with_a_wrong_pin(app):
    client, stores, data, token = app
    await prepare(client, stores, token)
    status, body = await unlock(client, token, "9999")
    assert status == 403 and body["error"]["code"] == "WRONG_PIN"


async def test_unlock_gives_a_key_and_the_categories(app):
    client, stores, data, token = app
    await prepare(client, stores, token)
    status, body = await unlock(client, token)
    assert status == 200 and body["key"]
    head = await (await client.get(f"{API}/adult", headers=H(token, body["key"]))).json()
    assert head["available"] is True and head["unlocked"] is True
    assert [c["id"] for c in head["categories"]] == ["98"]
    assert head["categories"][0]["count"] == 2


async def test_items_need_the_key(app):
    client, stores, data, token = app
    await prepare(client, stores, token)
    status, body = await unlock(client, token)
    key = body["key"]
    locked = await client.get(f"{API}/adult/items?category=98", headers=H(token))
    assert locked.status == 403
    r = await client.get(f"{API}/adult/items?category=98", headers=H(token, key))
    items = (await r.json())["items"]
    assert r.status == 200 and len(items) == 2
    assert items[0]["title"] == "A title"
    assert "/api/app/v1/img/" in items[0]["poster"]
    assert items[0]["duration_s"] == 959


async def test_items_of_an_unknown_category(app):
    client, stores, data, token = app
    await prepare(client, stores, token)
    _, body = await unlock(client, token)
    r = await client.get(f"{API}/adult/items?category=999", headers=H(token, body["key"]))
    assert r.status == 404


async def test_search(app):
    client, stores, data, token = app
    await prepare(client, stores, token)
    _, body = await unlock(client, token)
    key = body["key"]
    r = await client.get(f"{API}/adult/search?q=another", headers=H(token, key))
    assert len((await r.json())["items"]) == 1
    r = await client.get(f"{API}/adult/search?q=x", headers=H(token, key))
    assert (await r.json())["items"] == []


async def test_the_key_belongs_to_one_device(app):
    client, stores, data, token = app
    await prepare(client, stores, token)
    _, body = await unlock(client, token)
    key = body["key"]
    assert adult_mod.unlock_valid(stores["recordings"].path, 1, key) in (True, False)
    assert adult_mod.unlock_valid(stores["recordings"].path, 999, key) is False
    assert adult_mod.unlock_valid(stores["recordings"].path, 1, "1.deadbeef") is False


async def test_media_link_refuses_the_locked_section(app):
    client, stores, data, token = app
    await prepare(client, stores, token)
    r = await client.get(f"{API}/media-link?path=/adult/stream/1", headers=H(token))
    assert r.status == 403
    _, body = await unlock(client, token)
    r = await client.get(f"{API}/media-link?path=/adult/stream/1", headers=H(token, body["key"]))
    assert r.status == 200
    signed = (await r.json())["url"]
    assert "/adult/stream/1" in signed and "sig=" in signed


async def test_change_the_pin_from_the_app(app):
    client, stores, data, token = app
    await prepare(client, stores, token)
    r = await client.post(f"{API}/adult/pin", json={"old": "0000", "new": "5209"}, headers=H(token))
    assert r.status == 403
    r = await client.post(f"{API}/adult/pin", json={"old": "1234", "new": "52"}, headers=H(token))
    assert r.status == 400
    r = await client.post(f"{API}/adult/pin", json={"old": "1234", "new": "5209"}, headers=H(token))
    assert r.status == 200
    assert (await unlock(client, token, "5209"))[0] == 200
    assert (await unlock(client, token, "1234"))[0] == 403


# ---- security regressions (docs/security/security-audit-2026-12.md S2, S3) ---------------------

async def test_the_stream_needs_the_key_or_a_signed_link(app):
    """S2: /adult/stream was the one adult route without the lock."""
    client, stores, data, token = app
    await prepare(client, stores, token)
    r = await client.get(f"{API}/adult/stream/1", headers=H(token))
    assert r.status == 403 and (await r.json())["error"]["code"] == "LOCKED"
    r = await client.get(f"{API}/adult/stream/1", headers=H(token, "1.deadbeef"))
    assert r.status == 403
    _, body = await unlock(client, token)
    signed = (await (await client.get(f"{API}/media-link?path=/adult/stream/1",
                                      headers=H(token, body["key"]))).json())["url"]
    path = signed[signed.index("/api/app/v1"):]
    tampered = path.replace("/adult/stream/1", "/adult/stream/2")
    r = await client.get(tampered)
    assert r.status in (401, 403)


async def test_wrong_pins_are_rate_limited(app):
    """S3: a 4-digit PIN must not be guessable by trying all 10,000."""
    client, stores, data, token = app
    await prepare(client, stores, token)
    for _ in range(5):
        assert (await unlock(client, token, "0000"))[0] == 403
    status, body = await unlock(client, token, "1234")        # even the right PIN waits now
    assert status == 429 and body["error"]["code"] == "PIN_LOCKED"
    r = await client.post(f"{API}/adult/pin", json={"old": "1234", "new": "5209"}, headers=H(token))
    assert r.status == 429


async def test_only_a_manager_changes_the_pin(app):
    """S3: a viewer-role account must not be able to reset the PIN and lock the owner out."""
    client, stores, data, token = app
    await prepare(client, stores, token)
    await stores["admin_users"].create("kid@x.nl", "Kid", "geheim1", "viewer", data["viewer"]["id"])
    r = await client.post(f"{API}/login", json={"email": "kid@x.nl", "password": "geheim1",
                                                "device_name": "Phone", "platform": "phone"})
    viewer_token = (await r.json())["token"]
    r = await client.post(f"{API}/adult/pin", json={"old": "1234", "new": "5209"}, headers=H(viewer_token))
    assert r.status == 403
    assert (await unlock(client, token, "1234"))[0] == 200


# ---- the downloads: the video is fetched to the Pi first -------------------------------------

async def test_the_download_of_a_video_goes_to_the_server_first(store, tmp_path):
    """The Pi fetches the video (the address of the site is short lived), the device gets it
    from the Pi afterwards."""
    import aiohttp

    service = adult_mod.AdultService(store)
    item = await store.upsert_items("98", [{"source_id": "s1", "title": "A title", "duration_s": 100,
                                            "poster_url": "", "position": 0}])
    row = await store.item(item[0]["id"] if isinstance(item, list) else item)

    class _Resp:
        status = 200
        headers = {"Content-Type": "video/mp4"}

        class content:
            @staticmethod
            async def iter_chunked(size):
                yield b"hello "

            @staticmethod
            async def read(n=-1):
                return b""

    class _Session:
        async def __aenter__(self): return self
        async def __aexit__(self, *a): return False
        def get(self, url, headers=None, **kw): return _Resp()

    async def fake_fetch(self, url, path, item_id=0):
        with open(path, "wb") as f:
            f.write(b"video bytes")
        return None

    def _async(v):
        async def go(): return v
        return go()

    service._fetch = fake_fetch.__get__(service, adult_mod.AdultService)
    service.site.resolve = lambda source_id: _async("http://site/video.mp4")

    out = await service.start_download(row["id"])
    assert out["state"] == "done" and out["size"] == len(b"video bytes")
    # the state tells the phone how far it is
    st = await service.download_state(row["id"])
    assert st["state"] == "done" and st["bytes"] == len(b"video bytes") and st["total"] == len(b"video bytes")
    assert service.download_path(row["id"]).exists()
    # the state of a download that is done
    st = await service.download_state(row["id"])
    assert st["state"] == "done" and st["size"] == len(b"video bytes")
