"""Storage cleanup: only delete what is safely on srv01 or a leftover part."""

import os
import sqlite3
import time

from app import cleanup

NOW = 1_800_000_000.0
DAY = 86400


def make_db(rows):
    db = sqlite3.connect(":memory:")
    db.row_factory = sqlite3.Row
    db.execute("CREATE TABLE recordings (id INTEGER PRIMARY KEY, status TEXT, local_path TEXT, remote_path TEXT DEFAULT '', "
               "end_at REAL, error TEXT DEFAULT '', updated_at REAL)")
    db.executemany("INSERT INTO recordings (id, status, local_path, end_at) VALUES (?,?,?,?)", rows)
    return db


def touch(root, name, size, age_days):
    p = root / name
    p.write_bytes(b"x" * size)
    t = NOW - age_days * DAY
    os.utime(p, (t, t))
    return p


def run(db, root, home, free=10 ** 12):
    actions, notes = cleanup.plan(db, now=NOW, free_bytes=free, root=root,
                                  home=lambda name: home.get(name))
    return {a.path.name: a for a in actions}, notes


def test_rules(tmp_path):
    copied_old = touch(tmp_path, "a-1.ts", 100, 5)
    copied_new = touch(tmp_path, "b-2.ts", 100, 1)
    not_copied = touch(tmp_path, "c-3.ts", 100, 9)
    size_differs = touch(tmp_path, "d-4.ts", 100, 9)
    orphan_copied = touch(tmp_path, "e-5.ts", 100, 9)
    orphan_uncopied = touch(tmp_path, "f-6.ts", 100, 9)
    old_part = touch(tmp_path, "g-7.part3.ts", 10, 9)
    new_part = touch(tmp_path, "h-8.part0.ts", 10, 0.5)
    running = touch(tmp_path, "i-9.part0.ts", 10, 9)
    running_main = touch(tmp_path, "i-9.ts", 100, 9)
    failed = touch(tmp_path, "j-10.ts", 100, 9)
    db = make_db([(1, "completed", str(copied_old), 0), (2, "completed", str(copied_new), 0),
                  (3, "completed", str(not_copied), 0), (4, "completed", str(size_differs), 0),
                  (9, "recording", str(running_main), 0), (10, "failed", str(failed), 0)])
    home = {"a-1.ts": 100, "b-2.ts": 100, "d-4.ts": 99, "e-5.ts": 100, "i-9.ts": 100, "j-10.ts": 100}
    actions, notes = run(db, tmp_path, home)
    assert set(actions) == {"a-1.ts", "e-5.ts", "g-7.part3.ts"}
    assert actions["a-1.ts"].recording_id == 1
    assert actions["e-5.ts"].recording_id is None
    assert any("f-6.ts" in n for n in notes)            # kept: no copy anywhere
    assert any("j-10.ts" in n for n in notes)           # kept: not a finished recording

    cleanup.apply(db, list(actions.values()))
    assert not copied_old.exists() and not orphan_copied.exists() and not old_part.exists()
    for p in (copied_new, not_copied, size_differs, orphan_uncopied, new_part, running,
              running_main, failed):
        assert p.exists(), p.name
    row = db.execute("SELECT local_path, error FROM recordings WHERE id=1").fetchone()
    assert row["local_path"] == "" and "srv01" in row["error"]


def test_srv01_unreachable_deletes_nothing_but_old_parts(tmp_path):
    a = touch(tmp_path, "a-1.ts", 100, 30)
    touch(tmp_path, "z-99.part1.ts", 10, 30)
    db = make_db([(1, "completed", str(a), 0)])
    actions, _ = run(db, tmp_path, home={})
    assert set(actions) == {"z-99.part1.ts"}


def test_low_disk_space_removes_recent_copies_oldest_first(tmp_path):
    older = touch(tmp_path, "a-1.ts", 100, 2)
    newer = touch(tmp_path, "b-2.ts", 100, 1)
    db = make_db([(1, "completed", str(older), 0), (2, "completed", str(newer), 0)])
    home = {"a-1.ts": 100, "b-2.ts": 100}
    need = cleanup.RESERVE + cleanup.EXTRA_FREE
    actions, _ = run(db, tmp_path, home, free=int(need) - 50)
    assert set(actions) == {"a-1.ts"}                    # one is enough
    assert "low disk space" in actions["a-1.ts"].reason
    actions, _ = run(db, tmp_path, home, free=int(need))
    assert actions == {}


def test_jump_points_are_removed_with_their_recording(tmp_path):
    a = touch(tmp_path, "a-1.ts", 100, 5)
    (tmp_path / "a-1.markers.json").write_text("{}")
    (tmp_path / "gone-2.markers.json").write_text("{}")         # recording already removed
    (tmp_path / "kept-3.markers.json").write_text("{}")
    touch(tmp_path, "kept-3.ts", 100, 0)
    db = make_db([(1, "completed", str(a), 0)])
    actions, _ = run(db, tmp_path, {"a-1.ts": 100})
    assert set(actions) == {"a-1.ts", "gone-2.markers.json"}
    cleanup.apply(db, list(actions.values()))
    assert sorted(p.name for p in tmp_path.iterdir()) == ["kept-3.markers.json", "kept-3.ts"]


def test_copied_recording_remembers_its_file_name(tmp_path):
    a = touch(tmp_path, "a-1.ts", 100, 5)
    db = make_db([(1, "completed", str(a), 0)])
    actions, _ = run(db, tmp_path, {"a-1.ts": 100})
    cleanup.apply(db, list(actions.values()))
    row = db.execute("SELECT local_path, remote_path FROM recordings WHERE id=1").fetchone()
    assert row["local_path"] == "" and row["remote_path"] == "home:a-1.ts"
