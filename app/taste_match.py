"""What Berrie learned about a person, and how a film fits it (app/taste_match.py).

Between the films someone liked we look for what they have in common, and the same between the
films they refused: a film that is like the ones they liked counts up, a film that is like the ones
they refused counts down. What they *said* (the notes, the Talk to Berrie) weighs more than the
votes: a note is an instruction, an upvote is only a hint.

The films come from the table of app/films.py: the genres are a bit mask, the people and the
topic words are ids, so comparing two films is a handful of integer operations and not a set of
strings. That is what makes it fast on the Pi.
"""
from __future__ import annotations

from . import films as films_mod

# how much a shared part counts (the weights are relative)
W_GENRES = 3.0        # the genres
W_PEOPLE = 2.5        # the director and the cast
W_DECADE = 1.0        # the decade
W_LANG = 1.0          # the language
W_WORDS = 1.5         # the words of the description (the topics)
W_RUNTIME = 0.5       # the length
TOTAL_W = W_GENRES + W_PEOPLE + W_DECADE + W_LANG + W_WORDS + W_RUNTIME


def _ids(text: str) -> set[int]:
    """'12,34,56' -> {12, 34, 56} (empty for a film without them)."""
    if not text:
        return set()
    out = set()
    for part in text.split(","):
        part = part.strip()
        if part:
            try:
                out.add(int(part))
            except ValueError:
                pass
    return out


def attrs(row: dict) -> dict:
    """What a film is made of, in numbers: the genres (a mask), the people, the decade, the
    language, the words and the length."""
    return {
        "genres": int(row.get("genre_mask") or 0),
        "people": _ids(row.get("people") or ""),
        "decade": int(row.get("decade") or 0),
        "lang": int(row.get("lang") or 0),
        "words": _ids(row.get("words") or ""),
        "runtime": int(row.get("runtime") or 0),
    }


def similarity(a: dict, b: dict, strong: bool = False) -> float:
    """0..1: how much two films have in common (the genres, the people, the decade, the
    language, the topic words and the length). strong: only the parts that say what the film is
    (the genres, the people, the words): the decade and the language are too coarse to refuse a
    film on."""
    score = 0.0
    ga, gb = a["genres"], b["genres"]
    if ga and gb:
        score += W_GENRES * films_mod.jaccard(ga, gb)
    pa, pb = a["people"], b["people"]
    if pa and pb:
        score += W_PEOPLE * (len(pa & pb) / len(pa | pb))
    if not strong:
        if a["decade"] and b["decade"]:
            gap = abs(a["decade"] - b["decade"])
            if gap == 0:
                score += W_DECADE
            elif gap <= 10:                  # the decade next to it counts half
                score += W_DECADE * 0.5
        if a["lang"] and a["lang"] == b["lang"]:
            score += W_LANG
    wa, wb = a["words"], b["words"]
    if wa and wb:
        score += W_WORDS * (len(wa & wb) / min(len(wa), len(wb)))
    ra, rb = a["runtime"], b["runtime"]
    if ra and rb and not strong:
        score += W_RUNTIME * max(0.0, 1.0 - abs(ra - rb) / 60.0)
    total = (W_GENRES + W_PEOPLE + W_WORDS) if strong else TOTAL_W
    return max(0.0, min(1.0, score / total))


def learned(db, vs: list[dict]) -> dict:
    """What the person learned from the votes: the films they liked and the films they refused,
    with what those films are made of (from the table of app/films.py)."""
    like, dislike = [], []
    for v in vs:
        if v.get("vote") == 0:
            continue
        row = films_mod.row(db, v["id"]) or {}
        a = attrs(row)
        if v["vote"] > 0:
            like.append(a)
            if v["vote"] == 2:              # a super like counts twice
                like.append(a)
        else:
            dislike.append(a)
    return {"like": like, "dislike": dislike}


def fit(c: dict, learned_: dict | None, row: dict | None = None) -> float:
    """How much a candidate fits what the person liked (up), minus what they refused (down)."""
    if not learned_:
        return 0.0
    a = attrs(row or {})
    up = max((similarity(a, b) for b in learned_.get("like") or []), default=0.0)
    down = max((similarity(a, b, strong=True) for b in learned_.get("dislike") or []), default=0.0)
    return up - down


def refused(c: dict, learned_: dict | None, row: dict | None = None) -> bool:
    """Is this film like one of the films they refused?"""
    if not learned_ or not learned_.get("dislike"):
        return False
    a = attrs(row or {})
    return max((similarity(a, b, strong=True) for b in learned_["dislike"]), default=0.0) >= 0.4
