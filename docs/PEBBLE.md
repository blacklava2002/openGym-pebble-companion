# Pebble watch (companion link, test)

openGym's Android app can drive a Pebble watch directly, as a PebbleKit Android 2 companion app:
the watch app's messages come through the Pebble phone app to openGym, and openGym answers with the
screen the watch should show. No server address, no pairing code, and no openGym page left open, the way a
Wear OS or Garmin watch works.

The watch app is **openGym Companion**, the companion build of
[openGym for Pebble](https://github.com/blacklava2002/openGym-pebble) (its releases carry both
`.pbw` files). The other build there, the relay build, talks to the server itself through the Zepp
OS watch API and needs none of this.

Android only: the Pebble phone app supports companion apps on Android (PebbleKit Android) and has
no companion SDK on iOS. It needs a Pebble phone app with PebbleKit Android 2 (the Core Devices
app does).

## Trying it

1. Install the test APK (`opengym-pebble-test.apk`, from this fork's *pebble-test* pre-release). It
   is a debug build with its own package, `ch.duartesantos.opengym.test`, so it sits beside the
   real openGym. Sign in to your server.
2. Sideload `opengym-pebble-companion-<version>.pbw` with the Pebble app.
3. Open the test app once, so it sends your routines, then open openGym Companion on the watch.
   The first message from the watch makes openGym count it as a watch; the page then sends its
   snapshot whenever something changes.

openGym does not have to be open: the Pebble app starts it when the watch app opens.

## How it works

| Piece | What it does |
|---|---|
| `PebbleWire` (main) | PebbleKit Android 2's names (services, Bundle keys, actions) and the AppMessage dictionary: key numbers to values. |
| `PebbleTrust` (main) | Which Pebble app openGym talks to (see Security). |
| `PebbleSession` (main) | openGym's watch session logic, ported from the Pebble app's `session.js` (itself a port of `watch-zepp/lib/session.js`). |
| `PebbleBrain` (main) | Which screen the watch shows and what each button does: the Pebble app's `controller.js` without the server relay. Its events are the watch events every watch sends. |
| `PebbleKit2` (src/pebble) | PebbleKit 2's two binder calls written out (the same as its AIDL), and the dictionary as a Bundle. No Kotlin library. |
| `PebbleListenerService` (src/pebble) | The service the Pebble app binds when openGym Companion opens. |
| `PebbleLink` (src/pebble) | Checks each call, runs the brain, stores its events in the watch queue file (`WatchBridgePlugin.storeEvent`), acknowledges, and sends the screen back through the Pebble app's service, one message at a time. Fed the page's snapshot by `WatchBridge.sendSnapshot`. |

The watch is a thin screen: it sends a button press (`ACTION` and its values) and shows what comes
back (`SCREEN`, `TITLE`, `TEXT` and the rest of its message keys, numbered from 10000 in the watch
app's `package.json` order). Every message gets the screen back. Sets logged on the wrist reach
the queue file at once and the page applies them when it next runs, as for Wear OS and Garmin.

The watch app's UUID, `6f3d2a8e-5b1c-4e7a-9d42-0c8b7a51e3f9`, is `PebbleWire.APP_UUID`; the two
must match.

The watch app's `package.json` names openGym's Android package under `pebble.companionApp`; the
Pebble app connects only the companions a watch app names (the test build's package,
`ch.duartesantos.opengym.test`, comes first).

The link is in the sideload and Play builds (src/pebble). The F-Droid and Offline builds leave it
out and remove the service from their manifests.

## Security

PebbleKit 2 has no broadcasts: the Pebble app and openGym call each other's services directly, so
no other app on the phone sees the messages. Each call into openGym comes with the caller's
identity from Android, and openGym checks it (`PebbleTrust`):

- The first Pebble phone app to talk to openGym about openGym Companion is pinned: its package name
  and the SHA-256 of its signing certificate. Only an app that offers PebbleKit 2's send service
  counts as a Pebble app.
- From then on, only that package signed with that key (or a key it properly rotated to) is heard.
  Any other app, a second Pebble app, or a look-alike reinstalled under the same name with a
  different key is refused, and openGym sends nothing to it.
- Messages for any other watch app UUID are refused.

The pin is kept with openGym's data; clearing the app's data resets it.

## Limits

- Trust on first use: if a fake Pebble app were installed and talked to openGym before the real
  one ever did, it would be the one pinned. In practice the real Pebble app talks first.
- What openGym does not send to watches (circuit rounds, a rest before the next exercise and so on)
  the Pebble does not show either: it shows only what the snapshot carries.
- Written against PebbleKit Android 2 1.3.2's interface.
