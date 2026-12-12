"""The nightly database backup (app/backup.py): the copy, gzip, rotation, the time, last.json, the admin line."""
import datetime as dt
import gzip
import json
import sqlite3
import stat
import tarfile

import pytest

from app import backup, today
from app.admin import _backup_html


@pytest.fixture
def data(tmp_path, monkeypatch):
    monkeypatch.delenv("TVPROXY_BACKUP_DIR", raising=False)
    db_path = tmp_path / "mappings.db"
    db = sqlite3.connect(db_path)
    db.execute("PRAGMA journal_mode=WAL")
    db.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, v TEXT)")
    db.executemany("INSERT INTO t (v) VALUES (?)", [("row %d" % i,) for i in range(500)])
    db.commit()
    (tmp_path / "epg").mkdir()
    (tmp_path / "epg" / "mappings.json").write_text('{"a": 1}')
    (tmp_path / "setup-code.txt").write_text("secret")
    yield db_path, db
    db.close()


def at(y, m, d, h=4, mi=30):
    return dt.datetime(y, m, d, h, mi, tzinfo=today.TZ).timestamp()


def test_next_run_is_0430_local():
    assert backup.next_run(at(2026, 12, 12, 1, 0)) == at(2026, 12, 12)
    assert backup.next_run(at(2026, 12, 12, 4, 30)) == at(2026, 12, 13)      # exactly now: the next night
    assert backup.next_run(at(2026, 12, 12, 23, 0)) == at(2026, 12, 13)
    # the night the clocks go back (last Sunday of October): still 04:30 local
    assert dt.datetime.fromtimestamp(backup.next_run(at(2026, 10, 24, 12)), today.TZ).strftime("%d %H:%M") == "25 04:30"


def test_backup_is_a_gzipped_consistent_copy(data, tmp_path):
    db_path, db = data
    db.execute("INSERT INTO t (v) VALUES ('in the WAL only')")   # not checkpointed yet
    db.commit()
    r = backup.make_backup(str(db_path), now=at(2026, 12, 12))
    out = tmp_path / "backups"
    f = out / "mappings-20261212.db.gz"
    assert r["ok"] and r["file"] == f.name and r["size"] == f.stat().st_size and r["db_size"] > 0
    restored = tmp_path / "restored.db"
    restored.write_bytes(gzip.decompress(f.read_bytes()))
    c = sqlite3.connect(restored)
    assert c.execute("PRAGMA integrity_check").fetchone()[0] == "ok"
    assert c.execute("SELECT count(*) FROM t").fetchone()[0] == 501
    assert c.execute("PRAGMA journal_mode").fetchone()[0] == "delete"
    c.close()
    # readable by the group only, no temp files left
    assert stat.S_IMODE(f.stat().st_mode) == 0o640 and stat.S_IMODE(out.stat().st_mode) == 0o750
    assert not [p for p in out.iterdir() if p.name.startswith(".")]
    # the config: the guide mapping, never the setup code
    with tarfile.open(out / "config-20261212.tar.gz") as tar:
        assert tar.getnames() == ["epg/mappings.json"]
    assert json.loads((out / "last.json").read_text())["file"] == f.name


def test_keeps_the_last_seven(data, tmp_path):
    db_path, _ = data
    for day in range(1, 11):
        backup.make_backup(str(db_path), now=at(2026, 12, day))
    out = tmp_path / "backups"
    names = sorted(p.name for p in out.glob("mappings-*.db.gz"))
    assert names == ["mappings-202612%02d.db.gz" % d for d in range(4, 11)]
    assert len(list(out.glob("config-*.tar.gz"))) == 7
    # the same night twice: replaced, not doubled
    backup.make_backup(str(db_path), now=at(2026, 12, 10, 5))
    assert len(list(out.glob("mappings-*.db.gz"))) == 7


def test_status_and_admin_line(data, tmp_path, monkeypatch):
    db_path, _ = data
    assert "No backup made yet" in _backup_html(str(db_path))
    backup.make_backup(str(db_path), now=at(2026, 12, 12))
    st = backup.status(str(db_path))
    assert st["files"][0][0] == "mappings-20261212.db.gz" and st["last"]["ok"]
    html = _backup_html(str(db_path))
    assert "Last backup: <b>Sat 12 Dec 04:30</b>" in html and "mappings-20261212.db.gz" in html
    # a failed run says so
    backup._write_status(tmp_path / "backups", {"ok": False, "at": at(2026, 12, 13), "error": "OSError: <disk full>"})
    html = _backup_html(str(db_path))
    assert "FAILED" in html and "&lt;disk full&gt;" in html


def test_low_priority_thread_runs_the_backup(data, tmp_path):
    db_path, _ = data
    r = backup._low_priority_run(str(db_path))
    assert (tmp_path / "backups" / r["file"]).exists()
    with pytest.raises(sqlite3.Error):
        backup._low_priority_run(str(tmp_path / "missing.db"))
