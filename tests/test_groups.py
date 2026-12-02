from app.groups import display_group
from app.streaming import generate_user_m3u


def test_netherland_groups_are_shown_as_nederland():
    assert display_group("Netherland - Sport") == "Nederland - Sport"
    assert display_group("Netherland - Documentaires en Lifestyle") == "Nederland - Documentaires en Lifestyle"
    assert display_group("Netherlands") == "Nederland"
    assert display_group("Belgium - DAZN NL") == "Belgium - DAZN NL"
    assert display_group("Movies: NL - Kids") == "Movies: NL - Kids"
    assert display_group("", "Other") == "Other" and display_group(None, "TVProxy") == "TVProxy"


def test_the_m3u_playlist_says_nederland():
    m3u = generate_user_m3u("https://tv.example", [{"slug": "nl-npo-1", "display_name": "NL: NPO 1",
                                                     "description": "Netherland - Algemeen", "enabled": 1}], "tok")
    assert 'group-title="Nederland - Algemeen"' in m3u and "Netherland" not in m3u
