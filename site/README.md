# The Berrie TV website

Plain HTML and CSS, no build step:

| File | What |
|---|---|
| `index.html` | The landing page: the TV with its themes, features, apps, security, download |
| `setup.html` | The setup guide: install, first run, Cloudflare Tunnel, the apps, updating, problems |
| `/apps` (no file) | "Get Berrie TV": made by the server (`app/site_apps.py`) with the versions it has published, the QR code of `/dl` (`app/qr.py`), no JavaScript, no external requests |
| `style.css` | Shared styles (the plan is in the comment at the top) |
| `img/` | Screenshots (WebP) and the logo |
| `tools/` | The scripts that make the screenshots |

Open `index.html` in a browser to look at it, or serve the folder:
`python3 -m http.server 8095 --directory site`.

## Keep it current

**Big changes also update the website** (HANDOVER rule 10): a new feature,
screen, theme, platform or setup step changes these pages in the same piece of
work. A change to `deploy/install.sh` or `app/setup.py` always changes
`setup.html` in the same commit. Check every claim on the page against the app:
the site only promises what the code does.

## The screenshots

They are of the real webOS app (`webos/app`) at 1920×1080 in Chromium, with a
demo dataset (invented channels, films and people) instead of a server. Run
them on the workstation, never on srv01 or the Pi (HANDOVER rule 4).

```bash
cd site/tools && npm install playwright && npx playwright install chromium
python3 demo_art.py demo                         # posters and channel logos (Pillow)
node shoot.js ../.. out demo                     # the TV screens: out/<name>.png
ONLY=films-velvet node shoot.js ../.. out demo   # only some
python3 render_setup.py && node shoot_setup.js  # the setup pages: setup/*.png
```

Then convert the ones the pages use to WebP in `img/` (full size and a
960-wide `-sm` copy for the themes strip), e.g. with Pillow:
`Image.open(p).convert("RGB").save(q, quality=82, method=6)`.

The fonts in the screenshots are Segoe UI from Windows (`/mnt/c/Windows/Fonts`);
on another machine change `FONT_CSS` in `shoot.js`.
