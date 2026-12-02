"""app/media_libs.py: copies of libraries marked 'executable stack' without that mark (MemoryDenyWriteExecute)."""
import os
import struct
import sys

import pytest

from app import media_libs


def _set_exec_stack(path):
    with open(path, "r+b") as f:
        at = media_libs._stack_header(f)
        assert at is not None
        f.seek(at[0]); flags, = struct.unpack(at[1] + "I", f.read(4))
        f.seek(at[0]); f.write(struct.pack(at[1] + "I", flags | media_libs.PF_X))


def test_clears_only_the_exec_flag_and_env_points_there(tmp_path, monkeypatch):
    src = tmp_path / "libfake.so.1"
    src.write_bytes(open(sys.executable, "rb").read())       # any ELF with a PT_GNU_STACK header
    _set_exec_stack(src)
    assert media_libs.needs_exec_stack(src)
    dst = tmp_path / "lib" / "libfake.so.1"
    dst.parent.mkdir()
    media_libs.copy_without_exec_stack(src, dst)
    assert not media_libs.needs_exec_stack(dst)
    assert media_libs.needs_exec_stack(src)                  # the system library is not touched
    assert os.path.getsize(dst) == os.path.getsize(src)
    monkeypatch.setenv("TVPROXY_MEDIA_LIBS", str(dst.parent))
    assert media_libs.env()["LD_LIBRARY_PATH"].split(":")[0] == str(dst.parent)


def test_prepare_copies_marked_libraries_once(tmp_path, monkeypatch):
    src = tmp_path / "libx264.so.163"
    src.write_bytes(open(sys.executable, "rb").read())
    _set_exec_stack(src)
    monkeypatch.setenv("TVPROXY_MEDIA_LIBS", str(tmp_path / "out"))
    monkeypatch.setattr(media_libs, "_linked_libs", lambda b: [str(src), sys.executable])
    assert media_libs.prepare(["ffmpeg"]) == ["libx264.so.163"]
    assert not media_libs.needs_exec_stack(tmp_path / "out" / "libx264.so.163")
    assert media_libs.prepare(["ffmpeg"]) == ["libx264.so.163"]    # up to date: kept


def test_no_copies_no_env(tmp_path, monkeypatch):
    monkeypatch.setenv("TVPROXY_MEDIA_LIBS", str(tmp_path / "none"))
    assert media_libs.env() is None
