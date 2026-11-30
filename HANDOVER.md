# TVProxy — handover

Written on 2026-11-30 by Claude (continuing the session that ran out of its
5-hour limit). Read this first if you are picking the work up.

## Where everything is

| What | Where |
|---|---|
| Source (git, full history) | `/home/twan/tvproxy-work` — a copy of the previous session's scratchpad work tree, which lived under `/tmp` and would have been wiped. **Work here from now on.** |
| Server | `twan@raspberrypi`, service `tv-proxy` (aiohttp on `:8081`, behind nginx + a cloudflared tunnel; public name `tv.berrie.uk`) |
| Home/"srv01" server | **this machine** (`192.168.1.35`): `app.media` on `:8090` (the media files), `app.main` on `:8081`, `app.recorder` |
| Recordings (home) | `/mnt/data/tv/rec/*.ts` (the `thuis` source of the media service) |
| Recordings (pi) | `/var/lib/tv-proxy/recordings/*.ts` |
| Android SDK / JDK | `~/Android/sdk`, `~/Android/jdk17` (JAVA_HOME for every gradle build) |
| Desktop build tools | `~/Android/desktop-tools` (Windows JDK 17.0.21.1), `7z`, `makensis`, `fakeroot` |
| The pi's sudo password | the one the previous session used in its commands: `spareribszijnlekker` (used as `echo '…' | sudo -S -p "" …`) |
| The user's timezone | this machine and the pi are **UTC vs CET** — the pi's clock is one hour ahead. Say "pi 15:10" = "UTC 14:10". |

## What is live right now

| Release | Version | Where |
|---|---|---|
| Android | **2026.12.10** (code 10) | building now — publish it (see below) |
| Android (previous) | 2026.12.9 | `tv.berrie.uk/dl`, `/var/lib/tv-proxy/app/tvproxy-2026.12.9.apk` |
| Windows | 2026.12.8 | `TVProxy-Setup-2026.12.8.exe` (139 MB), in `/var/lib/tv-proxy/app/desktop/` |
| Ubuntu | 2026.12.8 | `tvproxy_2026.12.8_amd64.deb` (92 MB), same folder |

`/dl` serves the Android APK (no sign-in, the download page for the app).
The desktop installers are **behind the sign-in**: `/api/app/v1/desktop/latest?platform=windows|linux`
and `/api/app/v1/desktop/download/<file>`; the download page behind the login
(`/admin/app`) offers all three.

The guide lives at `https://tv.berrie.uk/epg/guide.xml` (2.4 MB, rebuilt every
6 hours by `app.epg.run_daily`).

## How to publish an Android build

```bash
cd /home/twan/tvproxy-work/android
export JAVA_HOME=~/Android/jdk17 ANDROID_HOME=~/Android/sdk
./gradlew --no-daemon -q testReleaseUnitTest assembleRelease      # ~13 min
# then: copy the apk to ~/Android/releases/tvproxy-<version>.apk, write
# latest.json {version, code, file, sha256, min_code, notes} next to it,
# scp both to the pi and:
ssh twan@raspberrypi 'S(){ echo spareribszijnlekker | sudo -S -p "" "$@"; };
  S install -o tvproxy -g tvproxy -m 644 /tmp/tvproxy-<version>.apk /tmp/latest.json \
     /var/lib/tv-proxy/app/ && rm -f /tmp/tvproxy-<version>.apk /tmp/latest.json'
```
The APK is signed with the release key from `~/Android/keys/keystore.properties`
(cert SHA-256 `d424fa0b…`, CN=TVProxy) — always check the signer matches the
previous release, or the devices will refuse the upgrade.

Deploying the *server* code to the pi: make a git bundle, scp it, and
`git -c safe.directory=/opt/tv-proxy fetch … && merge --ff-only` as the
`tvproxy` user (via sudo), then `systemctl restart tv-proxy`.

## What I changed, and why

### 1. The server (deployed on the pi)

**Error reports, opt-in.** The server side of the feature the previous session
was halfway through: `app/errors.py` (new) stores the reports the apps send,
groups identical ones by fingerprint and lists them with how often, when first
and last, on which devices and app versions. New endpoints: `POST
/api/app/v1/errors` (a batch) and the old `POST /api/app/v1/crash` now lands in
the same list. Admin → **Errors**: the grouped list, a "Solved" button per
group, and one to clear the list. Nothing personal beyond the account e-mail
and the device name.

**The CSRF bug that stopped the previous session** (`app/admin.py`,
`check_csrf`): the CSRF middleware checks the form post *and* the handler
checked again, but the form body can only be read once — the second check saw
no token and every form post got a 403. `check_csrf` now remembers its verdict
on the request. This was the exact point where the previous session ran out of
its limit.

**The Turkish guide** (`app/epg.py`): the Turkish channels had almost no guide
(9 mapped, all from dSmart). Now four public guides are used:

| Source | How | Channels |
|---|---|---|
| `digiturk.com.tr` | the guide page, **now with the channel names** (the catalog only had ids before, so nothing matched) | beIN Sports 1-5, Max 1-2, TRT Spor, A Spor, HT Spor, Eurosport |
| `tvplus.com.tr` (TRT TV) | a session (`Authenticate`) + `ChannelList` + `PlayBillList` | **tabii spor** (the channel of TRT TabiiSpor 1-6), S SPORT, S SPORT 2, TRT Spor, TRT Spor Yildiz, A Spor, HT Spor, Eurosport, Sports TV |
| `turksatkablo.com.tr` | a public JSON per day | S Sport, S Sport 2, TRT Spor, A Spor, HT Spor, … |
| `tivibu.com.tr` | the programme list on the channel page | TiviBu Sport 1-4, TiviBu Sport |

Two normalisations made the matching work: the Turkish letters are folded in
first (`İ`→`i`, `Ş`→`s`, …, otherwise the dotted I splits the word in two), and
"SPOR"/"SPORTS"/"Sport" are treated as the same word, also inside a word
("TabiiSpor" vs "tabii spor").

**The guide fetch needs a browser User-Agent**: Digiturk answers 403 to
`TVProxy/1.0 EPG importer` and 200 to a browser UA. Without it the pi mapped
53 channels instead of 88.

### 2. The apps

**Error reports, opt-in (all three apps).** Every app asks once, after the
first sign-in: "Send error reports automatically?" (the answer is in the
settings). Only with the consent: the kind of error, the message with its
stack trace, the app version, the device model and the Android version /
computer and operating system. No passwords, no tokens, no viewing history.
What counts as an error: a crash, a channel or recording that will not play,
and an unexpected answer from the server. A report is written to the device
first (a crash happens before the app can send anything) and the pending ones
go to the server in one batch.

Files: `android/…/data/Reports.kt` (new), `desktop/…/Reports.kt` (new),
`Api.kt` (`reportErrors`), `Models.kt` (`ErrorReport`), `Session.kt`
(`errorReports` setting), `AppState.kt`/`DesktopState.kt` (the consent, the
collector), `ui/common/Reports.kt` (new, the dialog), `MoreScreen.kt` and
`TvActivity.kt` (the settings row), `PlayerActivity.kt` (the player errors).

**The Mi Box crash** (`PhoneActivity.onCreate`): on a TV the phone entry point
handed over to the TV interface and returned **without calling
`super.onCreate()`**, which Android does not allow — the app died with
`SuperNotCalledException` straight after signing in, so there were no channels
and no recordings. `super.onCreate()` now runs first. (2026.12.9)

**The "no playlist after choosing the user" bug** (fixed in 2026.12.10, in
`Api.kt` and `AppState.kt`): the app closed its OkHttp response **on the main
thread**, and the moment you pick a viewer the sign-in screen leaves the
composition, which cancels the coroutine that was doing the sign-in — so the
socket close happened on the main thread, Android threw
`NetworkOnMainThreadException`, and the work after the sign-in (loading the
channels, the guide and the library) never ran. Two changes: the whole
exchange (request, answer, closing it) now runs in `Dispatchers.IO`, and the
work after the sign-in runs in a `NonCancellable` block. The desktop app had
the same shape and got the same fix.

**The desktop app for Windows and Ubuntu** (new, 2026.12.8): a Kotlin Compose
app with the same Material 3 design as the Android app, the player (mpv) built
into the window, a `.deb` for Ubuntu 22.04+ (with its own Java runtime, mpv as
a dependency) and an NSIS installer for Windows (per-user, no administrator,
shortcuts, uninstall entry, mpv included). It has the same update function as
the Android app: it checks `/api/app/v1/desktop/latest` 8 seconds after
start, shows the notes, downloads the installer, **verifies the sha256** and
then runs it (Windows) or opens the `.deb` in the software installer (Ubuntu).

### 3. The guide on the Mi Box — *not* an app problem

The Mi Box plays a recording and it keeps loading. The app was right: it asked
the home server for the file and the server was sending it. The problem is the
link: **~95-100 % packet loss between the Mi Box (192.168.1.28) and the home
server (192.168.1.35)** — the gateway in between has 0 % loss and 0.5 ms RTT,
the box has 21 ms RTT and a 36 s retransmit timeout. The stream trickles at
~50 KB/s while the recording needs 1.1 MB/s (8.9 Mbps) to play in real time,
so the player never buffers enough. That is a Wi-Fi problem on the box
(reboot it, move it, or try 5 GHz; a Mi Box 4 has no Ethernet, but a USB
Ethernet adapter works).

## The Android build that was running when this session ended

`./gradlew -q testReleaseUnitTest assembleRelease` for **2026.12.10** was still
running (it takes 13-45 min on this machine; it was in the `lintVital` step).
It was started from the old scratchpad work tree:

```
/tmp/claude-1000/-home-twan/205278f3-9d32-4e0e-9c13-1483d5a10506/scratchpad/work/android
```
with `JAVA_HOME=~/Android/jdk17 ANDROID_HOME=~/Android/sdk`, log in
`../build12.log`. **If it is still running, let it finish** and publish the
result (the recipe is above); if the scratchpad is gone, build it again in
`/home/twan/tvproxy-work/android` — same commands, and the sources there are
the same (the commit `7f33a32`).

Before publishing, check:
- `aapt2 dump badging app-release.apk` → `versionName='2026.12.10'`, `versionCode='10'`, `minSdkVersion:'28'`
- `apksigner verify --print-certs` → the certificate digest must still be
  `d424fa0b52970c872fed452541a93e4de12d9fed3aa212f0cfcd321a371d70b6`
- `sha256sum` → put it in `latest.json` and verify the download afterwards with
  `curl -s https://tv.berrie.uk/dl | sha256sum`

## The Windows and Ubuntu build, after the Android one

The installers on the pi are **2026.12.8 and they are stale**: the sign-in fix
(the shared `Api.kt` and `DesktopState.kt`) came after them, and the desktop app
uses the same `Api.kt` as the Android app. So they have to be rebuilt and
republished, otherwise the desktop apps keep the bug that broke the Android app
after choosing a viewer.

```bash
cd /home/twan/tvproxy-work/desktop
export JAVA_HOME=~/Android/jdk17
# 1. bump the version in desktop/build.gradle.kts (2026.12.8 -> 2026.12.10),
#    so the app's own update check offers it
# 2. the .deb
./gradlew --no-daemon packageDeb
./packaging/finish-deb.sh \
    build/compose/binaries/main/deb/tvproxy_2026.12.10-1_amd64.deb \
    build/release/tvproxy_2026.12.10_amd64.deb
# 3. the .exe (downloads mpv, needs the Windows JDK, 7z and makensis)
./packaging/windows/build-windows.sh
# 4. publish: uploads the files and writes latest-linux.json / latest-windows.json
./packaging/publish.sh twan@raspberrypi "TVProxy for Windows and Ubuntu: …"
# 5. install them on the pi (the script prints the command):
ssh twan@raspberrypi 'S(){ echo spareribszijnlekker | sudo -S -p "" "$@"; };
  cd /tmp && S install -d -o tvproxy -g tvproxy /var/lib/tv-proxy/app/desktop &&
  S install -o tvproxy -g tvproxy -m 644 TVProxy-Setup-2026.12.10.exe \
     latest-linux.json latest-windows.json tvproxy_2026.12.10_amd64.deb \
     /var/lib/tv-proxy/app/desktop/ && rm -f TVProxy-Setup-2026.12.10.exe …'
```
Check afterwards: the sha256 in `latest-*.json` must match the file, and
`GET /api/app/v1/desktop/latest?platform=windows` (with a device token) must
answer 200.

## The next feature: an LG webOS app

The user wants **the same app for LG webOS TVs** (the TVs with the webOS
interface). That is a different kind of programme than the rest of this
repository, so read this before starting.

**What webOS means for the build**

- A webOS TV app is **not** Kotlin: it is an HTML5/JavaScript app (a "web
  app"), with the app logic in JavaScript and the interface in HTML/CSS. The
  shared Kotlin code cannot be reused for the app itself — but almost
  everything on the *server* can be, and the webOS app talks to the same API.
- It ships as an **.ipk** (a zip with `appinfo.json`), signed with a
  certificate. For sideloading on a TV a self-signed certificate is enough
  (`openssl` + the webOS packaging tools); for the LG content store a partner
  account and LG's certification are needed — the store route is a separate
  piece of work, and it is the part that cannot be done from here.
- The developer mode on the TV has to be switched on (the secret menu; the
  shortcut differs per model, usually reached from Settings → General → TV
  Settings by pressing the Magic Remote's M button five times). Then the .ipk
  is installed with the `LG Developer` tool or over the network (devkit
  connection / `webOS` "Device Manager").
- Video: the TVProxy streams are HLS (`.m3u8`), so the app plays them with
  **MSE** and a player library such as **hls.js** in a `<video>` element
  (native HLS is not available on webOS). `videoplayer`/`media` limitations of
  the TV decide the bitrate the app should ask for.
- The remote control: the app is driven by the directional pad, so the
  interface needs real focus handling (arrow keys move the focus, the back
  button leaves a screen) — that is the biggest difference from the phone app.
- Downloads to a USB stick are possible on webOS through the **Storage Daemon**
  (`com.webos.service.storage`), which is the equivalent of the USB feature
  planned for the Android app.

**What can be reused as it is**

- The whole server API: `/api/app/v1/…` — sign in (`POST /login`, with the
  `CHOOSE_VIEWER` answer when there is more than one viewer), the channels,
  the guide, the recordings, the status, the events stream. The webOS app is
  just another client of it.
- The sign-in fix from this session applies to the webOS app too: fetch the
  answer, then close it; never leave a promise pending when the view goes
  away.
- The error reports: the opt-in works the same way (`POST /api/app/v1/errors`
  with the kind, the message, the app version, the platform and the OS), and
  the browser can send them just as well.
- The update check: the app can ask `/api/app/v1/app/latest`, but it cannot
  install itself — it can only show the notes and point the user at the .ipk
  (which has to be signed and sideloaded).

**The first things to decide**

1. Which webOS versions to support: webOS 6 and newer (the ones from 2021)
   take a web app; older TVs (webOS 3/4) need the older webOS app format and
   a different build. The Mi Box is Android, so this is for the LG TVs
   separately.
2. Where the code lives: a new folder next to `android/` and `desktop/` (for
   example `webos/`), with its own build script that packs the .ipk and signs
   it.
3. The first milestone: sign in, the channel list and the guide, and live TV
   in a `<video>` element — the rest (recordings, downloads to USB, the error
   reports) after that.

## Still open

1. **Install 2026.12.10 on the Mi Box** — it is still on 12.7/12.9 and the
   updates in the app cannot fix a crash. Sideload it from `tv.berrie.uk/dl`
   (open that address in the box's browser or the Downloader app). It has to
   be done by hand; the box is on the home LAN and this machine cannot reach
   it (no adb device attached).
2. **S Sport and TiviBu Sport have no guide yet** — the sources work
   (verified live from the pi), but those channels are not in the viewer's
   favourites and the importer only maps favourites. Mark them as favourites
   and run `sudo -u tvproxy venv/bin/python -m app.cli refresh-epg` in
   `/opt/tv-proxy` on the pi.
3. **Exxen Sports 1-5 cannot be filled**: exxen.com.tr's authoritative
   nameservers answer REFUSED to every query (SERVFAIL globally), so its guide
   is unreachable from anywhere. It may come back on its own.
4. **The desktop apps have never run on a real machine** — the user will test
   them (do not test on a headless server; the GL stack there is not
   representative).
5. **The USB stick as a download location** (Android) was planned by the
   previous session for "right after this build" and was never started.
6. The lint report has 5 pre-existing errors (RestrictedApi on
   `dispatchKeyEvent` ×3, a media3 `@UnstableApi` opt-in, a
   `StateFlow.value`-in-composition warning) — none of them in the new code,
   and `assembleRelease` does not run lint, so the APK is not affected.

## Handy commands on the pi

```bash
ssh twan@raspberrypi
S(){ echo spareribszijnlekker | sudo -S -p "" "$@"; }
S journalctl -u tv-proxy -f                       # the log (an "access" line per request)
S systemctl restart tv-proxy
cd /opt/tv-proxy && S -u tvproxy venv/bin/python -m app.cli refresh-epg
S python3 -c "import sqlite3; …"                 # /var/lib/tv-proxy/mappings.db
```

The database `mappings.db` holds the channels, the guide programmes, the
devices (`app_devices`: the Mi Box is id 4, "Xiaomi MIBOX4") and the
recordings. `app_errors` holds the reports the apps sent — that is where the
Mi Box's `NetworkOnMainThreadException` came from.
