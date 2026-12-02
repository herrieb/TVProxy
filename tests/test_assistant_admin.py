"""The website: the Ask Berrie log of a viewer (last 14 days) under the viewer, with the tokens per profile."""
import time

import pytest

from app import admin as admin_mod
from app import assistant


@pytest.fixture
async def admin(full_app):
    client, stores, seed = full_app
    data = await seed()
    await stores["admin_users"].create("twan@x.nl", "Twan", "geheim1", "owner")
    admin_mod.LOGIN_FAILURES.clear()
    r = await client.post("/admin/login", data={"email": "twan@x.nl", "password": "geheim1"}, allow_redirects=False)
    assert r.status == 302
    return client, stores, data


async def test_the_viewer_page_shows_the_ask_berrie_log(admin):
    client, stores, data = admin
    path, vid = stores["viewers"].path, data["viewer"]["id"]
    page = await (await client.get(f"/admin/viewers/{vid}/edit")).text()
    assert "No questions in the last 14 days" in page
    assistant.log_entry(path, {"viewer_id": vid, "profile_id": 2, "profile": "Tyler", "question": "wat is er op <b>tv</b>",
                               "reply": "Paw Patrol om 18:00.", "tools": "guide", "tokens_in": 1200, "tokens_out": 40,
                               "actions": [{"kind": "record", "title": "Paw Patrol"}], "took_s": 3.2})
    assistant.log_entry(path, {"viewer_id": vid, "question": "hoi", "error": "Ollama answered 500"})
    assistant.log_entry(path, {"viewer_id": vid + 1, "question": "van een ander"})
    page = await (await client.get(f"/admin/viewers/{vid}/edit")).text()
    assert "Ask Berrie log (last 14 days)" in page
    assert "wat is er op &lt;b&gt;tv&lt;/b&gt;" in page, "escaped"
    assert "Paw Patrol om 18:00." in page and "record: Paw Patrol" in page and "looked up: guide" in page
    assert "1,200 + 40" in page
    assert "Tyler: 1 questions, 1,240 tokens" in page and "main profile: 1 questions" in page
    assert "Ollama answered 500" in page
    assert "van een ander" not in page
