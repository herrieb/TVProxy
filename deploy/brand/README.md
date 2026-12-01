# Berrie TV logo

A TV with a raspberry on its screen, in the app colours (red #e52521, blue #049cd8, dark #0d1220).

- `gen.py` writes `berrie-icon.svg` (the app icon: tile with glows) and `berrie-mark.svg` (the set alone).
- `mono.svg`: the white version (Android themed icon, notifications).
- `splash.svg` (webOS start screen) and `banner.svg` (Android TV banner) place `mark512.png` next to the name;
  give that image a full `file://` path before rendering (cairosvg resolves it from `/`).
- `assets.py` renders every size into the apps: webOS icons and splash, Android adaptive icon
  (`drawable-nodpi/ic_bg|ic_fg|ic_mono.png`) and banner, desktop `icon.png` and Windows `tvproxy.ico`,
  and the website favicon (`app/static`).

Render with cairosvg (`pip install cairosvg` in a venv) and Pillow.
