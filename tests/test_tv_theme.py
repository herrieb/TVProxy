"""The TV theme per person (app/family.py: GET/PUT /theme, and "theme" in /profiles)."""
from app import family
from tests.test_today import API, H, app  # noqa: F401


def P(token, pid):
    return {**H(token), "X-Profile": str(pid)}


async def test_the_ten_themes():
    assert len(family.THEMES) == 10 and len(set(family.THEMES)) == 10
    assert family.THEMES[0] == "berrie"
    assert {"psv", "galatasaray"} <= set(family.THEMES)


async def test_each_person_has_their_own_theme(app):  # noqa: F811
    client, stores, data, token = app
    r = await (await client.get(f"{API}/theme", headers=H(token))).json()
    assert r["theme"] == "berrie" and r["themes"] == list(family.THEMES)

    kid = await (await client.post(f"{API}/profiles", headers=H(token),
                                   json={"name": "Noor", "kind": "kid", "max_age": 9})).json()
    assert (await client.put(f"{API}/theme", headers=H(token), json={"theme": "psv"})).status == 200
    # a kid picks their own colours, without the parent PIN, even when one is set
    assert (await client.put(f"{API}/profiles/pin", headers=H(token), json={"pin": "4321"})).status == 200
    r = await client.put(f"{API}/theme", headers=P(token, kid["id"]), json={"theme": "galatasaray"})
    assert r.status == 200 and (await r.json())["theme"] == "galatasaray"

    assert (await (await client.get(f"{API}/theme", headers=H(token))).json())["theme"] == "psv"
    assert (await (await client.get(f"{API}/theme", headers=P(token, kid["id"]))).json())["theme"] == "galatasaray"
    items = (await (await client.get(f"{API}/profiles", headers=H(token))).json())["items"]
    assert {p["id"]: p["theme"] for p in items} == {0: "psv", kid["id"]: "galatasaray"}


async def test_an_unknown_theme_is_refused(app):  # noqa: F811
    client, stores, data, token = app
    for bad in ({"theme": "barcelona"}, {"theme": ""}, {}):
        r = await client.put(f"{API}/theme", headers=H(token), json=bad)
        assert r.status == 422
    assert (await client.put(f"{API}/theme", headers=H(token), data="nope")).status == 400


async def test_renaming_the_main_profile_keeps_its_theme(app):  # noqa: F811
    client, stores, data, token = app
    await client.put(f"{API}/theme", headers=H(token), json={"theme": "noir"})
    r = await client.put(f"{API}/profiles/0", headers=H(token), json={"name": "Papa", "lang": "nl"})
    assert r.status == 200
    me = (await (await client.get(f"{API}/profiles", headers=H(token))).json())["items"][0]
    assert me["name"] == "Papa" and me["lang"] == "nl" and me["theme"] == "noir"
