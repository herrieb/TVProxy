"""More guide (app/epg_auto.py): channels without a guide matched to EPGShare's country files by name."""
import gzip
import json
import time
from datetime import datetime, timezone

from aiohttp import web
from aiohttp.test_utils import TestServer

from app import epg, epg_auto
from tests.test_today import add_channel, app, db  # noqa: F401


def test_name_keys():
    k = epg_auto.name_key
    assert k("NL: RTL Z FHD") == k("RTL Z") == "rtlz"
    assert k("NL: NPO 1HD") == k("NPO 1") == "npo1"
    assert k("TR: Bein Sport 1HD 1080P") == k("TR: Bein Sports 1 FHD P50") == k("Beinsports 1") == "beinsport1"
    assert k("TR: SİNEMA AİLE HD [Multi-Audio]") == k("SİNEMA AİLE HD")
    assert k("TR: ATV 4K") == k("ATV HD") == "atv"
    assert k("UK: BBC One +1") == "bbconeplus1" != k("BBC One")
    assert epg_auto.country_of("NL: RTL 4", "") == "NL"
    assert epg_auto.country_of("Nickelodeon", "Netherland - Kinderen") == "NL"
    assert epg_auto.country_of("[Viaplay NL] (4/9) 12:55 Darts", "Netherland - Viaplay") == "NL"
    assert epg_auto.country_of("XX: Foo", "Somewhere") == ""


def _xmltv(start: float) -> bytes:
    t = lambda x: datetime.fromtimestamp(x, timezone.utc).strftime("%Y%m%d%H%M%S +0000")  # noqa: E731
    chans = [("RTL.Z.nl", "RTL Z"), ("NPO.1.nl", "NPO 1"), ("Empty.nl", "Pebble TV")]
    body = ['<?xml version="1.0" encoding="UTF-8"?><tv>']
    body += [f'<channel id="{i}"><display-name>{n}</display-name></channel>' for i, n in chans]
    for i, gid in enumerate(["RTL.Z.nl", "RTL.Z.nl", "NPO.1.nl"]):
        body.append(f'<programme start="{t(start + i * 3600)}" stop="{t(start + i * 3600 + 3600)}" channel="{gid}">'
                    f'<title>Show {i}</title><desc>About {i}</desc></programme>')
    body.append(f'<programme start="{t(start - 3 * 86400)}" stop="{t(start - 3 * 86400 + 60)}" channel="RTL.Z.nl">'
                '<title>Old</title></programme>')
    return gzip.compress(("".join(body) + "</tv>").encode())


async def test_channels_without_a_guide_get_one_from_the_country_file(app, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    asked = []
    start = time.time() + 600

    async def ripper(request):
        asked.append((request.match_info["f"], request.headers.get("User-Agent")))
        if request.match_info["f"] == "NL1":
            return web.Response(body=_xmltv(start), content_type="application/gzip")
        return web.Response(status=404)
    srv = web.Application()
    srv.router.add_get("/epg_ripper_{f}.xml.gz", ripper)
    server = TestServer(srv)
    await server.start_server()
    monkeypatch.setattr(epg_auto, "BASE", str(server.make_url("/")) + "epg_ripper_{cc}.xml.gz")
    try:
        d = db(stores)
        epg._schema(d)
        rtlz = add_channel(d, "NL: RTL Z FHD", "Netherland - Algemeen")
        rtlz_hd = add_channel(d, "NL: RTL Z HD", "Netherland - Algemeen")
        npo = add_channel(d, "NL: NPO 1 FHD", "Netherland - Algemeen")
        pebble = add_channel(d, "NL: Pebble TV", "Netherland - Kinderen")
        uk = add_channel(d, "UK: BBC One", "United Kingdom - General")
        d.execute("INSERT INTO epg_mappings VALUES (?,?,?,?,?,?,?)", (npo, "tvgids.nl", "npo1", "tvgids.nl:npo1", "NPO 1", 1.0, 1.0))
        d.execute("UPDATE viewers SET favorite_channels=?", (json.dumps([uk]),))     # a UK favourite: UK asked too
        d.commit()
        out = await epg_auto.run(stores["recordings"].path)
        assert out["countries"] == {"NL": 3} and out["programmes"] == 5, out     # (+ the seeded "NL: NPO 1")
        assert sorted(f for f, _ in asked) == ["NL1", "TR1", "UK1"] or sorted(f for f, _ in asked) == ["NL1", "UK1"]
        assert all(ua == "TVProxy EPG" for _, ua in asked)
        maps = {r[0]: (r[1], r[3]) for r in d.execute("SELECT * FROM epg_mappings")}
        assert maps[rtlz] == ("epgshare01:NL1", "epgshare:RTL.Z.nl") and maps[rtlz_hd][1] == "epgshare:RTL.Z.nl"
        assert maps[npo] == ("tvgids.nl", "tvgids.nl:npo1"), "a guide it has stays"
        assert pebble not in maps, "a guide channel without programmes is no match"
        titles = [r[0] for r in d.execute("SELECT title FROM epg_programs WHERE channel_id=? ORDER BY start_at", (rtlz,))]
        assert titles == ["Show 0", "Show 1"], "only the coming days, not the old"
        assert not [r for r in d.execute("SELECT 1 FROM epg_programs WHERE channel_id=?", (npo,))]
    finally:
        await server.close()
