"""What Berrie learned about a person, and how a film fits it (app/taste_match.py).

Between the films someone liked we look for what they have in common, and the same between the
films they refused: a film that is like the ones they liked counts up, a film that is like the ones
they refused counts down. What they *said* (the notes, the Talk to Berrie) weighs more than the
votes: a note is an instruction, an upvote is only a hint.
"""
from __future__ import annotations

import re

# how much a shared part counts (the weights are relative)
W_GENRES = 3.0        # the genres
W_PEOPLE = 2.5        # the director and the cast
W_DECADE = 1.0        # the decade
W_LANG = 1.0          # the language
W_WORDS = 1.5         # the words of the description
W_RUNTIME = 0.5       # the length
TOTAL_W = W_GENRES + W_PEOPLE + W_DECADE + W_LANG + W_WORDS + W_RUNTIME

# the words of a description that say nothing about the film
STOP = {"the", "and", "for", "with", "that", "this", "from", "his", "her", "they", "them", "have", "has",
        "had", "was", "were", "are", "but", "not", "who", "what", "when", "where", "into", "about",
        "after", "before", "more", "most", "some", "than", "then", "out", "off", "over", "under",
        "again", "film", "movie", "story", "world", "life", "year", "years", "time", "day", "night",
        "man", "woman", "one", "two", "will", "can", "get", "make", "made", "goes", "going", "only",
        "also", "back", "way", "well", "new", "old", "own", "part", "both", "each", "she", "him",
        "they're", "he's", "she's", "it's", "who's", "tries", "tried", "begins", "becomes", "seeks"}


def words(text: str) -> set[str]:
    """The words of a description that say something about the film."""
    return {w for w in re.findall(r"[a-z][a-z'-]{2,}", (text or "").lower()) if w not in STOP}


def attrs(det: dict | None = None, *, genres=None, year=None, overview=None, language=None,
          runtime=None) -> dict:
    """What a film is made of: the genres, the people, the decade, the language, the words of the
    description and the length. The details (TMDB) give the most; the list data the rest."""
    det = det or {}
    gs = det.get("genre_ids") or genres or []
    out_g = set()
    for g in gs:
        try:
            out_g.add(int(g))
        except (TypeError, ValueError):
            pass
    people = set()
    if det.get("director"):
        people |= {p.strip().casefold() for p in str(det["director"]).split(",") if p.strip()}
    for c in det.get("cast") or []:
        people.add(str(c).strip().casefold())
    try:
        decade = (int(det.get("year") or year or 0) // 10) * 10
    except (TypeError, ValueError):
        decade = 0
    text = " ".join(str(x) for x in (overview, det.get("overview"), det.get("tagline")) if x)
    try:
        minutes = int(det.get("runtime") or runtime or 0)
    except (TypeError, ValueError):
        minutes = 0
    return {"genres": out_g, "people": people, "decade": decade,
            "language": (det.get("language") or language or ""), "words": words(text), "runtime": minutes}


def similarity(a: dict, b: dict, strong: bool = False) -> float:
    """0..1: how much two films have in common (the genres, the people, the decade, the language,
    the words of the description and the length). strong: only the parts that say what the film is
    (the genres, the people, the words): the decade and the language are too coarse to refuse a film on."""
    score = 0.0
    ga, gb = a.get("genres") or set(), b.get("genres") or set()
    if ga and gb:
        score += W_GENRES * len(ga & gb) / len(ga | gb)
    pa, pb = a.get("people") or set(), b.get("people") or set()
    if pa and pb:
        score += W_PEOPLE * len(pa & pb) / len(pa | pb)
    if not strong:
        if a.get("decade") and b.get("decade"):
            gap = abs(int(a["decade"]) - int(b["decade"]))
            if gap == 0:
                score += W_DECADE
            elif gap <= 10:                  # the decade next to it counts half
                score += W_DECADE * 0.5
        if a.get("language") and a.get("language") == b.get("language"):
            score += W_LANG
    wa, wb = a.get("words") or set(), b.get("words") or set()
    if wa and wb:
        score += W_WORDS * len(wa & wb) / min(len(wa), len(wb))
    ra, rb = a.get("runtime") or 0, b.get("runtime") or 0
    if ra and rb and not strong:
        score += W_RUNTIME * max(0.0, 1.0 - abs(ra - rb) / 60.0)
    total = (W_GENRES + W_PEOPLE + W_WORDS) if strong else TOTAL_W
    return max(0.0, min(1.0, score / total))


def details_of(dets: dict, tmdb_id: int) -> dict:
    """The details of a film from the TMDB cache (the English ones, or any)."""
    return dets.get((str(tmdb_id), "en")) or dets.get((str(tmdb_id), "")) or {}


def learned(db, vs: list[dict]) -> dict:
    """What the person learned from the votes: the films they liked and the films they refused,
    with what those films are made of (the details when they are known)."""
    from . import tmdb
    dets = tmdb.bulk(db, "details")
    like, dislike = [], []
    for v in vs:
        if v.get("vote") == 0:
            continue
        a = attrs(details_of(dets, v["id"]), genres=v.get("genres"), year=v.get("year"))
        if v["vote"] > 0:
            like.append(a)
            if v["vote"] == 2:              # a super like counts twice
                like.append(a)
        else:
            dislike.append(a)
    return {"like": like, "dislike": dislike}


def refused(c: dict, learned_: dict | None, det: dict | None = None) -> bool:
    """Is this film like one of the films they refused? (the same genres, the same people, the
    same kind of story)"""
    if not learned_ or not learned_.get("dislike"):
        return False
    a = attrs(det, genres=c.get("genres"), year=c.get("year"), overview=c.get("overview"),
              language=c.get("language"), runtime=c.get("runtime"))
    return max((similarity(a, b, strong=True) for b in learned_["dislike"]), default=0.0) >= 0.4


def fit(c: dict, learned_: dict | None, det: dict | None = None) -> float:
    """How much a candidate fits what the person liked (up), minus what they refused (down)."""
    if not learned_:
        return 0.0
    a = attrs(det, genres=c.get("genres"), year=c.get("year"), overview=c.get("overview"),
              language=c.get("language"), runtime=c.get("runtime"))
    up = max((similarity(a, b) for b in learned_.get("like") or []), default=0.0)
    down = max((similarity(a, b, strong=True) for b in learned_.get("dislike") or []), default=0.0)
    return up - down
