"""Films and recordings on the home server (srv01), from folders set on the website.

Runs inside the media service (app.media). The admin page of tv-proxy manages
the folders ("locations") through the JSON endpoints below; the apps get the
list through tv-proxy's App API (/films), which asks this service.

    GET    /<token>/library.json          everything, with its state
    GET    /<token>/locations             the folders
    POST   /<token>/locations             {"label", "path", "kind": "films"|"recordings"}
    DELETE /<token>/locations/<key>
    GET    /<token>/browse?path=/mnt      sub-folders, to choose one
    POST   /<token>/library/scan          look again now

What plays as it is: .mp4/.m4v/.mkv/.mov/.webm/.ts/.m2ts. What is converted once
(in the background, one at a time, at low priority) to an .mp4 with H.264 and
AAC in the cache folder: .avi/.mpg/.mpeg/.wmv/.vob/.flv, DVD images (.iso) and
DVD folders (VIDEO_TS). The originals are never changed.

Posters (films only): a poster in the film's folder (poster.jpg, folder.jpg,
cover.jpg, <name>.jpg), else TMDB (themoviedb.org) by title and year when a
TMDB key is set on the website (with the year, rating and a short description),
else a still from the film itself. Kept in <cache>/posters, fetched once.

Settings (environment):
    MEDIA_LOCATIONS     the folders, default /var/lib/tv-media/locations.json
    MEDIA_CACHE         converted films and probe data, default /var/lib/tv-media/cache
    MEDIA_BROWSE_ROOTS  where the folder picker may look, default /mnt,/media,/home
    MEDIA_CONVERT       0 = do not convert (default 1)
"""
from __future__ import annotations

import asyncio
import hashlib
import json
import logging
import os
import re
import time
from dataclasses import dataclass
from pathlib import Path

logger = logging.getLogger("tvproxy.library")

DIRECT = {".mp4": "mp4", ".m4v": "mp4", ".mkv": "mkv", ".mov": "mp4", ".webm": "webm", ".ts": "ts", ".m2ts": "ts"}
CONVERT = {".avi", ".mpg", ".mpeg", ".wmv", ".vob", ".flv", ".iso"}
KINDS = ("films", "recordings")
_REC_RE = re.compile(r"^(?P<date>\d{8})-(?P<time>\d{6})-(?P<title>.+?)(?:-(?P<id>\d+))?$")
_KEY_RE = re.compile(r"[^a-z0-9]+")


def item_id(location: str, rel: str) -> str:
    return hashlib.sha1(f"{location}\0{rel}".encode()).hexdigest()[:12]


def pretty_title(stem: str) -> str:
    """'The.Upside.2019.HDRip.XviD-EVO' -> 'The Upside (2019)'."""
    s = re.sub(r"[._]+", " ", stem).strip()
    m = re.search(r"\b(19\d\d|20\d\d)\b", s)
    if m and m.start() > 0:
        return f"{s[:m.start()].strip(' -([')} ({m.group(1)})"
    s = re.sub(r"\[[^\]]*\]|\([^)]*(1080p|720p|2160p|x26[45]|WEB|BluRay)[^)]*\)", "", s, flags=re.I)
    return re.sub(r"\s{2,}", " ", s).strip(" -") or stem


def recording_title(stem: str) -> tuple[str, float | None]:
    """'20261129-155000-Formule-1-Qatar-Grand-Prix-Race-105' -> ('Formule 1 Qatar Grand Prix Race', start)."""
    m = _REC_RE.match(stem)
    if not m:
        return pretty_title(stem), None
    title = m["title"].replace("---", " – ").replace("-", " ")
    try:
        start = time.mktime(time.strptime(m["date"] + m["time"], "%Y%m%d%H%M%S"))
    except ValueError:
        start = None
    return re.sub(r"\s{2,}", " ", title).strip(), start


@dataclass
class Location:
    key: str
    label: str
    path: str
    kind: str = "films"

    def as_dict(self) -> dict:
        return {"key": self.key, "label": self.label, "path": self.path, "kind": self.kind,
                "exists": Path(self.path).is_dir()}


class Locations:
    """The folders, kept in a JSON file (written atomically)."""

    def __init__(self, path: Path, reserved: set[str] = frozenset()):
        self.path, self.reserved = Path(path), set(reserved)

    def all(self) -> list[Location]:
        try:
            raw = json.loads(self.path.read_text())
        except (OSError, ValueError):
            return []
        return [Location(**{k: x[k] for k in ("key", "label", "path", "kind") if k in x}) for x in raw if isinstance(x, dict)]

    def _save(self, items: list[Location]) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps([{"key": i.key, "label": i.label, "path": i.path, "kind": i.kind} for i in items], indent=1))
        os.replace(tmp, self.path)

    def add(self, label: str, path: str, kind: str) -> Location:
        label, path = (label or "").strip(), os.path.normpath((path or "").strip())
        if kind not in KINDS:
            raise ValueError("kind must be films or recordings")
        if not path.startswith("/") or not Path(path).is_dir():
            raise ValueError(f"not a folder on the home server: {path}")
        items = self.all()
        if any(os.path.normpath(i.path) == path for i in items):
            raise ValueError("this folder is already a location")
        base = _KEY_RE.sub("-", (label or Path(path).name).lower()).strip("-")[:24] or "loc"
        key, n = base, 2
        while key in self.reserved or any(i.key == key for i in items):
            key, n = f"{base}-{n}", n + 1
        loc = Location(key, label or Path(path).name, path, kind)
        self._save(items + [loc])
        return loc

    def remove(self, key: str) -> bool:
        items = self.all()
        keep = [i for i in items if i.key != key]
        if len(keep) == len(items):
            return False
        self._save(keep)
        return True


def browse(path: str, roots: list[str]) -> dict:
    """Sub-folders of path, only inside the allowed roots."""
    real = os.path.realpath(path or "/")
    allowed = [os.path.realpath(r) for r in roots]
    if not any(real == r or real.startswith(r.rstrip("/") + "/") for r in allowed):
        return {"path": "", "parent": "", "folders": [{"name": r, "path": r} for r in allowed if os.path.isdir(r)]}
    try:
        names = sorted((e.name for e in os.scandir(real) if e.is_dir(follow_symlinks=False) and not e.name.startswith(".")),
                       key=str.lower)
    except OSError:
        names = []
    parent = os.path.dirname(real) if real not in allowed else ""
    return {"path": real, "parent": parent, "folders": [{"name": n, "path": os.path.join(real, n)} for n in names]}


@dataclass
class Item:
    id: str
    location: str
    kind: str
    title: str
    group: str
    rel: str                     # the original, relative to the location
    size: int
    mtime: float
    needs_convert: bool
    dvd: bool = False
    start: float | None = None
    serve: tuple[str, str] | None = None     # (source key, relative path) that plays
    state: str = "ready"
    progress: float = 0.0
    error: str = ""
    duration_s: float = 0.0
    container: str = ""
    dvd_title: int = 0           # a DVD split into its titles: which one (0 = the whole disc, not read yet)


def _group(label: str, rel_dir: Path) -> str:
    return label if str(rel_dir) in (".", "") else f"{label} / {rel_dir.as_posix()}"


def scan_location(loc: Location, min_bytes: int = 20 * 1024 * 1024) -> list[Item]:
    """Everything playable or convertible in one location.

    A film in its own folder ("Life of Brian (1979) 1080p/x.mkv") takes the
    folder's name and is grouped by the folder above it; a DVD folder
    ("Title/VIDEO_TS") is one item named after "Title"."""
    root = Path(loc.path)
    if not root.is_dir():
        return []
    out: list[Item] = []
    for dirpath, dirnames, filenames in os.walk(root, followlinks=False):
        here = Path(dirpath)
        vts = next((d for d in dirnames if d.upper() == "VIDEO_TS"), None)
        dirnames[:] = sorted(d for d in dirnames if not d.startswith(".") and d.upper() != "VIDEO_TS"
                             and d not in ("$RECYCLE.BIN", "System Volume Information", "lost+found"))
        rel_dir = here.relative_to(root)
        own_folder = str(rel_dir) != "."
        if vts:
            folder = here / vts
            try:
                size = sum(f.stat().st_size for f in folder.iterdir() if f.is_file())
                mtime = folder.stat().st_mtime
            except OSError:
                continue
            rel = folder.relative_to(root).as_posix()
            out.append(Item(item_id(loc.key, rel), loc.key, loc.kind, pretty_title(here.name if own_folder else root.name),
                            _group(loc.label, rel_dir.parent if own_folder else rel_dir), rel, size, mtime, True, dvd=True))
        videos = []
        for name in filenames:
            ext = Path(name).suffix.lower()
            if name.startswith(".") or (ext not in DIRECT and ext not in CONVERT):
                continue
            try:
                st = (here / name).stat()
            except OSError:
                continue
            if st.st_size >= min_bytes:
                videos.append((name, ext, st))
        alone = own_folder and len(videos) == 1 and loc.kind == "films"
        for name, ext, st in sorted(videos, key=lambda v: v[0].lower()):
            rel = (here / name).relative_to(root).as_posix()
            if loc.kind == "recordings":
                title, start = recording_title(Path(name).stem)
            else:
                title, start = pretty_title(here.name if alone else Path(name).stem), None
            group = _group(loc.label, rel_dir.parent if alone else rel_dir)
            out.append(Item(item_id(loc.key, rel), loc.key, loc.kind, title, group, rel, st.st_size, st.st_mtime,
                            ext in CONVERT, dvd=ext == ".iso", start=start, container=DIRECT.get(ext, "")))
    return out


MIN_TITLE = 60                   # DVD titles shorter than this are logos and intros
EPISODE_MIN = 15 * 60


def split_dvd(disc: Item, titles: dict[int, float]) -> list[Item]:
    """One DVD -> its titles as items: the film (the longest title) in the disc's
    group and its extras in "<group> / <disc> – extras"; a disc with several long
    titles (a series) -> "<disc> – episode N" in "<group> / <disc>". Titles under
    a minute and exact duplicates (another angle of the same film) are left out."""
    keep: dict[int, float] = {}
    for t in sorted(titles):
        d = titles[t]
        if d >= MIN_TITLE and all(abs(d - x) >= 1 for x in keep.values()):
            keep[t] = d
    if not keep:
        return []
    longest = max(keep.values())
    long = [t for t in keep if keep[t] >= max(EPISODE_MIN, longest * 0.5)]
    series = len(long) > 1
    out = []
    ep = ex = 0
    for t in sorted(keep):
        if t in long and not series:
            title, group = disc.title, disc.group
        elif t in long:
            ep += 1
            title, group = f"{disc.title} – episode {ep}", f"{disc.group} / {disc.title}"
        else:
            ex += 1
            title = f"{disc.title} – extra {ex}"
            group = f"{disc.group} / {disc.title}" if series else f"{disc.group} / {disc.title} – extras"
        out.append(Item(item_id(disc.location, f"{disc.rel}#title={t}"), disc.location, disc.kind, title, group, disc.rel,
                        disc.size, disc.mtime, True, dvd=True, duration_s=keep[t], dvd_title=t))
    return out


def main_title(titles: dict[int, float]) -> int:
    """The DVD title with the film: the longest one (menus are not titles; the
    others are trailers, extras, intros). 0 = let ffmpeg choose (title 1)."""
    return max(titles, key=lambda t: (titles[t], -t)) if titles else 0


def ffmpeg_args(src: Path, dst: Path, dvd: bool, title: int = 0) -> list[str]:
    """One conversion: H.264 (deinterlaced where needed) + AAC stereo, all audio tracks.
    Videos -> MP4 that starts at once; DVDs -> MKV, which also keeps the DVD subtitles
    (pictures, which MP4 cannot hold) in every language."""
    video = ["-vf", "bwdif=mode=send_frame:deint=interlaced,format=yuv420p",
             "-c:v", "libx264", "-preset", "veryfast", "-crf", "21", "-c:a", "aac", "-b:a", "192k", "-ac", "2"]
    head = ["ffmpeg", "-hide_banner", "-nostdin", "-loglevel", "error", "-y"]
    if dvd:
        inp = ["-f", "dvdvideo", "-preindex", "0", *(["-title", str(title)] if title else []), "-i", str(src)]
        return [*head, *inp, "-map", "0:v:0", "-map", "0:a?", "-map", "0:s?", "-dn", *video, "-c:s", "copy",
                "-progress", "pipe:1", "-f", "matroska", str(dst)]
    return [*head, "-i", str(src), "-map", "0:v:0", "-map", "0:a?", "-sn", "-dn", *video,
            "-movflags", "+faststart", "-progress", "pipe:1", "-f", "mp4", str(dst)]


POSTER_NAMES = ("poster", "folder", "cover", "movie")
POSTER_EXTS = (".jpg", ".jpeg", ".png", ".webp")
TMDB_API = "https://api.themoviedb.org/3"
TMDB_IMAGES = "https://image.tmdb.org/t/p/w342"


def poster_key(it: Item) -> str:
    """One poster per film (a DVD's titles share the disc's)."""
    return item_id(it.location, it.rel)


def local_poster(path: Path) -> Path | None:
    """A poster next to the film: poster.jpg / folder.jpg / cover.jpg / <film name>.jpg."""
    folder = path.parent
    names = [*POSTER_NAMES, path.stem, f"{path.stem}-poster"]
    try:
        files = {f.name.lower(): f for f in folder.iterdir() if f.is_file()}
    except OSError:
        return None
    for n in names:
        for ext in POSTER_EXTS:
            f = files.get(f"{n}{ext}".lower())
            if f and f.stat().st_size > 1000:
                return f
    return None


def search_terms(title: str) -> tuple[str, str]:
    """'Weird The Al Yankovic Story (2022)' -> ('Weird The Al Yankovic Story', '2022')."""
    m = re.match(r"^(.*?)\s*\((\d{4})\)\s*$", title)
    return (m.group(1), m.group(2)) if m else (re.sub(r"\s+–\s+(episode|extra)\s+\d+$", "", title), "")


def tmdb_headers(key: str) -> tuple[dict, dict]:
    """The read access token (eyJ...) as a Bearer header, the short API key as ?api_key=."""
    return ({"Authorization": f"Bearer {key}"}, {}) if key.startswith("eyJ") else ({}, {"api_key": key})


class Library:
    """Scans the locations, keeps probe data, converts what needs it."""

    def __init__(self, locations: Locations, cache: Path, convert: bool = True):
        self.locations, self.cache, self.convert = locations, Path(cache), convert
        self.items: dict[str, Item] = {}
        self.failed: dict[str, str] = self._load("failed.json")
        self.probe: dict[str, dict] = self._load("probe.json")
        self.meta: dict[str, dict] = self._load("posters.json")
        self.current: str | None = None
        self.wake = asyncio.Event()
        self.scanned_at = 0.0

    # -- small json files in the cache folder
    def _load(self, name: str) -> dict:
        try:
            return json.loads((self.cache / name).read_text())
        except (OSError, ValueError):
            return {}

    def _save(self, name: str, data: dict) -> None:
        self.cache.mkdir(parents=True, exist_ok=True)
        tmp = self.cache / (name + ".tmp")
        tmp.write_text(json.dumps(data))
        os.replace(tmp, self.cache / name)

    # -- settings set on the website (the TMDB key); never sent back out
    def settings(self) -> dict:
        return self._load("settings.json")

    def set_tmdb(self, key: str) -> None:
        data = self.settings()
        key = (key or "").strip()
        if key:
            data["tmdb"] = key
        else:
            data.pop("tmdb", None)
        self.cache.mkdir(parents=True, exist_ok=True)
        tmp = self.cache / "settings.json.tmp"
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w") as f:
            json.dump(data, f)
        os.replace(tmp, self.cache / "settings.json")
        # films that only got a still or nothing try TMDB again
        for m in self.meta.values():
            m.pop("tmdb_tried", None)
        self._save("posters.json", self.meta)
        self.wake.set()

    def poster_file(self, key: str) -> Path:
        return self.cache / "posters" / f"{key}.jpg"

    def converted(self, item: Item) -> Path:
        return self.cache / "converted" / f"{item.id}.{'mkv' if item.dvd else 'mp4'}"

    def source_root(self, key: str) -> Path | None:
        """For serving files: a location key, or 'converted'."""
        if key == "converted":
            return self.cache / "converted"
        loc = next((l for l in self.locations.all() if l.key == key), None)
        return Path(loc.path) if loc else None

    def scan(self) -> list[Item]:
        items: dict[str, Item] = {}
        for loc in self.locations.all():
            for it in scan_location(loc):
                titles = self._titles(it) if it.dvd else None
                for part in (split_dvd(it, titles) or [it]) if titles is not None else [it]:
                    items[part.id] = part
        for it in items.values():
            self._state(it)
        self.items, self.scanned_at = items, time.time()
        return list(items.values())

    def _titles(self, disc: Item) -> dict[int, float] | None:
        """A DVD's titles from the probe data (None: not read yet)."""
        p = self.probe.get(disc.id)
        if not p or p.get("mtime") != disc.mtime or not isinstance(p.get("titles"), dict):
            return None
        return {int(k): float(v) for k, v in p["titles"].items()}

    def _state(self, it: Item) -> None:
        if it.needs_convert:
            out = self.converted(it)
            if out.is_file():
                it.state, it.serve, it.container = "ready", ("converted", out.name), out.suffix[1:]
            elif it.id == self.current:
                it.state = "converting"
            elif it.id in self.failed:
                it.state, it.error = "failed", self.failed[it.id]
            else:
                it.state = "queued" if self.convert else "unsupported"
            if it.dvd and it.dvd_title:
                return                   # the length comes from the DVD's title list
        else:
            it.state, it.serve = "ready", (it.location, it.rel)
        p = self.probe.get(it.id)
        if p and p.get("mtime") == it.mtime:
            it.duration_s = p.get("duration", 0.0)

    def as_list(self) -> list[dict]:
        out = []
        for it in sorted(self.items.values(), key=lambda i: (i.kind, i.group.lower(), -(i.start or 0), i.title.lower())):
            self._state(it)
            d = {"id": it.id, "kind": it.kind, "title": it.title, "group": it.group, "location": it.location,
                 "original": it.rel, "size": it.size, "state": it.state, "progress": round(it.progress, 3),
                 "error": it.error, "duration_s": it.duration_s, "container": it.container, "start": it.start,
                 "dvd": it.dvd, "file": None, "poster": None}
            if it.kind == "films":
                key = poster_key(it)
                m = self.meta.get(key, {})
                if self.poster_file(key).is_file():
                    d["poster"] = f"posters/{key}.jpg"
                for k in ("overview", "year", "rating", "tmdb_title"):
                    if m.get(k):
                        d[k] = m[k]
            if it.serve:
                d["file"] = f"{it.serve[0]}/{it.serve[1]}"
            out.append(d)
        return out

    # -- background work
    async def dvd_titles(self, path: Path) -> dict[int, float]:
        """Title number -> length, for every title on a DVD (ISO or VIDEO_TS)."""
        titles: dict[int, float] = {}
        misses = 0
        for t in range(1, 100):
            d = await self._duration(path, True, t)
            if d > 0:
                titles[t], misses = d, 0
            else:
                misses += 1
                if misses >= 3 or (titles and misses >= 1 and t > max(titles) + 1):
                    break
        return titles

    async def _duration(self, path: Path, dvd: bool = False, title: int = 0) -> float:
        dvd_args = ["-f", "dvdvideo", *(["-title", str(title)] if title else [])] if dvd else []
        args = ["ffprobe", "-v", "error", *dvd_args, "-show_entries", "format=duration",
                "-of", "default=nw=1:nk=1", str(path)]
        try:
            p = await asyncio.create_subprocess_exec(*args, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL)
            out, _ = await asyncio.wait_for(p.communicate(), 120)
            return float(out.decode().strip() or 0)
        except Exception:
            return 0.0

    async def _probe_missing(self) -> None:
        changed = False
        for it in list(self.items.values()):
            p = self.probe.get(it.id)
            if p and p.get("mtime") == it.mtime:
                continue
            if it.dvd and not it.dvd_title:
                # a disc not read yet: its titles (then the next scan splits it)
                titles = await self.dvd_titles(Path(self.source_root(it.location) or "/") / it.rel)
                self.probe[it.id] = {"mtime": it.mtime, "titles": {str(k): v for k, v in titles.items()}}
                changed = True
                continue
            if it.dvd and not self.converted(it).is_file():
                continue
            if it.needs_convert and not self.converted(it).is_file():
                path, dvd = Path(self.source_root(it.location) or "/") / it.rel, it.dvd
            elif it.needs_convert:
                path, dvd = self.converted(it), False
            else:
                path, dvd = Path(self.source_root(it.location) or "/") / it.rel, False
            self.probe[it.id] = {"mtime": it.mtime, "duration": await self._duration(path, dvd)}
            changed = True
        if changed:
            self._save("probe.json", self.probe)

    async def _posters(self) -> None:
        """Find posters for films that have none yet (once each; TMDB again after a key is set)."""
        key_tmdb = self.settings().get("tmdb", "")
        done: set[str] = set()
        changed = False
        for it in list(self.items.values()):
            if it.kind != "films":
                continue
            key = poster_key(it)
            if key in done:
                continue
            done.add(key)
            m = self.meta.setdefault(key, {})
            have = self.poster_file(key).is_file()
            if have and m.get("source") in ("folder", "tmdb"):
                continue
            if have and m.get("source") == "frame" and (not key_tmdb or m.get("tmdb_tried")):
                continue
            src = Path(self.source_root(it.location) or "/") / it.rel
            try:
                if (local := await asyncio.to_thread(local_poster, src)) is not None:
                    await asyncio.to_thread(self._store_poster, key, local.read_bytes())
                    m.update(source="folder")
                elif key_tmdb and not m.get("tmdb_tried") and await self._tmdb(it, key, key_tmdb, m):
                    m.update(source="tmdb")
                elif not have and await self._frame(it, key):
                    m.update(source="frame")
            except Exception:
                logger.exception("poster for %s failed", it.title)
            changed = True
        if changed:
            self._save("posters.json", self.meta)

    def _store_poster(self, key: str, data: bytes) -> None:
        out = self.poster_file(key)
        out.parent.mkdir(parents=True, exist_ok=True)
        tmp = out.with_suffix(".tmp")
        tmp.write_bytes(data)
        os.replace(tmp, out)

    async def _tmdb(self, it: Item, key: str, token: str, meta: dict) -> bool:
        """Look the film up on TMDB (title + year) and keep its poster and details."""
        import aiohttp
        meta["tmdb_tried"] = True
        query, year = search_terms(it.title)
        headers, auth = tmdb_headers(token)
        async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=20)) as s:
            hit = None
            for kind, ykey in (("movie", "year"), ("tv", "first_air_date_year")):
                params = {"query": query, "include_adult": "false", **auth, **({ykey: year} if year else {})}
                async with s.get(f"{TMDB_API}/search/{kind}", params=params, headers=headers) as r:
                    if r.status == 401:
                        logger.warning("TMDB refused the key (401)")
                        meta.pop("tmdb_tried", None)
                        return False
                    if r.status != 200:
                        return False
                    results = [x for x in (await r.json()).get("results", []) if x.get("poster_path")]
                if results:
                    hit = results[0]
                    break
            if not hit:
                return False
            async with s.get(TMDB_IMAGES + hit["poster_path"]) as r:
                if r.status != 200:
                    return False
                data = await r.read()
        await asyncio.to_thread(self._store_poster, key, data)
        date = hit.get("release_date") or hit.get("first_air_date") or ""
        meta.update(tmdb_id=hit.get("id"), tmdb_title=hit.get("title") or hit.get("name") or "",
                    overview=(hit.get("overview") or "")[:600], year=date[:4],
                    rating=round(float(hit.get("vote_average") or 0), 1) or None)
        return True

    async def _frame(self, it: Item, key: str) -> bool:
        """A still from 10 % into the film (from the converted copy when there is one)."""
        if it.needs_convert and not self.converted(it).is_file():
            return False                 # not playable yet: after the conversion
        path = self.converted(it) if it.needs_convert else Path(self.source_root(it.location) or "/") / it.rel
        at = max(5.0, (it.duration_s or 600) * 0.1)
        out = self.poster_file(key)
        out.parent.mkdir(parents=True, exist_ok=True)
        tmp = out.with_suffix(".frame.jpg")
        p = await asyncio.create_subprocess_exec(
            "nice", "-n", "15", "ffmpeg", "-hide_banner", "-nostdin", "-loglevel", "error", "-y", "-ss", f"{at:.0f}",
            "-i", str(path), "-frames:v", "1", "-vf", "scale=342:-2", "-q:v", "4", str(tmp),
            stdout=asyncio.subprocess.DEVNULL, stderr=asyncio.subprocess.DEVNULL)
        try:
            await asyncio.wait_for(p.wait(), 120)
        except asyncio.TimeoutError:
            p.kill()
            return False
        if p.returncode == 0 and tmp.is_file() and tmp.stat().st_size > 0:
            os.replace(tmp, out)
            return True
        tmp.unlink(missing_ok=True)
        return False

    async def _convert_one(self, it: Item) -> None:
        src = Path(self.source_root(it.location) or "/") / it.rel
        out = self.converted(it)
        out.parent.mkdir(parents=True, exist_ok=True)
        part = out.with_suffix(".part" + out.suffix)
        title = it.dvd_title
        if it.dvd:
            total = it.duration_s
            logger.info("dvd %s: title %s (%.0f min)", it.title, title, total / 60)
        else:
            total = self.probe.get(it.id, {}).get("duration") or await self._duration(src)
        self.current, it.progress, it.state = it.id, 0.0, "converting"
        logger.info("convert start %s (%s)", it.title, it.rel)
        proc = await asyncio.create_subprocess_exec("nice", "-n", "15", *ffmpeg_args(src, part, it.dvd, title),
                                                    stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
        err_task = asyncio.create_task(proc.stderr.read())
        try:
            async for line in proc.stdout:
                k, _, v = line.decode(errors="replace").strip().partition("=")
                if k == "out_time_us" and total and v.isdigit():
                    it.progress = min(0.999, int(v) / 1e6 / total)
            rc = await proc.wait()
        except asyncio.CancelledError:
            proc.kill()
            await proc.wait()
            part.unlink(missing_ok=True)
            raise
        finally:
            self.current = None
        err = (await err_task).decode(errors="replace").strip()[-400:]
        if rc == 0 and part.is_file() and part.stat().st_size > 0:
            os.replace(part, out)
            self.failed.pop(it.id, None)
            self.probe[it.id] = {"mtime": it.mtime, "duration": await self._duration(out)}
            self._save("probe.json", self.probe)
            logger.info("convert done %s", it.title)
        else:
            part.unlink(missing_ok=True)
            self.failed[it.id] = err or f"ffmpeg exited with {rc}"
            logger.warning("convert failed %s: %s", it.title, self.failed[it.id])
        self._save("failed.json", self.failed)
        self._state(it)

    async def run(self) -> None:
        """Scan every 10 minutes (or when woken), probe, then convert the queue one by one."""
        while True:
            self.wake.clear()            # before the work: a change made during it wakes the next round
            try:
                await asyncio.to_thread(self.scan)
                await self._probe_missing()
                if any(i.dvd and not i.dvd_title for i in self.items.values()):
                    await asyncio.to_thread(self.scan)          # DVDs just read: split into their titles
                await self._posters()
                while self.convert:
                    todo = next((i for i in self.items.values()
                                 if i.needs_convert and not self.converted(i).is_file() and i.id not in self.failed
                                 and not (i.dvd and not i.dvd_title and self._titles(i) is None)), None)
                    if not todo:
                        break
                    await self._convert_one(todo)
                    await self._posters()                     # a still from the newly converted film
            except asyncio.CancelledError:
                raise
            except Exception:
                logger.exception("library run failed")
            try:
                await asyncio.wait_for(self.wake.wait(), 600)
            except asyncio.TimeoutError:
                pass

    def retry(self, item: str) -> None:
        self.failed.pop(item, None)
        self._save("failed.json", self.failed)
        self.wake.set()
