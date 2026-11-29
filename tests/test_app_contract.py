"""Contract between the App API and the Android app: real responses of every
endpoint the app reads are checked here and written to
android/app/src/test/resources/api/, where the app's Kotlin models must decode
them (android/app/src/test/.../ContractTest.kt).

Run with DUMP_APP_FIXTURES=1 to refresh the files after an API change."""

import json
import os
import time
from pathlib import Path

from app import markers

from test_app_api import API, H, add_programmes, app, db  # noqa: F401  (fixture)

OUT = Path(__file__).resolve().parent.parent / "android" / "app" / "src" / "test" / "resources" / "api"


async def test_responses_for_the_android_app(app, tmp_path, monkeypatch):
    client, stores, data, token = app
    rec_dir = tmp_path / "recordings"
    rec_dir.mkdir()
    monkeypatch.setenv("TVPROXY_RECORDING_DIR", str(rec_dir))
    monkeypatch.setenv("TVPROXY_HOME_FILES_URLS", "http://192.168.1.35:8090/T/files/thuis")
    monkeypatch.setenv("TVPROXY_MEDIA_RELAY", "1")
    monkeypatch.setenv("TVPROXY_SERVICES", "tv-proxy")
    monkeypatch.setenv("TVPROXY_APP_DIR", str(tmp_path))
    (tmp_path / "latest.json").write_text(json.dumps({"version": "2026.12.2", "code": 2, "file": "tvproxy-2026.12.2.apk",
                                                      "sha256": "ab" * 32, "min_code": 1, "notes": "test"}))
    now = time.time()
    v, ch = data["viewer"]["id"], data["channels"][0]["id"]
    add_programmes(stores, ch, now)
    f = rec_dir / "20261128-173500-PSV-AZ-1.ts"
    f.write_bytes(b"\x47" * 188 * 10)
    a = await stores["recordings"].create(v, ch, "PSV - AZ", now - 9000, now - 600, "UTC")
    await stores["recordings"].update(a["id"], status="completed", local_path=str(f), error="switched from A to B")
    await stores["recordings"].create(v, ch, "Late film", now + 30000, now + 36000, "UTC")
    c = db(stores)
    markers.save_db(c, a["id"], [{"label": "Aftrap", "at": now - 8000, "byte": 1880}], [])
    c.execute("INSERT INTO autorecord_rules (name, include_re, exclude_re, before_min, after_min, priority, viewer_id, "
              "created_at, kind, params) VALUES ('PSV', '', '', 10, 20, 20, ?, 0, 'team', '{}')", (v,))
    c.commit()
    c.close()
    await client.put(f"{API}/progress/{a['id']}", headers=H(token),
                     json={"position_s": 600, "position_byte": 0, "duration_s": 8400, "watched": False})

    out = {}
    for name, path in [("me", "/me"), ("channels", "/channels"), ("guide", f"/guide?from={int(now - 3600)}&to={int(now + 86400)}"),
                       ("guide_now", "/guide/now"), ("search", "/guide/search?q=PSV"), ("status", "/status"),
                       ("library", "/library"), ("upcoming", "/upcoming?all=1"), ("rules", "/autorecord/rules"),
                       ("devices", "/devices"), ("viewers", "/viewers"), ("system", "/system"), ("app_latest", "/app/latest")]:
        r = await client.get(API + path, headers=H(token))
        assert r.status == 200, (path, r.status)
        out[name] = await r.json()
    r = await client.post(f"{API}/recordings", headers=H(token), json={"program_id": out["guide"]["items"][1]["id"]})
    assert r.status == 201, await r.text()
    out["recording_created"] = await r.json()
    r = await client.post(f"{API}/login", json={"email": "twan@x.nl", "password": "geheim1", "device_name": "TV", "platform": "tv"})
    out["login"] = await r.json()
    out["error"] = await (await client.post(f"{API}/recordings", headers=H(token), json={})).json()

    assert out["library"]["items"][0]["markers"][0]["byte"] == 1880
    assert out["channels"]["items"][0]["streams"]["ts"]
    assert out["status"]["state"] in ("free", "watching", "recording")
    if os.environ.get("DUMP_APP_FIXTURES"):
        OUT.mkdir(parents=True, exist_ok=True)
        for name, body in out.items():
            (OUT / f"{name}.json").write_text(json.dumps(body, indent=1, sort_keys=True) + "\n")
