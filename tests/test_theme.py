"""Every web page gets the TVProxy theme (moving red/blue light, glass), once."""
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer
import pytest

from app.theme import themed, theme_middleware


def test_the_theme_goes_after_the_page_styles():
    page = "<html><head><style>body{}</style></head><body>x</body></html>"
    out = themed(page)
    assert out.index('id="tvproxy-theme"') > out.index("body{}")
    assert out.index('id="tvproxy-theme"') < out.index("</head>")
    assert themed(out) == out                                   # once


def test_pages_without_a_head_get_it_after_their_last_style():
    page = "<!doctype html><html><title>x</title><style>a{}</style><main>hi</main>"
    out = themed(page)
    assert out.index('<style id="tvproxy-theme"') == out.index("<style>a{}</style>") + len("<style>a{}</style>")
    assert themed("plain text") == "plain text"


@pytest.mark.asyncio
async def test_html_pages_are_themed_json_and_api_pages_are_not():
    app = web.Application(middlewares=[theme_middleware])
    app.router.add_get("/page", lambda r: web.Response(text="<head><style></style></head>", content_type="text/html"))
    app.router.add_get("/api/docs", lambda r: web.Response(text="<head><style></style></head>", content_type="text/html"))
    app.router.add_get("/json", lambda r: web.json_response({"a": "<head></head>"}))
    async with TestClient(TestServer(app)) as c:
        assert "tvproxy-theme" in await (await c.get("/page")).text()
        assert "tvproxy-theme" not in await (await c.get("/api/docs")).text()
        assert "tvproxy-theme" not in await (await c.get("/json")).text()
