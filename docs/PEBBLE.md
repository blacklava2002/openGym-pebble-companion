# Pebble watch (companion link, test)

openGym's Android app can drive a Pebble watch directly, as a PebbleKit companion app: the watch
app's messages come through the Pebble phone app to openGym, and openGym answers with the screen
the watch should show. No server address, no pairing code, and no openGym page left open, the way a
Wear OS or Garmin watch works.

The watch app is **openGym Companion**, the companion build of
[openGym for Pebble](https://github.com/blacklava2002/openGym-pebble) (its releases carry both
`.pbw` files). The other build there, the relay build, talks to the server itself through the Zepp
OS watch API and needs none of this.

Android only: the Pebble phone app supports companion apps on Android (PebbleKit Android) and has
no companion SDK on iOS.

## Trying it

1. Install the test APK (`opengym-pebble-test.apk`, from this fork's *pebble-test* pre-release). It
   is a debug build with its own package, `ch.duartesantos.opengym.test`, so it sits beside the
   real openGym. Sign in to your server.
2. Sideload `opengym-pebble-companion-<version>.pbw` with the Pebble app.
3. Open the test app once, so it sends your routines, then open openGym Companion on the watch.
   The first message from the watch makes openGym count it as a watch; the page then sends its
   snapshot whenever something changes.

Keep the openGym app running in the background (not swiped away) while you train: Android only
hands the Pebble app's broadcasts to a running app.

## How it works

| Piece | What it does |
|---|---|
| `PebbleWire` (main) | The PebbleKit Android wire: the broadcast actions, and an AppMessage dictionary as the JSON `msg_data` that PebbleKit 4 writes. Written here, so no library and no receiver Android 14 refuses. |
| `PebbleSession` (main) | openGym's watch session logic, ported from the Pebble app's `session.js` (itself a port of `watch-zepp/lib/session.js`). |
| `PebbleBrain` (main) | Which screen the watch shows and what each button does: the Pebble app's `controller.js` without the server relay. Its events are the watch events every watch sends. |
| `PebbleLink` (src/pebble) | Receives the watch's messages, acknowledges each, runs the brain, stores its events in the watch queue file (`WatchBridgePlugin.storeEvent`) and sends the screen back, one message at a time. Fed the page's snapshot by `WatchBridge.sendSnapshot`. |
| `PebbleReceiver` (src/pebble) | The manifest's receiver for the same broadcasts. |

The watch is a thin screen: it sends a button press (`ACTION` and its values) and shows what comes
back (`SCREEN`, `TITLE`, `TEXT` and the rest of its message keys, numbered from 10000 in the watch
app's `package.json` order). Every message gets the screen back. Sets logged on the wrist reach
the queue file at once and the page applies them when it next runs, as for Wear OS and Garmin.

The watch app's UUID, `6f3d2a8e-5b1c-4e7a-9d42-0c8b7a51e3f9`, is `PebbleWire.APP_UUID`; the two
must match.

The link is in the sideload and Play builds (src/pebble). The F-Droid and Offline builds leave it
out and remove the receiver from their manifests.

## Limits

- Any app on the phone can send a broadcast that looks like the Pebble app's. openGym checks the
  watch app's UUID, and what such a message can do is what the watch's buttons can do: log, skip
  or finish a set or a workout, never read anything back.
- What openGym does not send to watches (circuit rounds, a rest before the next exercise and so on)
  the Pebble does not show either: it shows only what the snapshot carries.
- Not tested on the Pebble phone app's every version: it was written against the PebbleKit
  Android 4 wire, which the Core Devices Pebble app supports.
