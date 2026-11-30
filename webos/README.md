# TVProxy for LG webOS

The TV app for LG webOS TVs (built for webOS 6, the 2021 models such as the
75UP77006LB; its browser engine is Chrome 79). An HTML/JavaScript app, because
that is what webOS runs; it talks to the same App API as the Android and
desktop apps (`/api/app/v1`). The video is the TV's own player (`<video>`),
which plays the MPEG-TS streams and AC-3 sound in hardware.

- `app/`: the app itself (`appinfo.json`, `index.html`, `css/`, `js/`)
  - `js/logic.js`: the logic without a screen (channel grouping, search, sources)
  - `js/nav.js`: remote control navigation (arrows move the focus, OK presses)
  - `js/app.js`: the screens, the player, reminders, error reports
- `scripts/check-compat.js`: fails the build when the code uses anything newer
  than Chrome 79 (`?.`, `??`, flexbox `gap`, …)
- `test/`: `logic.test.js` (the logic) and `app.smoke.test.js`: the whole app in
  jsdom (a simulated browser in node, nothing is drawn) against the real API
  answers of the server's contract test, through every screen.

What it does: sign in; live TV with favourites, groups and now/next; the
**red button** on a channel: favourite, record now, guide, another quality,
hide the group; the guide per channel and day, as a **grid** of the favourites
or a group (now − 30 min to + 8 h), and **search** (7 days); record and
**remind me** (a notice when it starts, while the app is open); recordings with
jump points and resume; upcoming with cancel / skip / watch live; the warning
5 minutes before a recording (watch & record / cancel); settings: quality,
start on the last channel, channel groups, reminders, error reports.

Remote: CH+/CH− or ▲▼ zap · OK channel list · number keys jump · red: options
(quality, record now, favourite, sound) · ◀▶ 10 s back / 30 s forward in
recordings (⏪⏩ 30/60 s) · Back stops / goes back.

Not possible for a sideloaded app: downloads to a USB stick (needs system
permissions LG only gives to store apps) and notifications while the app is
closed.

## Server requirements

The App API must have the signed media links (`GET /media-link`, for playing
recordings from the Pi: `<video>` cannot send a token header) and CORS (the app
runs from `file://`). Both are in commit `03a7939`.

## Build

```bash
cd webos
npm install            # LG's webOS CLI (@webos-tools/cli), once
npm run package        # compatibility check, then dist/uk.berrie.tvproxy_<version>_all.ipk
```

## Install on the TV (developer mode)

An app outside the LG Content Store needs the TV's developer mode:

1. Create a free account at <https://webostv.developer.lge.com> ("Sign in").
2. On the TV, install **Developer Mode** from the LG Content Store, open it and
   sign in with that account.
3. Switch on **Dev Mode Status** (the TV restarts), open the app again and
   switch on **Key Server**. Note the TV's IP address and the passphrase shown.
4. On the computer that builds the app (srv01 is on the same network):
   ```bash
   cd webos
   npx ares-setup-device -a tv -i "host=<TV IP>" -i "port=9922" -i "username=prisoner"
   npx ares-novacom --device tv --getkey      # asks for the passphrase from step 3
   npm run install-tv && npm run launch-tv
   ```
   The app then appears among the TV's apps as **TVProxy**.

**Developer mode switches itself off after 50 hours** (and with it the
sideloaded app stops working) unless it is extended: the Developer Mode app on
the TV has an "Extend" button. It can be extended automatically with a daily
request to LG with the TV's session token; that is not set up.

## Update

Build a new version (raise `version` in `app/appinfo.json`), then
`npm run install-tv` again. The app cannot update itself.
