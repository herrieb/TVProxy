"""How channel groups are shown. The database keeps the provider's group name (a provider sync rewrites it and
the admin filters match on it); playlists and the apps show the nicer name."""
from __future__ import annotations

import re

_RENAMES = [
    (re.compile(r"^Netherlands?(?=\s*-|\s*$)", re.I), "Nederland"),     # "Netherland - Sport" -> "Nederland - Sport"
]


def display_group(name: str | None, default: str = "") -> str:
    name = name or default
    for pattern, new in _RENAMES:
        name = pattern.sub(new, name)
    return name
