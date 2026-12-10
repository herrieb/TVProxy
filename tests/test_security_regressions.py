"""Regressions for docs/security/security-audit-2026-12.md (S4, S11, S20, B1, B5)."""

import time
from urllib.parse import parse_qs, urlparse

import bcrypt
import pytest

from app import main as main_mod
from app.security import ip_is_public
from app.stores import hash_password, verify_password
from app.streaming import rewrite_playlist


# ---- S4: /proxy only serves what the server signed --------------------------------

def test_rewrite_signs_every_uri_when_given_a_signer():
    body = ('#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI="key.bin"\n#EXTINF:6,\nseg1.ts\n'
            "https://cdn.example/abs.ts\n")
    out = rewrite_playlist(body, "http://prov.example/live/a/index.m3u8", "https://tv/proxy", "T",
                           lambda token, upstream: f"S({token},{upstream})")
    urls = [line.split('URI="')[1].split('"')[0] if 'URI="' in line else line
            for line in out.splitlines() if "proxy?" in line]
    assert len(urls) == 3
    for url in urls:
        q = parse_qs(urlparse(url).query)
        assert q["sig"] == [f"S(T,{q['upstream'][0]})"]


def test_rewrite_without_a_signer_is_unchanged():
    out = rewrite_playlist("#EXTM3U\nseg.ts\n", "http://prov.example/x/i.m3u8", "https://tv/proxy", "T")
    assert "sig=" not in out


async def test_proxy_refuses_an_unsigned_or_forged_upstream(full_app):
    client, stores, seed = full_app
    data = await seed()
    token = data["viewer"]["token"]
    # Any URL on the provider's host used to be fetched with the provider's credentials.
    upstream = "http://prov.example/movie/u/p/123.mp4"
    r = await client.get("/proxy", params={"token": token, "upstream": upstream})
    assert r.status == 403 and (await r.json())["error"] == "bad-signature"
    r = await client.get("/proxy", params={"token": token, "upstream": upstream, "sig": "0" * 32})
    assert r.status == 403


async def test_a_signature_is_bound_to_the_viewer_and_the_url(full_app):
    client, stores, seed = full_app
    data = await seed()
    _, _, other = await stores["viewers"].create("other", "", [], 1, None)

    class Req:
        app = {"recordings": stores["recordings"]}
    sign = main_mod._proxy_signer(Req())
    url = "http://prov.example/live/u/p/1.ts"
    good = sign(data["viewer"]["token"], url)
    assert good == sign(data["viewer"]["token"], url)
    assert good != sign(other["token"], url)
    assert good != sign(data["viewer"]["token"], url + "x")
    # another viewer cannot reuse it
    r = await client.get("/proxy", params={"token": other["token"], "upstream": url, "sig": good})
    assert r.status == 403


# ---- S20: an expired viewer is refused everywhere, not only on /live -------------------

def test_viewer_ok():
    assert main_mod._viewer_ok({"id": 1})
    assert not main_mod._viewer_ok(None)
    assert not main_mod._viewer_ok({"id": 1, "disabled": 1})
    assert not main_mod._viewer_ok({"id": 1, "expires_at": time.time() - 10})
    assert main_mod._viewer_ok({"id": 1, "expires_at": time.time() + 3600})


async def test_an_expired_viewer_cannot_use_the_proxy_or_recordings(full_app):
    client, stores, seed = full_app
    await seed()
    _, _, gone = await stores["viewers"].create("gone", "", [], 1, time.time() - 60)
    r = await client.get("/proxy", params={"token": gone["token"], "upstream": "http://prov.example/x.ts"})
    assert r.status == 403
    r = await client.get("/recordings", params={"token": gone["token"]})
    assert r.status == 403


# ---- B1: /recordings/delete-all raised NameError ----------------------------------------

async def test_delete_all_recordings_works(full_app):
    client, stores, seed = full_app
    data = await seed()
    viewer, channel = data["viewer"], data["channels"][0]
    now = time.time()
    for i in range(2):
        await stores["recordings"].create(viewer["id"], channel["id"], f"Show {i}",
                                          now - 7200, now - 3600, "Europe/Amsterdam")
    r = await client.post("/recordings/delete-all", params={"token": viewer["token"]})
    assert r.status == 200, await r.text()
    assert await stores["recordings"].list_all(viewer["id"]) == []


# ---- B5: bcrypt 5 refuses more than 72 bytes ---------------------------------------------

@pytest.mark.parametrize("password", ["short", "x" * 39, "y" * 40, "lang wachtwoord " * 8, "çok uzun şifre " * 6])
def test_long_passwords_hash_and_verify(password):
    salt = "ab" * 16
    stored = hash_password(password, salt)
    assert verify_password(password, stored, salt)
    assert not verify_password(password + "!", stored, salt) or len((salt + ":" + password).encode()) >= 72


def test_hashes_made_before_the_fix_still_verify():
    """Old hashes were made by bcrypt 4, which cut the input at 72 bytes."""
    salt, password = "cd" * 16, "p" * 60
    legacy = bcrypt.hashpw((salt + ":" + password).encode()[:72], bcrypt.gensalt(4)).decode()
    assert verify_password(password, legacy, salt)


# ---- S11: Tailscale / CGNAT is not "public" ------------------------------------------------

@pytest.mark.parametrize("addr", ["100.64.0.1", "100.92.27.95", "100.127.255.254", "192.0.0.8", "198.18.0.1"])
def test_shared_and_benchmark_space_is_not_public(addr):
    assert not ip_is_public(addr)


def test_public_addresses_stay_public():
    assert ip_is_public("8.8.8.8") and ip_is_public("2606:4700:4700::1111")
