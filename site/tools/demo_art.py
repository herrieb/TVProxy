"""Demo artwork for the screenshots: posters of invented films and channel logo tiles."""
import math, random, sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont
OUT = sys.argv[1]
F = "/mnt/c/Windows/Fonts/"
def font(name, size): return ImageFont.truetype(F + name, size)
POSTERS = [("Midnight Atlas", "#0f2a44", "#f2a65a"), ("Marigold", "#06333a", "#8fe3d6"), ("Moonwake", "#1c2331", "#e8eef5"), ("Meridian", "#3a1606", "#ff9a4d"), ("Mirror Lake", "#0b0b2a", "#9a8cff"), ("Monsoon", "#3b2a06", "#ffd36b"), ("Maple & Smoke", "#2a0b0b", "#ff6b4a"), ("Morning Static", "#202a1a", "#c8e6a0"), ("Salt & Ember", "#0a2236", "#7fd3ff"), ("Static Bloom", "#25082e", "#f2b8a0"), ("Silver Harbour", "#05070f", "#e7c27d"), ("Summer of Glass", "#0d2a1c", "#8af2c4"), ("Saltwater Kings", "#1a1208", "#ffcf7a"), ("Signal Fire", "#2a0a1f", "#ff7ab8"), ("Slow Orbit", "#16181c", "#c9d3e0"), ("Stone Garden", "#071a33", "#5fb0ff")]
def poster(i, title, bg, fg):
    W, H = 400, 600
    r = random.Random(i)
    im = Image.new("RGB", (W, H), bg)
    d = ImageDraw.Draw(im, "RGBA")
    c = tuple(int(fg[k:k+2], 16) for k in (1, 3, 5))
    kind = i % 4
    if kind == 0:   # a big sun / moon
        cx, cy, R = r.randint(120, 280), r.randint(150, 280), r.randint(90, 150)
        for k in range(30, 0, -1):
            d.ellipse((cx-R-k*6, cy-R-k*6, cx+R+k*6, cy+R+k*6), fill=c + (int(5 * (30-k)/30),))
        d.ellipse((cx-R, cy-R, cx+R, cy+R), fill=c + (235,))
    elif kind == 1:  # layered hills
        for k in range(5):
            y0 = 260 + k * 60
            pts = [(x, y0 + 30 * math.sin(x / 70 + k + i)) for x in range(0, W + 20, 20)] + [(W, H), (0, H)]
            d.polygon(pts, fill=c + (40 + k * 40,))
    elif kind == 2:  # stripes of light
        for k in range(9):
            x = r.randint(-100, W)
            d.polygon([(x, 0), (x + 40, 0), (x + 240, H), (x + 200, H)], fill=c + (r.randint(20, 70),))
    else:            # a figure in a doorway
        d.rectangle((130, 140, 270, 470), fill=c + (210,))
        d.ellipse((182, 300, 218, 336), fill=bg)
        d.polygon([(170, 470), (230, 470), (215, 336), (185, 336)], fill=bg)
    im = im.filter(ImageFilter.GaussianBlur(0.6))
    d = ImageDraw.Draw(im, "RGBA")
    d.rectangle((0, H - 210, W, H), fill=(0, 0, 0, 110))
    words, lines, cur = title.upper().split(), [], ""
    f = font("bahnschrift.ttf", 46)
    for w in words:
        t = (cur + " " + w).strip()
        if d.textlength(t, font=f) > W - 60: lines.append(cur); cur = w
        else: cur = t
    lines.append(cur)
    y = H - 60 - 52 * len(lines)
    for ln in lines:
        d.text((30, y), ln, font=f, fill=(255, 255, 255)); y += 52
    d.text((30, H - 42), "A BERRIE TV DEMO FILM", font=font("segoeui.ttf", 15), fill=(255, 255, 255, 170))
    im.save(f"{OUT}/poster-{i}.jpg", quality=88)
CHANNELS = ["Arena 1", "Arena 2", "Arena 4K", "Kick", "Süper", "Eén", "Twee", "News 24", "World", "Cinema", "Cine Max",
            "Nature", "Discover", "Kids Club", "Toons", "Hits", "Jazz", "Travel+", "Laugh", "Haber"]
COL = ["#e52521", "#049cd8", "#ffb000", "#22c55e", "#a855f7", "#f97316", "#14b8a6", "#ef4444", "#3b82f6", "#eab308"]
def logo(i, name):
    W, H = 240, 135
    im = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    col = COL[i % len(COL)]
    d.rounded_rectangle((8, 8, W - 8, H - 8), 22, fill=col)
    f = font("segoeuib.ttf", 40 if len(name) < 8 else 30)
    tw = d.textlength(name, font=f)
    d.text(((W - tw) / 2, H / 2 - 26), name, font=f, fill="white")
    im.save(f"{OUT}/logo-{i}.png")
for i, (t, b, c) in enumerate(POSTERS): poster(i, t, b, c)
for i, n in enumerate(CHANNELS): logo(i, n)
print("ok", len(POSTERS), len(CHANNELS))
