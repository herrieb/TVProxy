"""ffmpeg/ffprobe under the service's MemoryDenyWriteExecute=yes.

On the Pi (Ubuntu armhf) libx264 is marked as needing an executable stack (PT_GNU_STACK with PF_X),
although its code does not use one. With MemoryDenyWriteExecute the loader then refuses it, so every
ffmpeg/ffprobe the server starts (Google Cast, ears-only) dies at once. Instead of switching that
protection off, tv-proxy keeps private copies of such libraries with the flag cleared, in LIB_DIR, and
starts ffmpeg/ffprobe with LD_LIBRARY_PATH pointing there. The copies are made again when the system
library changes (an update)."""
from __future__ import annotations

import logging
import os
import re
import shutil
import struct
import subprocess
from pathlib import Path

logger = logging.getLogger("tvproxy.media_libs")

PT_GNU_STACK = 0x6474E551
PF_X = 1


def lib_dir() -> Path:
    return Path(os.environ.get("TVPROXY_MEDIA_LIBS") or "/var/lib/tv-proxy/lib")


def _stack_header(f) -> tuple[int, str] | None:
    """(file offset of the PT_GNU_STACK flags field, struct endianness) or None."""
    f.seek(0)
    h = f.read(64)
    if h[:4] != b"\x7fELF":
        return None
    e = "<" if h[5] == 1 else ">"
    if h[4] == 2:
        phoff, = struct.unpack_from(e + "Q", h, 0x20)
        phentsize, phnum = struct.unpack_from(e + "HH", h, 0x36)
        flags_at = 4
    else:
        phoff, = struct.unpack_from(e + "I", h, 0x1C)
        phentsize, phnum = struct.unpack_from(e + "HH", h, 0x2A)
        flags_at = 24
    for i in range(phnum):
        f.seek(phoff + i * phentsize)
        ph = f.read(phentsize)
        if len(ph) >= flags_at + 4 and struct.unpack_from(e + "I", ph, 0)[0] == PT_GNU_STACK:
            return phoff + i * phentsize + flags_at, e
    return None


def needs_exec_stack(path: str | Path) -> bool:
    try:
        with open(path, "rb") as f:
            at = _stack_header(f)
            if at is None:
                return False
            f.seek(at[0])
            flags, = struct.unpack(at[1] + "I", f.read(4))
            return bool(flags & PF_X)
    except OSError:
        return False


def copy_without_exec_stack(src: str | Path, dst: str | Path) -> None:
    tmp = Path(str(dst) + ".tmp")
    shutil.copyfile(src, tmp)
    with open(tmp, "r+b") as f:
        at = _stack_header(f)
        if at is not None:
            f.seek(at[0])
            flags, = struct.unpack(at[1] + "I", f.read(4))
            f.seek(at[0])
            f.write(struct.pack(at[1] + "I", flags & ~PF_X))
    os.replace(tmp, dst)


def _system_libs() -> list[str]:
    """All libraries in the loader cache. (Not `ldd ffmpeg`: under MemoryDenyWriteExecute ldd itself fails on
    the very library we are looking for.) Reading their headers is cheap: ~500 files, 64 bytes each."""
    for ldconfig in ("ldconfig", "/sbin/ldconfig", "/usr/sbin/ldconfig"):
        try:
            out = subprocess.run([ldconfig, "-p"], capture_output=True, text=True, timeout=20).stdout
        except (OSError, subprocess.SubprocessError):
            continue
        return sorted(set(re.findall(r"=>\s+(/\S+)", out)))
    return []


def prepare() -> list[str]:
    """Make the no-exec-stack copies of the system libraries marked "executable stack"; returns their names."""
    target = lib_dir()
    done = []
    seen = set()
    for _ in (0,):
        for lib in _system_libs():
            real = os.path.realpath(lib)
            if real in seen or not needs_exec_stack(real):
                continue
            seen.add(real)
            try:
                target.mkdir(parents=True, exist_ok=True)
                dst = target / os.path.basename(lib)          # the soname the loader looks for
                if not dst.exists() or dst.stat().st_mtime < os.stat(real).st_mtime or dst.stat().st_size != os.stat(real).st_size:
                    copy_without_exec_stack(real, dst)
                done.append(dst.name)
            except OSError as exc:
                logger.warning("media-libs: cannot copy %s: %s", lib, exc)
    if done:
        logger.info("media-libs: without executable stack for ffmpeg: %s", ", ".join(sorted(done)))
    return done


def env() -> dict | None:
    """Environment for ffmpeg/ffprobe: LD_LIBRARY_PATH to the copies when there are any, else None (inherit)."""
    d = lib_dir()
    try:
        if not d.is_dir() or not any(d.glob("*.so*")):
            return None
    except OSError:
        return None
    e = dict(os.environ)
    e["LD_LIBRARY_PATH"] = str(d) + (":" + e["LD_LIBRARY_PATH"] if e.get("LD_LIBRARY_PATH") else "")
    return e
