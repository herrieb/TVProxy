# TVProxy Android app (phone + Android TV)

One APK for the Galaxy S9 (Android 10), S21 and Android TV / Google TV.
Design: `docs/ANDROID_APP.md`; server API: `docs/APP_API.md`.

## What it does

- **Sign in** with the normal account (email + password), on the Pi
  (`tv.berrie.uk`) or srv01 (`tv2.berrie.uk`). Owner/admin accounts with several
  viewers choose which viewer the device watches as. The device token is
  encrypted (Tink AEAD, key in the Android Keystore) and never backed up.
- **Live**: channels grouped like the playlist, FHD/HD/SD variants folded into
  one entry (FHD default, HD on mobile data), favourites, now/next with
  progress, search by name/number/group, hide groups, "record now".
- **Player** (Media3): every stream played as progressive MPEG-TS with
  access-unit detection; FFmpeg audio for AC-3/MP2; media relay first, direct
  tv-proxy URL as fallback; zapping (swipe / CH± / D-pad up-down / number keys),
  channel list overlay, last channel, quality and audio track choice, sleep
  timer, stream info, picture-in-picture on phones, keep-screen-on only while
  playing.
- **One-stream rule**: status chip everywhere; when a recording holds the
  stream the player shows its own busy screen with "watch the recording live"
  (`/recordings/{id}/live`, no provider stream) and returns to the channel by
  itself when the recording ends. Ten minutes before a recording takes the
  stream the player asks "who gets the stream?": **Keep watching** cancels the
  recording, **Let it record** hides the question.
- **Guide**: grid (channels × time, favourites or a group, loaded in batches
  as rows scroll into view), per channel per day (7 days), search; details
  sheet with Watch, Record (with the server's overlap check) and **Remind me**
  (local notification 5 min before, with a Watch button); "planned" marks.
- **Recordings**: library from the Pi and srv01 (srv01 first when reachable at
  home or over Tailscale), filters (not watched, football, F1, other), jump
  points (▶ Aftrap, ▶ 2e helft) via the byte `skip` endpoints, resume across
  devices, watched state, delete, recorder notes.
- **Upcoming**: scheduled / recording / waiting / conflict / skipped; cancel
  (auto-record will not re-add it), edit times, skip / un-skip automatic ones,
  watch a running recording live or from its start.
- **Look**: Material 3 on phones, light / dark / follow the system, optional
  wallpaper colours (Android 12+). The player and the TV interface stay dark.
- **Notifications** (no Google services): a WorkManager check every 15 min for
  recording started / finished / partly recorded / conflicts, "who gets the
  stream?" with a Keep watching button when a recording is due within 20 min
  while someone watches, and (owner) no space left. Texts never contain scores.
  Each type can be switched off. Quick Settings tile with the stream status.
- **Audio track** chosen on a channel is used again next time (per channel).
- **More**: auto-record rules (on/off and "plan now" for owner/admin), storage,
  system and provider status (owner/admin), signed-in devices with sign-out,
  settings, in-app update.
- **Android TV**: Compose for TV, D-pad only, overscan-safe; rows for continue
  watching, favourites, new recordings, coming up; channels by group; guide;
  detail pages with big buttons; optional start on the last channel.
- Live updates through `/events` (Server-Sent Events) while the app is open,
  polling as fallback; channel list and library cached with ETags for offline start.

## Build

Needs JDK 17 and the Android SDK (platform 35). On srv01 they are in `~/Android`:

```bash
export JAVA_HOME=~/Android/jdk17 ANDROID_HOME=~/Android/sdk
./gradlew testDebugUnitTest assembleRelease
```

Release signing reads `keystore.properties` (not in git; on srv01 it links to
`~/Android/keys/`). **Keep that key**: Android only installs updates signed
with the same key.

## Publish an update

```bash
./publish-apk.sh app/build/outputs/apk/release/app-release.apk twan@raspberrypi "What changed"
```

The app checks `GET /api/app/v1/app/latest` once a day (and on "Check for
updates"), verifies the SHA-256 and opens Android's installer.

## Install the first time

- Phone: the download endpoint needs a signed-in device, so for the first
  install copy the APK to the phone (USB, cloud drive, or `adb install`) and
  allow "install unknown apps" for the file manager. Later updates come through
  the app itself.
- Android TV: `adb connect <tv-ip>` then `adb install tvproxy-<version>.apk`.
