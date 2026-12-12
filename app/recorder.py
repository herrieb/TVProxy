"""Background recorder and verified OneDrive uploader."""

from __future__ import annotations

import asyncio
import base64
import json
import logging
import os
import re
import shutil
import sqlite3
import subprocess
import time
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urljoin

import aiohttp


DISK_RESERVE = int(os.environ.get("TVPROXY_RECORDING_RESERVE_BYTES", str(10 * 1024 ** 3)))
RECORDING_DIR = Path(os.environ.get("TVPROXY_RECORDING_DIR", "/var/lib/tv-proxy/recordings"))
RCLONE_REMOTE = os.environ.get("TVPROXY_ONEDRIVE_REMOTE", "")
INTERNAL_URL = os.environ.get("TVPROXY_INTERNAL_URL", "http://127.0.0.1:8081")
LIBRARY_UPLOAD_URL = os.environ.get("TVPROXY_LIBRARY_UPLOAD_URL", "").rstrip("/")
LIBRARY_UPLOAD_TOKEN = os.environ.get("TVPROXY_LIBRARY_UPLOAD_TOKEN", "")
LIBRARY_UPLOAD_CHUNK_BYTES = int(os.environ.get("TVPROXY_LIBRARY_UPLOAD_CHUNK_BYTES", str(16 * 1024 * 1024)))
logger = logging.getLogger("tvproxy.recorder")


def storage_status() -> dict:
    from .timeshift import disk_bytes
    usage = shutil.disk_usage(RECORDING_DIR if RECORDING_DIR.exists() else "/")
    paused = disk_bytes()           # pause-live-TV files live inside the reserve: free for recordings' sums
    return {"path": str(RECORDING_DIR), "total_bytes": usage.total,
            "used_bytes": usage.used, "free_bytes": usage.free,
            "reserve_bytes": DISK_RESERVE, "timeshift_bytes": paused,
            "recording_space_available": max(0, usage.free + paused - DISK_RESERVE)}


STALL_TIMEOUT = 20      # seconds without data before ffmpeg gives up on the stream
SHORT_ATTEMPT = 60      # an ffmpeg run shorter than this (with time left) is a failure
FAILOVER_AFTER = 3      # this many failures in a row -> next quality of the channel
INDEX_INTERVAL = 10     # seconds between (time, bytes written) samples, see app/markers.py
_QUALITY = re.compile(r"\b(fhd|uhd|hd|sd|4k|hevc|h\.?265|p50|p60|50fps|60fps|raw)\b", re.I)
_NOTE = re.compile(r"\(.*?\)|\[.*?\]")      # "(Only During Games)", "[Live During Events Only]", "( Ziggo )"


def _base_name(name: str) -> str:
    """'NL: ESPN 1 FHD' -> 'nl: espn 1' (the channel without its quality); 'TR: Bein Sports 1 FHD P50'
    and 'TR: Bein Sports 1 HEVC' -> 'tr: bein sports 1' too."""
    return re.sub(r"\s+", " ", _QUALITY.sub(" ", _NOTE.sub(" ", name))).strip().casefold()


def _quality_rank(name: str) -> int:
    """Lower is better: the highest first, 4K/UHD > FHD > HD > plain (also HEVC) > SD.
    (A 4K stream that does not run is skipped: the recorder and the apps go on to the next.)"""
    n = name.upper()
    if re.search(r"\b(4K|UHD)\b", n):
        return 0
    if "FHD" in n:
        return 1
    if re.search(r"\bSD\b", n):
        return 4
    if re.search(r"\bHD\b", n):
        return 2
    return 3


def channel_variants(channel: dict, channels: list[dict], allowed_ids: list[int]) -> list[dict]:
    """The channel itself first, then the same channel in other qualities that
    the viewer may watch, best quality first."""
    base = _base_name(channel["display_name"])
    allowed = set(allowed_ids)
    others = [c for c in channels
              if c["id"] != channel["id"] and c.get("enabled", 1)
              and (not allowed or c["id"] in allowed)
              and _base_name(c["display_name"]) == base]
    return [channel] + sorted(others, key=lambda c: (_quality_rank(c["display_name"]), c["id"]))


def _live_url(channel: dict, viewer: dict, recording_id: int | None = None) -> str:
    # rec=<id>: tv-proxy knows this is the recorder, so it may take a provider stream slot from a viewer
    rec = f"&rec={recording_id}" if recording_id else ""
    return f"{INTERNAL_URL.rstrip('/')}/live/{channel['slug']}.m3u8?token={viewer['token']}{rec}"


_PART = re.compile(r"\.part(\d+)\.ts$")


def _parts(local_path: Path) -> list[tuple[int, Path]]:
    """The part files ffmpeg wrote for a recording (<name>.part<N>.ts), in order, empty ones left out."""
    out = []
    for p in local_path.parent.glob(local_path.stem + ".part*.ts"):
        m = _PART.search(p.name)
        if m and p.stat().st_size:
            out.append((int(m.group(1)), p))
    return sorted(out)


def _save_index(path: Path, index: list) -> None:
    """The (time, bytes) samples, kept on disk so a restart does not lose them."""
    try:
        tmp = path.with_suffix(".tmp")
        tmp.write_text(json.dumps(index))
        tmp.replace(path)
    except OSError:
        pass


def _safe_name(value: str) -> str:
    value = re.sub(r"[^A-Za-z0-9._-]+", "-", value).strip("-")
    return value[:100] or "recording"


def _radio_station(radio_mod, db_path: str, radio_id: int) -> dict | None:
    """The radio station [radio_id] from the database (the radio stations live in the same file)."""
    if not db_path:
        return None
    db = sqlite3.connect(db_path, timeout=10)
    try:
        db.row_factory = sqlite3.Row
        return radio_mod.get(db, radio_id)
    finally:
        db.close()


def _media_seconds(path: Path) -> float:
    """The length of a recorded part (the time its own timestamps show)."""
    try:
        out = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration",
                              "-of", "csv=p=0", str(path)],
                             capture_output=True, timeout=30)
        return float((out.stdout or b"").decode().strip() or 0)
    except (OSError, ValueError, subprocess.SubprocessError):
        return 0.0


class RecorderWorker:
    def __init__(self, stores: dict):
        self.stores = stores
        self.tasks: dict[int, asyncio.Task] = {}
        self.streaming: set[int] = set()    # recordings that hold the provider stream now
        self.radio_streaming: set[int] = set()   # radio recordings (their own stream, not the provider's)
        self.radio_stations: dict[int, int] = {}   # radio station id -> recording id
        self.waiting: set[int] = set()
        self.stopped = False

    async def run(self) -> None:
        RECORDING_DIR.mkdir(parents=True, exist_ok=True)
        # A restart killed the old ffmpeg, but its part files are on disk: a recording still running goes on
        # (a few seconds missing), one whose end passed gets its parts joined.
        theirs = self._theirs()
        for row in await self.stores["recordings"].list_all():
            if row.get("channel_id") in theirs:
                continue
            if row["status"] == "recording":
                parts = _parts(Path(row["local_path"])) if row.get("local_path") else []
                if row["end_at"] > time.time() or parts:
                    logger.warning("recording-resume id=%s parts=%d", row["id"], len(parts))
                    if row.get("radio_id"):
                        self.radio_stations[row["radio_id"]] = row["id"]
                        self.radio_streaming.add(row["id"])
                    else:
                        self.streaming.add(row["id"])
                    self.tasks[row["id"]] = asyncio.create_task(self._record(row, resume=True))
                else:
                    await self.stores["recordings"].update(
                        row["id"], status="failed", error="recorder restarted before completion"
                    )
            elif row["status"] == "uploading" and row.get("local_path") and LIBRARY_UPLOAD_URL and LIBRARY_UPLOAD_TOKEN:
                self.tasks[row["id"]] = asyncio.create_task(self._upload_existing(row))
            elif row["status"] == "uploading":
                await self.stores["recordings"].update(row["id"], status="failed", error="recorder restarted before upload completion")
        while not self.stopped:
            await self._cancel_requested()
            await self._start_due()
            self.tasks = {rid: task for rid, task in self.tasks.items() if not task.done()}
            await asyncio.sleep(5)

    async def _start_due(self) -> None:
        """Start due recordings, as many TV channels at a time as the provider gives streams.

        The provider allows N streams (stream_slots.py, normally 1): one ffmpeg too many
        would knock a running one off and the two would keep fighting. A recording that is due while
        another one runs waits and records whatever is left once the stream is
        free; if nothing is left it is marked failed.

        A radio recording is different: the station has its own stream, so it
        runs next to a TV recording (one radio station at a time)."""
        store = self.stores["recordings"]
        now = time.time()
        await self._clear_stuck()
        theirs = self._theirs()
        for row in await store.due(now):
            rid = row["id"]
            if row.get("channel_id") in theirs:
                continue
            if rid in self.tasks:
                continue
            if row["end_at"] <= now:
                self.waiting.discard(rid)
                await store.update(rid, status="failed",
                                   error="not recorded: the stream was in use by another recording")
                continue
            radio_id = row.get("radio_id") or 0
            if radio_id:
                # the station's own stream: it does not fight the provider's
                if radio_id in self.radio_stations:
                    if rid not in self.waiting:
                        self.waiting.add(rid)
                        logger.warning("recording-waiting id=%s: the station is already being recorded", rid)
                        await store.update(rid, error="waiting: the station is already being recorded")
                    continue
                self.waiting.discard(rid)
                self.radio_stations[radio_id] = rid
                self.radio_streaming.add(rid)
                self.tasks[rid] = asyncio.create_task(self._record(row))
                continue
            if len(self.streaming) >= self._capacity():
                if rid not in self.waiting:
                    self.waiting.add(rid)
                    logger.warning("recording-waiting id=%s: stream in use by recording %s",
                                   rid, ",".join(map(str, sorted(self.streaming))))
                    await store.update(rid, error="waiting: the stream is in use by another recording")
                continue
            self.waiting.discard(rid)
            self.streaming.add(rid)             # claimed before the task even runs
            self.tasks[rid] = asyncio.create_task(self._record(row))

    def _theirs(self) -> set[int]:
        """The partner server's channels (app/partner.py): their recordings are made there, never here."""
        path = getattr(self.stores.get("recordings"), "path", None)
        if not isinstance(path, str) or not path:
            return set()
        from .partner import channel_ids_path
        return channel_ids_path(path)

    def _capacity(self) -> int:
        """How many provider streams the recordings may use at once (the connection's slots)."""
        path = getattr(self.stores.get("recordings"), "path", None)
        if not isinstance(path, str) or not path:
            return 1
        from .stream_slots import db_capacity
        return db_capacity(path)

    def _write_markers(self, recording_id: int, path: Path, index: list) -> None:
        """Kick-off / 2nd half / start jump points for the TV (best effort)."""
        try:
            from . import markers
            db_path = getattr(self.stores["recordings"], "path", None)
            if not db_path or not index:
                return
            db = sqlite3.connect(db_path, timeout=10)
            try:
                moments = markers.moments_for(db, recording_id)
                marks = markers.write(path, moments, index)
                if marks:
                    markers.save_db(db, recording_id, marks, index)
            finally:
                db.close()
            if marks:
                logger.warning("recording-markers id=%s %s", recording_id,
                               ", ".join(f"{m['label']} @ byte {m['byte']}" for m in marks))
        except Exception:
            logger.exception("recording-markers id=%s failed", recording_id)

    async def _cancel_requested(self) -> None:
        """Stop recordings the admin page cancelled; delete their files and rows."""
        store = self.stores["recordings"]
        theirs = self._theirs()
        for row in await store.list_all():
            if row["status"] != "cancelling" or row.get("channel_id") in theirs:
                continue
            task = self.tasks.pop(row["id"], None)
            if task and not task.done():
                task.cancel()            # _record's finally kills ffmpeg
                await asyncio.gather(task, return_exceptions=True)
            path = Path(row["local_path"]) if row.get("local_path") else None
            if path and path.parent.resolve() == RECORDING_DIR.resolve():
                for leftover in [path, *path.parent.glob(f"{path.stem}.part*.ts")]:
                    leftover.unlink(missing_ok=True)
            await store.delete(row["id"])
            logger.info("recording-cancelled id=%s title=%s", row["id"], row.get("title", ""))

    async def stop(self) -> None:
        self.stopped = True
        for task in self.tasks.values():
            task.cancel()
        if self.tasks:
            await asyncio.gather(*self.tasks.values(), return_exceptions=True)

    async def _clear_stuck(self) -> None:
        """Recordings that say they are recording but are not: they would keep the channel away
        from the TV for ever."""
        store = self.stores["recordings"]
        now = time.time()
        theirs = self._theirs()
        for row in await store.by_status("recording"):
            rid = row["id"]
            if row.get("channel_id") in theirs:
                continue
            if rid in self.streaming or rid in self.tasks:
                continue
            if (row.get("start_at") or 0) > now - 120:
                continue                     # it is just starting
            if row.get("end_at") and row["end_at"] > now + 60:
                continue                     # the sports overrun; it is still running
            logger.warning("recording-stuck id=%s: nothing is recording it any more", rid)
            await store.update(rid, status="failed",
                               error="the recording stopped unexpectedly (the server was restarted)")
            self.waiting.discard(rid)

    async def _record(self, row: dict, resume: bool = False) -> None:
        try:
            await (self._record_inner(row, resume=True) if resume else self._record_inner(row))
        finally:
            self.streaming.discard(row["id"])
            self.radio_streaming.discard(row["id"])
            radio_id = row.get("radio_id") or 0
            if radio_id and self.radio_stations.get(radio_id) == row["id"]:
                self.radio_stations.pop(radio_id, None)

    async def _stopped(self, store, recording_id: int) -> bool:
        """True when the end time of the recording has passed: the user stopped it."""
        row = await store.get(recording_id)
        if not row:
            return False                    # no row (yet): the recording goes on
        end = row.get("end_at") or 0
        return end <= time.time()

    async def _record_inner(self, row: dict, resume: bool = False) -> None:
        store = self.stores["recordings"]
        recording_id = row["id"]
        viewer = await self.stores["viewers"].get(row["viewer_id"])
        radio_id = row.get("radio_id") or 0
        station = None
        if radio_id:
            # a radio station: the stream is the station's own url (no channel, no quality variants)
            from . import radio as radio_mod
            station = await asyncio.to_thread(_radio_station, radio_mod, getattr(store, "path", None), radio_id)
            channel = {"display_name": (station or {}).get("name") or "Radio"}
        else:
            channel = await self.stores["channels"].get(row["channel_id"])
        if not viewer or not channel or viewer.get("disabled"):
            await store.update(recording_id, status="failed", error="viewer or channel unavailable")
            return
        if radio_id and not station:
            await store.update(recording_id, status="failed", error="the radio station is gone")
            return
        if storage_status()["free_bytes"] <= DISK_RESERVE:
            await store.update(recording_id, status="disk_rejected", error="10 GB disk reserve would be breached")
            return
        deadline = row["end_at"]
        stamp = datetime.fromtimestamp(row["start_at"], timezone.utc).strftime("%Y%m%d-%H%M%S")
        filename = f"{stamp}-{_safe_name(row['title'] or channel['display_name'])}-{recording_id}.ts"
        local_path = RECORDING_DIR / filename
        if resume and row.get("local_path"):
            local_path = Path(row["local_path"])
        else:
            await store.update(recording_id, status="recording", local_path=str(local_path), error="")
        # Same channel in other qualities (FHD/HD/plain/SD...): used when the
        # current one keeps dropping. The requested channel is always first.
        if radio_id:
            variants = [channel]
            url = station["stream_url"]
        else:
            variants = channel_variants(channel, await self.stores["channels"].list_all(),
                                        viewer.get("allowed_channel_ids") or [])
            url = _live_url(variants[0], viewer, recording_id)
        current = 0
        short_failures = 0
        switch_notes: list[str] = []
        chunks = []
        index: list[list[float]] = []       # [unix time, bytes written so far]
        written = 0                          # bytes in the chunks before the current one
        last_error = ""
        attempt = 0
        media_offset = 0.0                   # the seconds already in the parts (their own clock)
        index_file = local_path.with_suffix(".index.json")
        if resume:                           # after a restart: the parts so far, and the index kept next to them
            for n, part in _parts(local_path):
                chunks.append(part)
                written += part.stat().st_size
                media_offset += _media_seconds(part)
                attempt = n + 1
            try:
                index = json.loads(index_file.read_text())
            except (OSError, ValueError):
                index = []
            note = f"{time.strftime('%H:%M')} the recorder restarted: a few seconds are missing"
            switch_notes.append(note)
            if time.time() < deadline:
                await store.update(recording_id, error=note)
        while time.time() < deadline:
            if storage_status()["free_bytes"] <= DISK_RESERVE:
                await store.update(recording_id, status="disk_rejected", error="10 GB disk reserve reached")
                return
            remaining = max(1, int(deadline - time.time()))
            chunk = local_path.with_suffix(f".part{attempt}.ts")
            attempt += 1
            started = time.monotonic()
            # Every part starts its clock at 0, so the parts are put back on the timeline with
            # an offset: without it the recording's own timestamps (and so its length) are
            # wrong when ffmpeg had to be started again.
            args = ["ffmpeg", "-hide_banner", "-loglevel", "warning", "-y",
                    "-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "5",
                    # a stream that stalls without closing counts as a failure after 20 s
                    "-rw_timeout", str(STALL_TIMEOUT * 1_000_000),
                    "-i", url, "-map", "0", "-c", "copy", "-t", str(remaining),
                    "-f", "mpegts"]
            if media_offset > 0:
                args += ["-output_ts_offset", f"{media_offset:.3f}"]
            args.append(str(chunk))
            process = await asyncio.create_subprocess_exec(
                *args,
                stdout=asyncio.subprocess.DEVNULL, stderr=asyncio.subprocess.PIPE,
            )
            stderr_task = asyncio.create_task(process.stderr.read())
            try:
                wait_task = asyncio.ensure_future(process.wait())
                while not wait_task.done():
                    await asyncio.wait({wait_task}, timeout=INDEX_INTERVAL)
                    size = chunk.stat().st_size if chunk.exists() else 0
                    if size:
                        index.append([round(time.time(), 1), written + size])
                        _save_index(index_file, index)
                    # The user stopped the recording (the app sets the end time): stop now
                    # and keep what was recorded.
                    if await self._stopped(store, recording_id):
                        logger.warning("recording-stop id=%s: the user stopped it", recording_id)
                        deadline = time.time()
                        if process.returncode is None:
                            process.kill()
                            await process.wait()
                        break
                stderr = (await stderr_task).decode("utf-8", "replace")[-500:]
                if chunk.exists() and chunk.stat().st_size:
                    chunks.append(chunk)
                    written += chunk.stat().st_size
                    media_offset += _media_seconds(chunk)
                last_error = stderr or f"ffmpeg exited with code {process.returncode}"
                if time.time() < deadline:
                    logger.warning("recording-retry id=%s attempt=%s returncode=%s remaining=%ss stderr=%s", recording_id, attempt, process.returncode, remaining, last_error)
                    # Failover: the channel keeps dropping within a minute ->
                    # try the same channel in another quality.
                    short_failures = short_failures + 1 if time.monotonic() - started < SHORT_ATTEMPT else 0
                    if short_failures >= FAILOVER_AFTER and len(variants) > 1:
                        old = variants[current]
                        current = (current + 1) % len(variants)
                        short_failures = 0
                        url = _live_url(variants[current], viewer, recording_id)
                        note = (f"{time.strftime('%H:%M')} switched from {old['display_name']} "
                                f"to {variants[current]['display_name']}")
                        switch_notes.append(note)
                        logger.warning("recording-failover id=%s %s", recording_id, note)
                        await store.update(recording_id, error="; ".join(switch_notes))
                    await asyncio.sleep(5)
            finally:
                if process.returncode is None:
                    process.kill()
                    await process.wait()
                if not stderr_task.done():
                    stderr_task.cancel()
                    await asyncio.gather(stderr_task, return_exceptions=True)
        self.streaming.discard(recording_id)     # the stream is free; joining/upload follow
        if radio_id:
            self.radio_streaming.discard(recording_id)
            if self.radio_stations.get(radio_id) == recording_id:
                self.radio_stations.pop(radio_id, None)
        if not chunks:
            await store.update(recording_id, status="failed", error=last_error or "ffmpeg produced no recording")
            return
        # the recording is done: the stream is free, so the TV may watch again while the parts are
        # joined (it used to say "this channel is recording" for minutes after the end)
        await store.update(recording_id, status="processing")
        with open(local_path, "wb") as output:
            for chunk in chunks:
                with open(chunk, "rb") as part:
                    shutil.copyfileobj(part, output)
                chunk.unlink(missing_ok=True)
        index_file.unlink(missing_ok=True)
        if radio_id:
            # a radio station: the recording is named after the song that was playing
            try:
                from . import radio as radio_mod
                song = await radio_mod.now_playing(station["stream_url"])
                if song:
                    await store.update(recording_id, title=radio_mod.recording_title(channel["display_name"], song)[:200])
            except Exception:
                pass
        await asyncio.to_thread(self._write_markers, recording_id, local_path, index)
        if LIBRARY_UPLOAD_URL and LIBRARY_UPLOAD_TOKEN:
            await store.update(recording_id, status="uploading")
            await self._upload_with_retries(row | {"local_path": str(local_path), "remote_path": row.get("remote_path", "")}, local_path)
            await store.update(recording_id, status="completed",
                               error="; ".join(["Uploaded to IPTV library", *switch_notes]))
            return
        if not RCLONE_REMOTE:
            # Local-only mode: keep the verified file available for web playback/download.
            await store.update(recording_id, status="completed",
                               error="; ".join(["Stored locally; OneDrive is not configured", *switch_notes]))
            return
        await store.update(recording_id, status="uploading")
        remote = f"{RCLONE_REMOTE.rstrip('/')}/{datetime.now().year}/{datetime.now().month:02d}/{filename}"
        copy = await self._command("rclone", "copyto", str(local_path), remote, "--retries", "3", "--low-level-retries", "10")
        if copy.returncode != 0:
            await store.update(recording_id, status="upload_failed", error=copy.stderr[-500:])
            return
        verify = await self._command("rclone", "check", str(local_path), remote, "--one-way")
        if verify.returncode != 0:
            await store.update(recording_id, status="upload_failed", error="upload verification failed")
            return
        local_path.unlink(missing_ok=True)
        await store.update(recording_id, status="completed", remote_path=remote, local_path="")

    async def _upload_existing(self, row: dict) -> None:
        path = Path(row["local_path"])
        if not path.is_file():
            await self.stores["recordings"].update(row["id"], status="failed", error="local file missing for library upload")
            return
        try:
            await self._upload_with_retries(row, path)
            await self.stores["recordings"].update(row["id"], status="completed", error="Uploaded to IPTV library")
        except asyncio.CancelledError:
            raise

    async def _upload_with_retries(self, row: dict, path: Path) -> None:
        delay = 10
        while True:
            try:
                await self._upload_resumable(row, path)
                return
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                logger.warning("library-upload-retry id=%s error=%s retry_in=%ss", row["id"], exc, delay)
                await asyncio.sleep(delay)
                delay = min(delay * 2, 300)

    async def _upload_resumable(self, row: dict, path: Path) -> None:
        headers = {"Authorization": f"Bearer {LIBRARY_UPLOAD_TOKEN}", "Tus-Resumable": "1.0.0"}
        timeout = aiohttp.ClientTimeout(total=600, connect=30)
        async with aiohttp.ClientSession(timeout=timeout) as client:
            location = row.get("remote_path") or ""
            if location:
                async with client.head(location, headers=headers) as response:
                    if response.status == 404:
                        location = ""
                    elif response.status != 200:
                        raise RuntimeError(f"resume HEAD returned HTTP {response.status}")
            if not location:
                metadata = ", ".join(f"{key} {base64.b64encode(value.encode()).decode()}" for key, value in {
                    "filename": path.name, "filetype": "video/mp2t", "destination": "iptv",
                }.items())
                create_headers = {**headers, "Upload-Length": str(path.stat().st_size), "Upload-Mime-Type": "video/mp2t", "Upload-Metadata": metadata}
                async with client.post(LIBRARY_UPLOAD_URL, headers=create_headers) as response:
                    if response.status != 201:
                        raise RuntimeError(f"upload create returned HTTP {response.status}: {(await response.text())[-200:]}")
                    location = urljoin(LIBRARY_UPLOAD_URL + "/", response.headers["Location"])
                    row["remote_path"] = location
                    await self.stores["recordings"].update(row["id"], remote_path=location)
            async with client.head(location, headers=headers) as response:
                if response.status != 200:
                    raise RuntimeError(f"upload offset returned HTTP {response.status}")
                offset = int(response.headers.get("Upload-Offset", "0"))
            with path.open("rb") as source:
                source.seek(offset)
                while offset < path.stat().st_size:
                    chunk = source.read(LIBRARY_UPLOAD_CHUNK_BYTES)
                    if not chunk:
                        raise RuntimeError("local file ended before upload completed")
                    patch_headers = {**headers, "Upload-Offset": str(offset), "Content-Type": "application/offset+octet-stream"}
                    async with client.patch(location, data=chunk, headers=patch_headers) as response:
                        if response.status == 409:
                            raise RuntimeError("upload offset conflict")
                        if response.status != 204:
                            raise RuntimeError(f"upload chunk returned HTTP {response.status}")
                        offset = int(response.headers.get("Upload-Offset", str(offset + len(chunk))))
            async with client.post(f"{location}/finalize", headers=headers) as response:
                if response.status != 200:
                    raise RuntimeError(f"upload finalize returned HTTP {response.status}: {(await response.text())[-200:]}")

    async def _command(self, *args):
        process = await asyncio.create_subprocess_exec(*args, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
        stdout, stderr = await process.communicate()
        return type("Result", (), {"returncode": process.returncode, "stdout": stdout.decode("utf-8", "replace"), "stderr": stderr.decode("utf-8", "replace")})()


async def _main() -> None:
    from .stores import ChannelStore, ConnectionStore, RecordingStore, ViewerStore
    db_path = os.environ.get("TVPROXY_DB_PATH", "/var/lib/tv-proxy/mappings.db")
    stores = {"recordings": RecordingStore(db_path), "viewers": ViewerStore(db_path),
              "channels": ChannelStore(db_path), "connections": ConnectionStore(db_path)}
    for store in stores.values():
        store.init_schema()
    worker = RecorderWorker(stores)
    try:
        await worker.run()
    finally:
        await worker.stop()


if __name__ == "__main__":
    asyncio.run(_main())
