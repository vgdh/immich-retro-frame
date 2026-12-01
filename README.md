# Immich Retro Frame

[![build](https://github.com/vgdh/immich-retro-frame/actions/workflows/build.yml/badge.svg)](https://github.com/vgdh/immich-retro-frame/actions/workflows/build.yml)

Turn an **old Android phone into a photo frame** fed by your own [Immich](https://immich.app) server.

No WebView, no kiosk mode, no device admin, no lock task. A small native app pulls album photos
straight from Immich with an API key and shows them fullscreen, forever.

Built for hardware that modern web-based frames refuse to run on: the reference device is a
**THL W8, Android 4.2.1 (API 17)**. `minSdkVersion` is 16 (Android 4.1).

## Features

- **Album-scoped slideshow** - random photos from one Immich album, not the whole library
- **Full-bleed display** - explicit crop matrix (`ScaleType.MATRIX`), no letterboxing
- **Two-up for tall photos** - a portrait photo on a wide frame leaves a third of the
  screen black, so it is paired with another portrait: side by side, or stacked when the
  frame is tall. The split follows each photo's aspect, so both lose the same fraction.
- **Crop fills everything** - with "fill / crop" on, nothing is letterboxed: a lone
  landscape is cropped to the frame (about a quarter off the top and bottom of a 4:3),
  and a portrait pair is cropped into its two boxes (~26% of the height for 3:4 photos).
  Turn it off to see every photo whole, with bars.
- **Pause and identify** - tap the middle of the frame: the slideshow stops and a bar
  shows the file name and capture time of what is on screen (both names for a pair) with a
  Settings button, so the photo you are looking at can be found in Immich. Tap the middle
  again to carry on. Left third = previous photo, right third = next; back steps through a
  40-photo history, so it returns exactly the photo that was on screen before. Long-press
  still opens Settings.
- **Crossfade** between photos, configurable interval (default 5 s)
- **On-device settings** - server address, API key, album picker, interval, fill/crop, autostart
- **Autostart after boot** via `BOOT_COMPLETED`
- **Follows the device orientation, keeps the screen on** - the layout adapts to a wide or
  tall window (pairs sit side by side on a landscape frame and stack on a portrait one), and
  `configChanges` keeps the activity alive across a rotation instead of restarting it. The
  photo already on screen keeps its old composite until the next tick (a few seconds), so it
  can look wrongly cropped right after turning the phone. It draws over the
  4.x keyguard with `FLAG_SHOW_WHEN_LOCKED` and deliberately does *not* use
  `FLAG_DISMISS_KEYGUARD`/`KeyguardLock`: on 4.x the window that dismisses the keyguard
  swallows the dismissing touch, which made the first tap after a start do nothing.
- **Offline-tolerant** - retries with an on-screen status instead of dying silently
- ~46 KB APK, no dependencies beyond the Android framework

## Why not a WebView?

Modern Immich front-ends (and Immich Kiosk) ship ES2015+ bundles - `const`, arrow functions,
`Proxy`, CSS `@layer` - which the Android 4.x WebView (WebKit 534) cannot parse. Asset loading
fails too: the WebView's trust store is the frozen 2012 one, so HTTPS to a Let's Encrypt host is
impossible *there*. Fetching the same photos in Java removes both problems - the app brings its own
trust anchors (see [HTTPS](#https)) and only JPEG plus a little JSON crosses the wire.

## Requirements

- Android 4.1+ (API 16). Tested on Android 4.2.1 / API 17.
- Immich at an address the phone can reach - `https://immich.example.com` or plain
  `http://host:port` on the LAN - plus an API key with read access to the album
  (`Account Settings -> API Keys`).
- Build machine: JDK 8+, Android SDK with `build-tools;34.0.0`, `platforms;android-34`,
  `platforms;android-16`.

## Build

```sh
export ANDROID_HOME=/path/to/android-sdk
./build.sh
```

`build.sh` compiles against the **android-16** jar on purpose: any post-API-16 call becomes a
compile error instead of a runtime crash on the phone. It generates `debug.keystore` on first
run (override with `KS=/path/to/key.jks`, store/key password `android`).
Output: `immich-frame-<version>.apk`.

Release APKs are signed with the project's own debug key so they update in place; the CI
artifacts are signed with a throwaway key generated on each run, so treat them as test builds
(uninstall before switching back to a release APK).

Versioning: the major stays at **1** and only the minor iterates (1.8, 1.9, 1.10, ...);
`versionCode` increments by one per build. Both are read from `AndroidManifest.xml`.

## Install

Prebuilt APK: [releases](https://github.com/vgdh/immich-retro-frame/releases/latest) (`immich-frame-1.13.apk`, debug-signed).

```sh
adb install -r -f immich-frame-<version>.apk
```

`-f` matters on these ROMs: they often default to `pm get-install-location = 2[external]`, so a
plain install drops the APK into `/mnt/asec/...` where the launcher never lists it. Check with
`dumpsys package com.vitaly.immichframe | grep codePath` - it must say `/data/app/`.

## Use

- First start with no saved settings opens the settings screen; otherwise the slideshow runs.
- Tap the photo: thin toolbar with a settings button. Long-press: settings.
- Settings: server, API key, **Load albums**, album, seconds per photo, fill screen, autostart.
- After a reboot the screen must be woken once (power button); the app then keeps it on.

## HTTPS

Supported since 1.13 — the scheme in the server field decides, there is no separate toggle.

`https://immich.example.com` works because of what old Android lacks, not because security was
relaxed:

- Android 4.2's CA store is frozen at 2012. It has no `ISRG Root X1`, so every Let's Encrypt
  certificate fails with *Trust anchor for certification path not found*. The app ships
  `assets/trust/isrg-root-x1.pem` and `isrg-root-x2.pem` and trusts them **in addition to** the
  platform anchors (old private CAs keep working).
- 4.2 negotiates TLS 1.0 by default; the app enables TLS 1.2 where the device supports it.
- It fails closed: a host that is not chained to a known anchor is still rejected. Verified against
  `self-signed.badssl.com` (rejected) and a Let's Encrypt host (accepted, photos downloaded over TLS).

To trust your own CA, drop its PEM into `assets/trust/` and rebuild — no code change.
Serving a TLS 1.3-only or ECDSA-only-modern profile will not handshake on this hardware; if in doubt
keep the `http://` LAN address, which is still supported. A bare host without a scheme is treated as
`http://`.

## How it talks to Immich

- Auth: `x-api-key: <key>` on every request.
- Random photos: `POST /api/search/random` with

  ```json
  {"size": 12, "filter": {"type": {"eq": "IMAGE"}, "albumIds": {"any": ["<album-uuid>"]}}}
  ```

  The filter must sit inside `filter`. A flat `albumId` / `albumIds` key is **silently ignored**
  (returns library-wide photos) on newer servers; a bogus album inside `filter` answers
  `400 Not found or no album.read access`.
- Previews: `GET /api/assets/{id}/thumbnail?size=preview`.
- `POST /api/search/random` with `withExif: true` returns each hit's `exifImageWidth` /
  `exifImageHeight`, which is how a portrait pair is chosen before any JPEG is fetched.
  Those dimensions are the *sensor* size, so EXIF orientation 5-8 means swapping them -
  the preview thumbnail is already rotated.
- Album contents can also be walked with `GET /api/timeline/buckets?albumId=` and
  `GET /api/timeline/bucket?timeBucket=YYYY-MM-01&albumId=` (column-oriented JSON).
- Verified against Immich 3.4.2.

## Layout

```
AndroidManifest.xml         package com.vitaly.immichframe, minSdk 16, cleartext allowed
build.sh                    aapt2 -> javac (android-16 bootclasspath) -> d8 -> zipalign -> apksigner
src/com/vitaly/immichframe/
  MainActivity.java         fullscreen + keyguard flags, toolbar, settings entry
  SlideshowEngine.java      fetch/plan loop, bitmap cache, two-up compose, crossfade
  Immich.java               HttpURLConnection client, error mapping
  SettingsScreen.java       single-screen settings form
  Cfg.java                  SharedPreferences helpers
  BootReceiver.java         BOOT_COMPLETED / QUICKBOOT_POWERON
res/drawable-*/icon.png     launcher icons
```

## Pitfalls seen on old hardware

- `adb shell input swipe` and `keyevent 93` inject nothing on some 4.x ROMs (system Settings
  will not scroll either). Real fingers work fine - never conclude "the app cannot scroll"
  from adb.
- `adb shell input text` types into whichever EditText still holds focus; tap first, then verify.
- After the screen times out, `screencap` returns the last stale frame. Check
  `dumpsys power | grep mScreenOn` before trusting a screenshot.
- Reading an error stream on 4.x can throw `EOFException`; keep the HTTP status code and map it
  to a readable message.

## License

MIT - see [LICENSE](LICENSE).
