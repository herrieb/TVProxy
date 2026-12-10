"""Backgrounds of the ten TV themes (webos/app/css/themes.css), rendered with numpy.

    python3 deploy/brand/themes.py            # all of them
    python3 deploy/brand/themes.py psv noir   # only these

Renders at 3840x2160 and writes webos/app/img/themes/<id>@2x.jpg (4K, for a TV whose
graphics plane runs at device pixel ratio 2), <id>.jpg (1920x1080) and <id>-card.jpg
(480x270, the preview in Settings > Theme). themes.css picks one with image-set(). Deterministic: the same
seed gives the same picture, so a rebuild does not change the files.

Every picture is: a base gradient, a lit "silk" height field (diffuse + a metallic
specular highlight), the theme's own motif (stripes, aurora, caustics, ...), soft
bokeh lights, a vignette and fine grain. The left 124 px (the menu rail) and the
centre stay calm and dark enough for white text on glass panels.

The club themes use the clubs' colours and stripe patterns only, never a crest or
a logo.
"""
from __future__ import annotations

import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter

W, H = 3840, 2160
SC = W / 1920                                         # pixel sizes below are given for 1080p
OUT = Path(__file__).resolve().parents[2] / "webos" / "app" / "img" / "themes"

Y, X = np.mgrid[0:H, 0:W].astype(np.float32)
U, V = X / W, Y / H                                   # 0..1


def rgb(hexs: str) -> np.ndarray:
    hexs = hexs.lstrip("#")
    return np.array([int(hexs[i:i + 2], 16) / 255 for i in (0, 2, 4)], np.float32)


def lerp(a, b, t):
    return a + (b - a) * t[..., None]


def gradient(stops: list[tuple[float, str]], t: np.ndarray) -> np.ndarray:
    """Colour ramp over t (0..1)."""
    t = np.clip(t, 0, 1)
    out = np.zeros(t.shape + (3,), np.float32)
    for (p0, c0), (p1, c1) in zip(stops, stops[1:]):
        m = (t >= p0) & (t <= p1)
        k = ((t - p0) / max(p1 - p0, 1e-6))[m]
        out[m] = rgb(c0) + (rgb(c1) - rgb(c0)) * k[:, None]
    return out


def smooth(x):
    x = np.clip(x, 0, 1)
    return x * x * (3 - 2 * x)


def blur(img: np.ndarray, radius: float) -> np.ndarray:
    pil = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8))
    return np.asarray(pil.filter(ImageFilter.GaussianBlur(radius)), np.float32) / 255


def silk(angle: float, freq: float, warp: float, seed: int, octaves: int = 3) -> tuple[np.ndarray, np.ndarray]:
    """(height, specular) of a draped satin sheet."""
    rng = np.random.default_rng(seed)
    a = np.deg2rad(angle)
    d = U * np.cos(a) * W / H + V * np.sin(a)
    q = -U * np.sin(a) * W / H + V * np.cos(a)
    h = np.zeros_like(U)
    for o in range(octaves):
        f = freq * (1.9 ** o)
        ph = rng.uniform(0, 6.28, 3)
        w = warp * (np.sin(q * 3.1 * (o + 1) + ph[0]) + 0.6 * np.sin(q * 7.3 + d * 2.0 + ph[1]))
        h += np.sin(d * f + w + ph[2]) / (1.8 ** o)
    h /= 1.9
    gy, gx = np.gradient(h)
    nx, ny = -gx * 260 * SC, -gy * 260 * SC
    nz = np.ones_like(h)
    n = np.sqrt(nx * nx + ny * ny + nz * nz)
    nx, ny, nz = nx / n, ny / n, nz / n
    lx, ly, lz = -0.45, -0.55, 0.70                    # light from the top left
    hx, hy, hz = lx, ly, lz + 1
    hn = np.sqrt(hx * hx + hy * hy + hz * hz)
    spec = np.clip((nx * hx + ny * hy + nz * hz) / hn, 0, 1) ** 60
    diff = np.clip(nx * lx + ny * ly + nz * lz, 0, 1)
    return diff, spec


def bokeh(seed: int, n: int, colours: list[str], region=(0, 1, 0, 1), size=(18, 70), alpha=(.08, .35)) -> np.ndarray:
    rng = np.random.default_rng(seed)
    size = (size[0] * SC, size[1] * SC)
    layer = np.zeros((H, W, 3), np.float32)
    for _ in range(n):
        cx = rng.uniform(region[0], region[1]) * W
        cy = rng.uniform(region[2], region[3]) * H
        r = rng.uniform(*size)
        col = rgb(colours[rng.integers(len(colours))]) * rng.uniform(*alpha)
        x0, x1 = int(max(cx - r - 2, 0)), int(min(cx + r + 2, W))
        y0, y1 = int(max(cy - r - 2, 0)), int(min(cy + r + 2, H))
        if x0 >= x1 or y0 >= y1:
            continue
        dist = np.sqrt((X[y0:y1, x0:x1] - cx) ** 2 + (Y[y0:y1, x0:x1] - cy) ** 2)
        disc = np.clip(r - dist, 0, 1.5 * SC) / (1.5 * SC)
        ring = np.exp(-((dist - r * .92) ** 2) / (2 * (r * .05) ** 2)) * .35     # the bright rim of a lens bokeh
        layer[y0:y1, x0:x1] += (disc * .75 + ring * disc.clip(0, 1))[..., None] * col
    return blur(layer, 2.2 * SC)


def glow(cx, cy, rx, ry, colour: str, strength: float) -> np.ndarray:
    d = ((U - cx) / rx) ** 2 + ((V - cy) / ry) ** 2
    return np.exp(-d)[..., None] * rgb(colour) * strength


def vignette(img, strength=.55, calm_left=True):
    d = np.sqrt(((U - .55) / .75) ** 2 + ((V - .5) / .62) ** 2)
    img = img * (1 - strength * smooth(d - .35))[..., None]
    if calm_left:                                      # the menu rail
        img = img * (1 - .35 * np.clip(1 - U * 1920 / 260, 0, 1))[..., None]
    return img


def grain(img, seed, amount=.018):
    rng = np.random.default_rng(seed)
    return img + rng.normal(0, amount, (H, W, 1)).astype(np.float32)


def screen(a, b):
    return 1 - (1 - a) * (1 - b)


def satin(base, diff, spec, tint: str, sheen: str, depth=.55, shine=.9):
    """Light a base colour as satin: darker in the folds, a metallic highlight on the ridges."""
    lit = base * (1 - depth + depth * diff[..., None] * 1.25) * rgb(tint)
    return screen(lit, spec[..., None] * rgb(sheen) * shine)


# ---- the themes --------------------------------------------------------------------------------

def berrie():
    t = (U * .6 + V * .4)
    base = gradient([(0, "#141b30"), (1, "#070b16")], t)
    diff, spec = silk(28, 9, 1.4, 11)
    img = satin(base, diff, spec, "#ffffff", "#7fd3ff", .45, .35)
    img += glow(.24, .30, .38, .30, "#e52521", .55) + glow(.76, .72, .45, .32, "#049cd8", .6)
    img += bokeh(12, 22, ["#ff6b5e", "#7fd3ff"], (.3, 1, 0, 1), (8, 30), (.05, .18))
    return img


def psv():
    """Red and white: the shirt's vertical stripes as lit satin, under floodlights."""
    base = gradient([(0, "#2a0306"), (.55, "#14020a"), (1, "#050105")], V * .8 + U * .2)
    diff, spec = silk(8, 6, .55, 21)
    # broad red and white stripes, leaning slightly, fading into the dark at the bottom left
    s = U * 7.0 + V * .55 + .08 * np.sin(V * 5 + U * 2)
    stripe = smooth((np.sin(s * np.pi) * .5 + .5 - .5) * 6 + .5)          # 0 red, 1 white
    cloth = lerp(rgb("#d6001c")[None, None, :] * np.ones((H, W, 1), np.float32),
                 rgb("#f4f1ee")[None, None, :] * np.ones((H, W, 1), np.float32), stripe)
    reveal = smooth((U - .18) * 1.6) * smooth((1 - V) * 1.4 + U * .6 - .25)
    reveal = reveal * .85
    lit = cloth * (.35 + .75 * diff[..., None])
    img = lerp(base, lit, reveal)
    img = screen(img, (spec * reveal)[..., None] * rgb("#ffffff") * .55)
    img *= (.55 + .45 * (1 - V * .7))[..., None]
    # floodlights over the top edge and their haze
    for cx in (.42, .63, .84):
        img += glow(cx, -.04, .05, .07, "#ffffff", .9) + glow(cx, .05, .16, .22, "#ffe9e9", .18)
    img += bokeh(23, 55, ["#ffffff", "#ff4d5e", "#ffd6d6"], (.3, 1, 0, .45), (8, 34), (.08, .30))
    img += glow(.85, .85, .30, .25, "#d6001c", .25)
    return img


def galatasaray():
    """Yellow and red: the two halves as gold and crimson silk meeting on a diagonal."""
    t = U * .55 + V * .45
    split = smooth((U * 1.0 - V * .55 - .22 + .06 * np.sin(V * 6 + U * 3)) * 5)   # 0 red side, 1 gold side
    diff, spec = silk(-32, 7.5, 1.1, 31)
    red = gradient([(0, "#5a0510"), (.5, "#a90432"), (1, "#3a0208")], 1 - t)
    gold = gradient([(0, "#7a4a00"), (.5, "#fdb912"), (1, "#8a5a00")], t)
    base = lerp(red, gold, split)
    img = satin(base, diff, spec, "#ffffff", "#fff2c0", .6, .95)
    # a seam of light where the colours meet
    seam = np.exp(-((split - .5) ** 2) / .012)
    img = screen(img, seam[..., None] * rgb("#ffd36b") * .35)
    img = img * (.35 + .65 * smooth(U * 1.4))[..., None]             # calm under the menu and the titles
    img += bokeh(32, 70, ["#ffd36b", "#fff0b3", "#ff6a3d"], (.35, 1, 0, 1), (4, 22), (.10, .45))   # gold dust
    img += glow(.80, .25, .30, .25, "#fdb912", .18)
    return img


def noir():
    """Black satin with fine gold threads."""
    base = gradient([(0, "#0c0b09"), (1, "#030303")], V * .6 + U * .4)
    diff, spec = silk(-20, 6.5, .9, 41, 3)
    img = satin(base + .05, diff, spec, "#ffffff", "#e7c27d", .8, .55)
    threads = np.zeros_like(U)
    for i, (k, ph) in enumerate(((9, .3), (13, 1.7), (17, 2.9))):
        line = V - (.35 + .12 * i) - .14 * np.sin(U * k * .5 + ph) - .05 * np.sin(U * k * 1.3)
        threads += np.exp(-(line ** 2) / 2.2e-6) * smooth(U * 2 - .2)
    img = screen(img, blur(threads[..., None] * rgb("#f2cf86"), .8 * SC) * .9)
    img += blur(threads[..., None] * rgb("#d4a24c"), 9 * SC) * .9
    img += bokeh(42, 16, ["#e7c27d", "#fff0cc"], (.45, 1, 0, 1), (5, 20), (.04, .16))
    return img


def aurora():
    """Northern lights over a still night: green and violet curtains, stars."""
    base = gradient([(0, "#020613"), (.6, "#05112a"), (1, "#0a1d3a")], 1 - V)
    rng = np.random.default_rng(51)
    img = base.copy()
    for i, (col, cy, amp, k, w) in enumerate((("#36f2a2", .34, .10, 3.2, .05), ("#2bd4c9", .42, .08, 4.1, .04),
                                              ("#9a6bff", .26, .07, 2.6, .045), ("#d36bff", .20, .05, 3.7, .03))):
        ph = rng.uniform(0, 6.28)
        centre = cy + amp * np.sin(U * k + ph) + .03 * np.sin(U * k * 3.3 + ph * 2)
        band = np.exp(-((V - centre) ** 2) / (2 * w * w))
        n1 = np.sin(U * 61 + 4 * np.sin(U * 7 + ph)) * np.sin(U * 23 + ph * 3)
        rays = .6 + .4 * blur(np.repeat(((n1 * .5 + .5) ** 2)[..., None], 3, 2), 3 * SC)[..., 0]  # uneven folds
        rays = rays * (.35 + .65 * smooth(np.sin(U * 2.2 + ph * 1.7) * .5 + .55))          # brighter and fainter parts
        tail = np.clip((centre - V) / .25 + 1, 0, 1) * np.exp(-np.clip(centre - V, 0, None) / .18)
        img += (band * .9 + tail * band.max() * .0 + np.exp(-np.clip(centre - V, 0, None) / .12) * smooth((centre - V) / .03 + .5) * .3)[..., None] * rays[..., None] * rgb(col) * .55
    stars = np.zeros((H, W, 1), np.float32)
    ys, xs = rng.integers(0, int(H * .7), 1100), rng.integers(0, W, 1100)
    stars[ys, xs, 0] = rng.uniform(.3, 1, 1100)
    img += blur(np.repeat(stars, 3, 2), .7 * SC) * 2.2
    # a dark ridge at the bottom
    ridge = V > .86 + .04 * np.sin(U * 5) + .02 * np.sin(U * 17)
    img[ridge] = img[ridge] * .12
    return img


def ocean():
    """Deep water: light caustics from above, fading into the blue dark."""
    base = gradient([(0, "#03111f"), (.5, "#04243f"), (1, "#0a4a6e")], 1 - V * .9)
    rng = np.random.default_rng(61)
    c = np.zeros_like(U)
    for k in range(4):
        a, f = rng.uniform(0, 6.28), 22 + k * 9
        c += np.sin((U * np.cos(a) * 1.78 + V * np.sin(a)) * f + 2.5 * np.sin((U * 1.78 * np.sin(a) - V * np.cos(a)) * f * .5))
    caustic = np.clip(1 - np.abs(c) / 1.2, 0, 1) ** 9
    caustic = blur(np.repeat(caustic[..., None], 3, 2), 1.4 * SC)[..., 0] * (1 - V) ** 1.6
    diff, spec = silk(75, 5, 2.0, 62)
    img = satin(base, diff, spec, "#ffffff", "#9ff0ff", .35, .45)
    img += caustic[..., None] * rgb("#7fe6ff") * .3
    rays = np.clip(np.sin((U * 1.78 - V * .35) * 14) * .5 + .5, 0, 1) ** 8 * (1 - V) * smooth(U * 2)
    img += blur(np.repeat(rays[..., None], 3, 2), 14 * SC) * rgb("#bff6ff") * .28
    img += bokeh(63, 45, ["#bff6ff", "#7fe6ff"], (.3, 1, .2, 1), (3, 12), (.15, .5))           # bubbles
    return img


def sunset():
    """Dusk: a warm sun low on the right, layered silk dunes in magenta and amber."""
    sky = gradient([(0, "#1a0b2e"), (.45, "#5b1a4a"), (.75, "#c2410c"), (1, "#f59e0b")], V * 1.05 + (U - .7) * .1)
    img = sky + glow(.78, .62, .16, .2, "#ffd18a", .9) + glow(.78, .62, .45, .35, "#ff7a45", .35)
    for i, (col, y0, amp, k) in enumerate((("#7a1d4f", .66, .05, 3.0), ("#4a1238", .74, .045, 4.2),
                                           ("#2a0a24", .83, .04, 5.1), ("#13061a", .92, .03, 6.3))):
        edge = y0 + amp * np.sin(U * k + i) + .015 * np.sin(U * k * 4.1 + i * 2)
        m = smooth((V - edge) * 160)
        shade = gradient([(0, col), (1, "#0a0410")], np.clip((V - edge) * 4, 0, 1))
        rim = np.exp(-((V - edge) ** 2) / 1.2e-5) * .55
        img = lerp(img, shade + rim[..., None] * rgb("#ffb46b"), m)
    img += bokeh(71, 25, ["#ffd18a", "#ff9f6b"], (.45, 1, .2, .7), (10, 40), (.05, .18))
    img = img * (.55 + .45 * smooth(U * 1.6))[..., None]
    return img


def emerald():
    """Emerald silk with a soft golden light."""
    base = gradient([(0, "#03140d"), (.6, "#062b1d"), (1, "#0b3d2a")], U * .5 + (1 - V) * .5)
    diff, spec = silk(38, 7, 1.0, 81, 3)
    img = satin(base, diff, spec, "#e9fff4", "#e6d08a", .65, .6)
    img += glow(.80, .22, .35, .30, "#2ee59d", .22) + glow(.70, .85, .40, .25, "#d4b45a", .14)
    img += bokeh(82, 18, ["#e6d08a", "#8af2c4"], (.4, 1, 0, 1), (6, 24), (.04, .16))
    return img


def velvet():
    """Royal purple velvet with rose-gold sheen."""
    base = gradient([(0, "#12051f"), (.5, "#2a0b45"), (1, "#3d1160")], U * .6 + (1 - V) * .4)
    diff, spec = silk(-48, 7.5, 1.1, 91, 3)
    img = satin(base, diff, spec, "#ffffff", "#f2b8a0", .7, .55)
    pile = blur(np.random.default_rng(92).random((H, W, 1)).repeat(3, 2).astype(np.float32), .6 * SC)
    img *= (.92 + .16 * pile)                                           # the pile of the velvet
    img += glow(.82, .3, .3, .3, "#b46bff", .22) + glow(.65, .8, .35, .25, "#f2b8a0", .12)
    img += bokeh(93, 16, ["#f2b8a0", "#d9a6ff"], (.4, 1, 0, 1), (6, 26), (.04, .15))
    return img


def graphite():
    """Brushed dark metal, quiet and neutral."""
    base = gradient([(0, "#1b1d21"), (1, "#0b0c0e")], V * .7 + U * .3)
    rng = np.random.default_rng(101)
    streaks = rng.normal(0, 1, (H, 1)).astype(np.float32) * np.ones((1, W), np.float32)
    streaks = blur(np.repeat(((streaks * .5 + .5) * .1)[..., None], 3, 2), .5 * SC)
    img = base + (streaks - .05) * .35
    sheen = np.exp(-((U * 1.78 - V * .9 - 1.0) ** 2) / .08)                 # one soft diagonal reflection
    img += sheen[..., None] * rgb("#c9d3e0") * .10
    img += glow(.85, .12, .35, .25, "#9fb4cc", .10)
    return img


THEMES = {"berrie": berrie, "psv": psv, "galatasaray": galatasaray, "noir": noir, "aurora": aurora,
          "ocean": ocean, "sunset": sunset, "emerald": emerald, "velvet": velvet, "graphite": graphite}


def render(name: str) -> None:
    img = THEMES[name]()
    img = vignette(img, .5)
    img = grain(img, sum(map(ord, name)))          # stable across runs
    pil = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8))
    OUT.mkdir(parents=True, exist_ok=True)
    pil.save(OUT / f"{name}@2x.jpg", quality=82, optimize=True, progressive=True)
    pil.resize((1920, 1080), Image.LANCZOS).save(OUT / f"{name}.jpg", quality=86, optimize=True, progressive=True)
    pil.resize((480, 270), Image.LANCZOS).save(OUT / f"{name}-card.jpg", quality=86, optimize=True)
    kb = lambda f: (OUT / f).stat().st_size // 1024
    print(f"{name:12s} 4K {kb(f'{name}@2x.jpg'):5d} KB   1080p {kb(f'{name}.jpg'):4d} KB")


if __name__ == "__main__":
    for n in sys.argv[1:] or list(THEMES):
        render(n)
