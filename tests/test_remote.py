"""The phone as remote control (app/remote.py, docs/API_DEC12.md E)."""

import asyncio
import time

import pytest

from app import more, remote
from tests.test_more import API, H, app, login  # noqa: F401  (the fixture)


@pytest.fixture(autouse=True)
def _clean():
    remote._QUEUES.clear()
    remote._EVENTS.clear()
    remote._WAITING.clear()
    yield


async def test_keys_from_the_phone_reach_the_tv(app):
    client, stores, data, tv = app
    phone = await login(client, stores, name="Phone")
    await client.post(f"{API}/devices/hello", json={"device_id": "ph-5678", "name": "Twan's phone", "kind": "phone"},
                      headers=H(phone))
    assert (await (await client.get(f"{API}/remote/devices", headers=H(phone))).json())["items"] == []
    # the TV long-polls: it is online now (also without a hello: name and kind in the poll)
    r = await client.get(f"{API}/remote/next?device_id=tv-1234&wait=0&name=Living%20room&kind=webos", headers=H(tv))
    assert await r.json() == {"keys": [], "text": None, "from": "", "more": False}
    items = (await (await client.get(f"{API}/remote/devices", headers=H(phone))).json())["items"]
    assert [(i["device_id"], i["name"], i["kind"]) for i in items] == [("tv-1234", "Living room", "webos")]
    # a waiting poll returns as soon as a key is sent
    poll = asyncio.ensure_future(client.get(f"{API}/remote/next?device_id=tv-1234&wait=20", headers=H(tv)))
    await asyncio.sleep(0.1)
    t0 = time.monotonic()
    r = await client.post(f"{API}/remote/send", json={"device_id": "tv-1234", "keys": ["down", "ok"],
                                                      "from_device_id": "ph-5678"}, headers=H(phone))
    assert r.status == 202 and (await r.json()) == {"ok": True, "queued": 1}
    got = await (await poll).json()
    assert time.monotonic() - t0 < 5
    assert got == {"keys": ["down", "ok"], "text": None, "from": "Twan's phone", "more": False}
    assert not remote._EVENTS and not remote._WAITING          # nothing left behind
    # two commands: one per answer, "more" says another one waits
    await client.post(f"{API}/remote/send", json={"device_id": "tv-1234", "keys": ["7"]}, headers=H(phone))
    await client.post(f"{API}/remote/send", json={"device_id": "tv-1234", "text": "breaking bad"}, headers=H(phone))
    a = await (await client.get(f"{API}/remote/next?device_id=tv-1234&wait=0", headers=H(tv))).json()
    b = await (await client.get(f"{API}/remote/next?device_id=tv-1234&wait=0", headers=H(tv))).json()
    assert (a["keys"], a["more"], b["text"], b["keys"], b["more"]) == (["7"], True, "breaking bad", [], False)


async def test_a_poll_without_commands_ends_after_wait(app):
    client, stores, data, tv = app
    t0 = time.monotonic()
    got = await (await client.get(f"{API}/remote/next?device_id=tv-1234&wait=0.3&kind=androidtv", headers=H(tv))).json()
    assert got["keys"] == [] and 0.25 < time.monotonic() - t0 < 3
    assert not remote._EVENTS


async def test_old_commands_are_dropped_and_bad_requests_refused(app):
    client, stores, data, tv = app
    phone = await login(client, stores, name="Phone")
    await client.get(f"{API}/remote/next?device_id=tv-1234&wait=0&kind=webos", headers=H(tv))
    await client.post(f"{API}/remote/send", json={"device_id": "tv-1234", "keys": ["up"]}, headers=H(phone))
    for q in remote._QUEUES.values():
        for c in q:
            c["at"] -= 11
    assert (await (await client.get(f"{API}/remote/next?device_id=tv-1234&wait=0", headers=H(tv))).json())["keys"] == []
    for body in ({"device_id": "tv-1234"}, {"device_id": "tv-1234", "keys": ["jump"]},
                 {"device_id": "tv-1234", "keys": ["up"] * 21}, {"device_id": "tv-1234", "text": "x" * 201},
                 {"keys": ["up"]}):
        assert (await client.post(f"{API}/remote/send", json=body, headers=H(phone))).status == 422, body
    assert (await client.post(f"{API}/remote/send", json={"device_id": "tv-9999", "keys": ["up"]},
                              headers=H(phone))).status == 404
    # a phone is no TV; a TV not seen for a minute is offline
    await client.post(f"{API}/devices/hello", json={"device_id": "ph-5678", "name": "P", "kind": "phone"}, headers=H(phone))
    assert (await client.post(f"{API}/remote/send", json={"device_id": "ph-5678", "keys": ["up"]},
                              headers=H(phone))).status == 404
    for (_, did), dev in more._DEVICES.items():
        if did == "tv-1234":
            dev["seen_at"] -= 61
    assert (await (await client.get(f"{API}/remote/devices", headers=H(phone))).json())["items"] == []
    assert (await client.post(f"{API}/remote/send", json={"device_id": "tv-1234", "keys": ["up"]},
                              headers=H(phone))).status == 404


async def test_remote_is_per_account(app):
    client, stores, data, tv = app
    await stores["admin_users"].create("other@x.nl", "Other", "geheim1", "owner")
    other = await login(client, stores, email="other@x.nl", name="Other phone")
    await client.get(f"{API}/remote/next?device_id=tv-1234&wait=0&kind=webos", headers=H(tv))
    assert (await (await client.get(f"{API}/remote/devices", headers=H(other))).json())["items"] == []
    assert (await client.post(f"{API}/remote/send", json={"device_id": "tv-1234", "keys": ["up"]},
                              headers=H(other))).status == 404


async def test_a_cancelled_poll_leaves_nothing_behind(app):
    client, stores, data, tv = app
    poll = asyncio.ensure_future(client.get(f"{API}/remote/next?device_id=tv-1234&wait=20&kind=webos", headers=H(tv)))
    await asyncio.sleep(0.2)
    assert remote._WAITING
    poll.cancel()
    with pytest.raises(asyncio.CancelledError):
        await poll
    for _ in range(40):
        if not remote._WAITING:
            break
        await asyncio.sleep(0.05)
    assert not remote._WAITING and not remote._EVENTS
