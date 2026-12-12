"""The website's /apps page: the published versions, the QR code of /dl, no external requests."""

import json
import re

import pytest

from app import qr


def _publish(tmp_path):
    (tmp_path / "tvproxy-2026.12.40.apk").write_bytes(b"x" * 2_000_000)
    (tmp_path / "latest.json").write_text(json.dumps(
        {"version": "2026.12.40", "code": 40, "file": "tvproxy-2026.12.40.apk", "sha256": "ab", "min_code": 1,
         "notes": "The 10 TV themes"}))
    desk = tmp_path / "desktop"
    desk.mkdir()
    (desk / "BerrieTV-2026.12.39-setup.exe").write_bytes(b"x" * 3_000_000)
    (desk / "latest-windows.json").write_text(json.dumps(
        {"version": "2026.12.39", "file": "BerrieTV-2026.12.39-setup.exe", "sha256": "cd", "notes": "Split <screen>"}))


async def test_apps_page_shows_the_published_versions(full_app, tmp_path, monkeypatch):
    client, stores, _ = full_app
    monkeypatch.setenv("TVPROXY_APP_DIR", str(tmp_path))
    _publish(tmp_path)
    await stores["settings"].set("public_url", "https://tv.example.org/")
    r = await client.get("/apps")
    assert r.status == 200 and r.headers["Content-Type"].startswith("text/html")
    text = await r.text()
    assert "Get Berrie TV" in text
    assert "Version <b>2026.12.40</b>" in text and 'href="/dl"' in text               # Android
    assert "Version <b>2026.12.39</b>" in text and 'href="/dl/windows"' in text
    assert "No Ubuntu version has been published" in text                                 # no latest-linux.json
    assert "tv.example.org/dl" in text
    assert "Split &lt;screen&gt;" in text and "The 10 TV themes" in text                  # what is new, escaped
    assert "<script" not in text
    r = await client.get("/dl/windows")                       # public, like /dl (the user, 12 Dec)
    assert r.status == 200 and len(await r.read()) == 3_000_000
    assert (await client.get("/dl/linux")).status == 404        # nothing published
    assert (await client.get("/dl/macos")).status == 404
    # no request to another site: every src/href is local (the SVG namespace is not a request)
    for url in re.findall(r'(?:src|href)="([^"]*)"', text):
        assert url.startswith(("/", "#")), url
    assert "googleapis" not in text and "https://" not in text.replace("https://tv.example.org/dl", "")
    # the QR code is an inline SVG of /dl
    assert re.search(r'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 33 33"', text)


async def test_apps_page_without_releases(full_app, tmp_path, monkeypatch):
    client, _, _ = full_app
    monkeypatch.setenv("TVPROXY_APP_DIR", str(tmp_path))
    r = await client.get("/apps")
    text = await r.text()
    assert r.status == 200 and "No Android version has been published" in text
    assert "What is new" not in text and "<svg" not in text


def _decode(text):
    cv2 = pytest.importorskip("cv2")
    np = pytest.importorskip("numpy")
    grid = qr.encode(text)
    n, s = len(grid) + 8, 8
    img = np.full((n * s, n * s), 255, np.uint8)
    for y, row in enumerate(grid):
        for x, dark in enumerate(row):
            if dark:
                img[(y + 4) * s:(y + 5) * s, (x + 4) * s:(x + 5) * s] = 0
    return cv2.QRCodeDetector().detectAndDecode(img)[0]


@pytest.mark.parametrize("text", ["https://tv.berrie.uk/dl", "http://192.168.1.35:8080/dl", "https://example.com/" + "a" * 150])
def test_qr_code_decodes(text):
    assert _decode(text) == text


def test_qr_svg_structure():
    svg = qr.svg("https://tv.berrie.uk/dl", "QR <code>")
    grid = qr.encode("https://tv.berrie.uk/dl")
    assert len(grid) == 25                                    # version 2
    assert svg.startswith("<svg") and svg.endswith("</svg>") and "QR &lt;code&gt;" in svg
    assert svg.count("h1v1h-1z") == sum(map(sum, grid))
    assert all(grid[y][x] for y in range(7) for x in (0, 6))   # the finder pattern's edge
