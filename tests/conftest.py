"""pytest config: ensure tests/ can import the app package."""
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if ROOT not in sys.path:
    sys.path.insert(0, ROOT)

# ---- the complete tv-proxy app (main + admin + management API), for integration tests

import pytest  # noqa: E402


@pytest.fixture
async def full_app(tmp_path):
    """(client, stores, seed) for the whole tv-proxy application on a temp database.

    seed() adds a connection, three channels (NL: ESPN 1 FHD / HD, NL: NPO 1) and a
    viewer 'twan' and returns {"viewer": ..., "channels": [...]}.
    """
    import aiohttp
    from aiohttp.test_utils import TestClient, TestServer
    from app import main as main_mod
    from app.adult import AdultService, AdultStore
    from app.epg import EpgStore
    from app.stores import (AdminUserStore, ApiTokenStore, AuditStore, ChannelStore,
                            ConnectionStore, RecordingStore, SettingsStore, ViewerStore)
    path = str(tmp_path / "mappings.db")
    stores = {"viewers": ViewerStore(path), "channels": ChannelStore(path),
              "connections": ConnectionStore(path), "admin_users": AdminUserStore(path),
              "api_tokens": ApiTokenStore(path), "recordings": RecordingStore(path),
              "audit": AuditStore(path), "settings": SettingsStore(path), "epg": EpgStore(path)}
    for s in stores.values():
        s.init_schema()
    adult_store = AdultStore(path)
    stores["adult_store"] = adult_store
    stores["adult_service"] = AdultService(adult_store)

    async def seed():
        await stores["connections"].create("prov", "http://prov.example/get.php", "", "prov.example", 5, 30)
        for slug, name in (("nl-espn-1-fhd", "NL: ESPN 1 FHD"), ("nl-espn-1-hd", "NL: ESPN 1 HD"),
                           ("nl-npo-1", "NL: NPO 1")):
            await stores["channels"].create(slug, name, "Netherland - Sport", "", 1,
                                            f"http://prov.example/u/p/{slug}")
        channels = await stores["channels"].list_all()
        _, _, viewer = await stores["viewers"].create("twan", "", [c["id"] for c in channels], 1, None)
        return {"viewer": viewer, "channels": channels}

    session = aiohttp.ClientSession()
    client = TestClient(TestServer(main_mod._make_app(stores, session)))
    await client.start_server()
    try:
        yield client, stores, seed
    finally:
        await client.close()
        await session.close()


@pytest.fixture(autouse=True)
def _timeshift_in_tmp(tmp_path, monkeypatch):
    """Timeshift / radio buffers on disk go to the test's own folder, never /var/lib."""
    monkeypatch.setenv("TVPROXY_TIMESHIFT_DIR", str(tmp_path / "timeshift"))


@pytest.fixture(autouse=True)
def _no_weekly_pick_thread(monkeypatch):
    """GET /today makes a missing weekly pick in a background thread; not in the tests (the temp
    database is gone before the thread ends). tests/test_weekly_pick.py calls it directly."""
    from app import weekly_pick
    monkeypatch.setattr(weekly_pick, "BACKGROUND", False)
