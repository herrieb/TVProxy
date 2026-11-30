"""Films and recordings from folders set on the website (app/library.py, served by app.media)."""
import asyncio
import shutil
import subprocess

import pytest
from aiohttp.test_utils import TestClient, TestServer

from app import library as lib
from app.media import Config, Source, create_app, parse_networks

TOKEN = "s3cret-token"
MB = 1024 * 1024
needs_ffmpeg = pytest.mark.skipif(not shutil.which("ffmpeg"), reason="ffmpeg not installed")


def big(path, size=21 * MB):
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "wb") as f:
        f.truncate(size)


def test_titles():
    assert lib.pretty_title("The.Upside.2019.HDRip.XviD.AC3-EVO") == "The Upside (2019)"
    assert lib.pretty_title("Weird.The.Al.Yankovic.Story.2022.1080p.WEB-DL") == "Weird The Al Yankovic Story (2022)"
    assert lib.pretty_title("Life of Brian (1979) 1080p") == "Life of Brian (1979)"
    title, start = lib.recording_title("20261108-153500-Eredivisie-SC-Cambuur---PSV-110")
    assert title == "Eredivisie SC Cambuur – PSV" and start


def test_scan_films_dvds_and_what_needs_converting(tmp_path):
    root = tmp_path / "films"
    big(root / "Hidden.Figures.2016.1080p" / "Hidden.Figures.2016.1080p.mp4")     # own folder: folder name
    big(root / "The.Upside.2019.XviD.avi")                                         # loose AVI: convert
    big(root / "Kids" / "Cars.2006.mkv")
    big(root / "Kids" / "Up.2009.mkv")                                             # two in one folder: grouped by it
    big(root / "Brazil (1985)" / "VIDEO_TS" / "VTS_01_1.VOB")                      # DVD folder
    (root / "Brazil (1985)" / "VIDEO_TS" / "VIDEO_TS.IFO").write_bytes(b"x")
    big(root / "Amelie.2001.iso")                                                  # DVD image
    big(root / "small.mp4", 1000)                                                  # too small: left out
    big(root / ".hidden" / "x.mp4")
    items = {i.title: i for i in lib.scan_location(lib.Location("films", "Films", str(root)))}
    assert set(items) == {"Hidden Figures (2016)", "The Upside (2019)", "Cars (2006)", "Up (2009)",
                          "Brazil (1985)", "Amelie (2001)"}
    assert not items["Hidden Figures (2016)"].needs_convert and items["Hidden Figures (2016)"].group == "Films"
    assert items["The Upside (2019)"].needs_convert
    assert items["Cars (2006)"].group == "Films / Kids"
    assert items["Brazil (1985)"].dvd and items["Brazil (1985)"].rel == "Brazil (1985)/VIDEO_TS"
    assert items["Amelie (2001)"].dvd and items["Amelie (2001)"].needs_convert
    assert len({i.id for i in items.values()}) == 6


def test_locations_are_checked_and_kept(tmp_path):
    (tmp_path / "f").mkdir()
    locs = lib.Locations(tmp_path / "cfg" / "locations.json", reserved={"thuis", "converted"})
    a = locs.add("Films", str(tmp_path / "f"), "films")
    assert a.key == "films" and locs.all()[0].path == str(tmp_path / "f")
    with pytest.raises(ValueError):
        locs.add("Again", str(tmp_path / "f"), "films")                # same folder twice
    with pytest.raises(ValueError):
        locs.add("Nope", str(tmp_path / "missing"), "films")
    with pytest.raises(ValueError):
        locs.add("X", str(tmp_path), "music")
    (tmp_path / "g").mkdir()
    assert locs.add("thuis", str(tmp_path / "g"), "recordings").key == "thuis-2"   # not a reserved key
    assert locs.remove("films") and not locs.remove("films")
    assert [l.key for l in lib.Locations(tmp_path / "cfg" / "locations.json").all()] == ["thuis-2"]


def test_the_folder_picker_stays_inside_its_roots(tmp_path):
    (tmp_path / "mnt" / "data" / "films").mkdir(parents=True)
    roots = [str(tmp_path / "mnt")]
    top = lib.browse(str(tmp_path / "mnt"), roots)
    assert [f["name"] for f in top["folders"]] == ["data"] and top["parent"] == ""
    inner = lib.browse(str(tmp_path / "mnt" / "data"), roots)
    assert inner["parent"] == str(tmp_path / "mnt") and inner["folders"][0]["name"] == "films"
    outside = lib.browse("/etc", roots)
    assert outside["path"] == "" and [f["path"] for f in outside["folders"]] == roots
    assert lib.browse(str(tmp_path / "mnt" / ".." / ".."), roots)["path"] == ""


def make_avi(path, seconds=2):
    path.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"testsrc=size=320x240:rate=25:duration={seconds}",
                    "-f", "lavfi", "-i", f"sine=duration={seconds}", "-c:v", "mpeg4", "-c:a", "libmp3lame", str(path)], check=True)


@needs_ffmpeg
async def test_an_avi_is_converted_once_to_mp4(tmp_path):
    films = tmp_path / "films"
    make_avi(films / "Clip.2020.avi")
    locs = lib.Locations(tmp_path / "locations.json")
    locs.add("Films", str(films), "films")
    library = lib.Library(locs, tmp_path / "cache")
    for it in await asyncio.to_thread(library.scan):
        pass
    library.items = {i.id: i for i in lib.scan_location(locs.all()[0], min_bytes=1)}
    item = next(iter(library.items.values()))
    assert item.needs_convert and library.as_list()[0]["state"] == "queued"
    await library._convert_one(item)
    out = library.as_list()[0]
    assert out["state"] == "ready" and out["container"] == "mp4" and out["file"] == f"converted/{item.id}.mp4"
    assert 1.5 < out["duration_s"] < 3
    probe = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_name", "-of", "csv=p=0",
                            str(tmp_path / "cache" / "converted" / f"{item.id}.mp4")], capture_output=True, text=True).stdout.split()
    assert probe == ["h264", "aac"]
    assert (films / "Clip.2020.avi").is_file()                                   # the original stays


@needs_ffmpeg
async def test_a_broken_file_fails_with_the_reason_and_can_be_retried(tmp_path):
    films = tmp_path / "films"
    big(films / "Broken.avi", 2000)
    locs = lib.Locations(tmp_path / "locations.json")
    locs.add("Films", str(films), "films")
    library = lib.Library(locs, tmp_path / "cache")
    library.items = {i.id: i for i in lib.scan_location(locs.all()[0], min_bytes=1)}
    item = next(iter(library.items.values()))
    await library._convert_one(item)
    out = library.as_list()[0]
    assert out["state"] == "failed" and out["error"]
    assert not list((tmp_path / "cache" / "converted").glob("*.part*"))
    library.retry(item.id)
    assert library.as_list()[0]["state"] == "queued"


async def test_locations_and_the_library_over_http(tmp_path):
    films = tmp_path / "mnt" / "films"
    big(films / "Hidden.Figures.2016.mp4")
    big(films / "Old.avi")
    cfg = Config(token=TOKEN, sources=(Source("thuis", "Opnames", tmp_path / "rec"),),
                 networks=parse_networks("127.0.0.0/8,::1/128"), locations_file=str(tmp_path / "locations.json"),
                 cache_dir=str(tmp_path / "cache"), browse_roots=(str(tmp_path / "mnt"),), convert=False)
    client = TestClient(TestServer(create_app(cfg)))
    await client.start_server()
    try:
        assert (await client.get("/wrong/locations")).status == 403
        r = await client.get(f"/{TOKEN}/browse", params={"path": str(tmp_path / "mnt")})
        assert [f["name"] for f in (await r.json())["folders"]] == ["films"]
        r = await client.post(f"/{TOKEN}/locations", json={"label": "Films", "path": str(films), "kind": "films"})
        assert r.status == 201
        assert (await client.post(f"/{TOKEN}/locations", json={"label": "x", "path": "/nope"})).status == 400
        app = client.server.app
        await asyncio.to_thread(app["library"].scan)
        data = await (await client.get(f"/{TOKEN}/library.json")).json()
        by = {i["title"]: i for i in data["items"]}
        assert by["Hidden Figures (2016)"]["state"] == "ready"
        assert by["Hidden Figures (2016)"]["file"] == "films/Hidden.Figures.2016.mp4"
        assert by["Old"]["state"] == "unsupported"                               # converting is off here
        r = await client.get(f"/{TOKEN}/files/films/Hidden.Figures.2016.mp4", headers={"Range": "bytes=0-99"})
        assert r.status == 206 and len(await r.read()) == 100
        assert (await client.get(f"/{TOKEN}/files/films/%2E%2E/locations.json")).status in (403, 404)
        assert (await client.delete(f"/{TOKEN}/locations/films")).status == 200
        assert (await client.get(f"/{TOKEN}/files/films/Hidden.Figures.2016.mp4")).status == 404
    finally:
        await client.close()


def test_a_dvd_converts_its_longest_title_the_film_not_the_trailers():
    titles = {1: 95.0, 2: 6120.0, 3: 180.0, 4: 6120.0}          # intro, film, trailer, same film (other angle)
    assert lib.main_title(titles) == 2
    assert lib.main_title({}) == 0
    args = lib.ffmpeg_args(lib.Path("/films/Brazil/VIDEO_TS"), lib.Path("/c/x.mkv"), True, 2)
    assert args[args.index("-f") + 1] == "dvdvideo" and args[args.index("-title") + 1] == "2"
    assert "0:s?" in args and args[args.index("-c:s") + 1] == "copy"          # DVD subtitles kept
    assert args[-3:-1] == ["-f", "matroska"]
    avi = lib.ffmpeg_args(lib.Path("/a.avi"), lib.Path("/c/x.mp4"), False)
    assert "-title" not in avi and avi[-3:-1] == ["-f", "mp4"] and "-sn" in avi


async def test_dvd_titles_are_read_one_by_one_until_there_are_no_more(tmp_path):
    library = lib.Library(lib.Locations(tmp_path / "l.json"), tmp_path / "cache")
    lengths = {1: 30.0, 2: 6000.0, 3: 120.0}

    async def fake(path, dvd=False, title=0):
        return lengths.get(title, 0.0)
    library._duration = fake
    assert await library.dvd_titles(tmp_path) == lengths


def disc():
    return lib.Item("d" * 12, "films", "films", "Brazil (1985)", "Films", "Brazil (1985)/VIDEO_TS", 7_000_000_000, 1.0,
                    True, dvd=True)


def test_a_film_dvd_gives_the_film_and_its_extras():
    titles = {1: 12.0, 2: 8520.0, 3: 8520.0, 4: 180.0, 5: 1500.0}       # logo, film, film (angle 2), trailer, making-of
    items = lib.split_dvd(disc(), titles)
    assert [(i.title, i.group, i.dvd_title) for i in items] == [
        ("Brazil (1985)", "Films", 2),
        ("Brazil (1985) – extra 1", "Films / Brazil (1985) – extras", 4),
        ("Brazil (1985) – extra 2", "Films / Brazil (1985) – extras", 5)]
    assert items[0].duration_s == 8520 and len({i.id for i in items}) == 3


def test_a_series_dvd_gives_every_episode():
    titles = {1: 2640.0, 2: 2700.0, 3: 2580.0, 4: 2655.0, 5: 300.0}
    items = lib.split_dvd(lib.Item("s" * 12, "films", "films", "Fawlty Towers", "Series", "FT/VIDEO_TS", 1, 1.0, True, dvd=True),
                          titles)
    assert [i.title for i in items] == ["Fawlty Towers – episode 1", "Fawlty Towers – episode 2", "Fawlty Towers – episode 3",
                                        "Fawlty Towers – episode 4", "Fawlty Towers – extra 1"]
    assert {i.group for i in items} == {"Series / Fawlty Towers"}


async def test_a_dvd_is_read_then_split_and_each_title_converts_to_its_own_mkv(tmp_path, monkeypatch):
    films = tmp_path / "films"
    big(films / "Brazil (1985)" / "VIDEO_TS" / "VTS_01_1.VOB")
    locs = lib.Locations(tmp_path / "l.json")
    locs.add("Films", str(films), "films")
    library = lib.Library(locs, tmp_path / "cache")
    lengths = {1: 10.0, 2: 6000.0, 3: 400.0}

    async def fake_duration(path, dvd=False, title=0):
        return lengths.get(title, 0.0)
    ran = []

    async def fake_exec(*args, **kw):
        ran.append(args)
        out = lib.Path(args[-1]); out.write_bytes(b"x")

        class P:
            returncode = 0
            stdout = _lines([b"out_time_us=3000000000\n"])
            stderr = _reader()

            async def wait(self):
                return 0
        return P()
    library._duration = fake_duration
    monkeypatch.setattr(lib.asyncio, "create_subprocess_exec", fake_exec)
    library.scan()
    assert [i.title for i in library.items.values()] == ["Brazil (1985)"]          # not read yet: one item
    await library._probe_missing()
    library.scan()
    by = {i.title: i for i in library.items.values()}
    assert set(by) == {"Brazil (1985)", "Brazil (1985) – extra 1"}
    film = by["Brazil (1985)"]
    assert film.dvd_title == 2 and library.as_list()[0]["duration_s"] == 6000
    await library._convert_one(film)
    args = ran[-1]
    assert args[args.index("-title") + 1] == "2" and args[-1].endswith(".part.mkv")
    out = {d["title"]: d for d in library.as_list()}["Brazil (1985)"]
    assert out["state"] == "ready" and out["container"] == "mkv" and out["file"] == f"converted/{film.id}.mkv"


class _lines:
    def __init__(self, items):
        self.items = list(items)

    def __aiter__(self):
        return self

    async def __anext__(self):
        if not self.items:
            raise StopAsyncIteration
        return self.items.pop(0)


class _reader:
    async def read(self):
        return b""


def test_poster_helpers(tmp_path):
    film = tmp_path / "Hidden.Figures.2016" / "Hidden.Figures.2016.mp4"
    big(film, 100)
    assert lib.local_poster(film) is None
    (film.parent / "Folder.JPG").write_bytes(b"x" * 2000)
    assert lib.local_poster(film).name == "Folder.JPG"
    dvd = tmp_path / "Brazil (1985)" / "VIDEO_TS"
    dvd.mkdir(parents=True)
    (dvd.parent / "cover.jpg").write_bytes(b"x" * 2000)
    assert lib.local_poster(dvd).name == "cover.jpg"
    assert lib.search_terms("Weird The Al Yankovic Story (2022)") == ("Weird The Al Yankovic Story", "2022")
    assert lib.search_terms("Fawlty Towers – episode 3") == ("Fawlty Towers", "")
    assert lib.tmdb_headers("eyJabc") == ({"Authorization": "Bearer eyJabc"}, {})
    assert lib.tmdb_headers("0123abc") == ({}, {"api_key": "0123abc"})


async def test_posters_from_the_folder_then_tmdb_then_a_still(tmp_path, monkeypatch):
    films = tmp_path / "films"
    big(films / "Hidden.Figures.2016" / "Hidden.Figures.2016.mp4")
    (films / "Hidden.Figures.2016" / "poster.jpg").write_bytes(b"P" * 2000)
    big(films / "Weird.2022.mp4")
    big(films / "Unknown.Thing.mp4")
    locs = lib.Locations(tmp_path / "l.json")
    locs.add("Films", str(films), "films")
    library = lib.Library(locs, tmp_path / "cache")
    library.scan()
    looked_up = []

    async def fake_tmdb(it, key, token, meta):
        looked_up.append(it.title)
        meta["tmdb_tried"] = True
        if it.title.startswith("Weird"):
            library._store_poster(key, b"T" * 2000)
            meta.update(year="2022", rating=7.0, overview="A film.")
            return True
        return False

    async def fake_frame(it, key):
        library._store_poster(key, b"F" * 2000)
        return True
    monkeypatch.setattr(library, "_tmdb", fake_tmdb)
    monkeypatch.setattr(library, "_frame", fake_frame)
    await library._posters()                                    # no key yet: folder poster, stills
    by = {d["title"]: d for d in library.as_list()}
    assert by["Hidden Figures (2016)"]["poster"] and library.meta[lib.poster_key(library.items[by["Hidden Figures (2016)"]["id"]])]["source"] == "folder"
    assert by["Weird (2022)"]["poster"] and looked_up == []
    library.set_tmdb("eyJtoken")                                 # key set: stills try TMDB once
    assert library.settings()["tmdb"] == "eyJtoken"
    assert oct((tmp_path / "cache" / "settings.json").stat().st_mode)[-3:] == "600"
    await library._posters()
    assert sorted(looked_up) == ["Unknown Thing", "Weird (2022)"]
    by = {d["title"]: d for d in library.as_list()}
    assert by["Weird (2022)"]["year"] == "2022" and by["Weird (2022)"]["overview"] == "A film."
    await library._posters()                                    # not again
    assert len(looked_up) == 2
