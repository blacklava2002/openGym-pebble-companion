package ch.duartesantos.opengym;

/**
 * Which app openGym talks to about the Pebble (docs/PEBBLE.md, "Security"). PebbleKit 2's calls
 * carry the caller's identity (the binder's calling uid), so openGym checks every call:
 *
 * - Before anything is pinned, a caller is accepted only when it is a Pebble phone app (it offers
 *   PebbleKit 2's send service). The first one that talks is pinned: its package name and the
 *   SHA-256 of its signing certificate.
 * - After that, only that package signed with that certificate (or a key it properly rotated to).
 *   Another app, a look-alike reinstalled under the same name with a different key, or a second
 *   Pebble app are refused.
 *
 * openGym sends only to the pinned app, checked the same way before each connection.
 *
 * No Android here: the JVM tests run it. PebbleLink asks the package manager.
 */
final class PebbleTrust {
    private PebbleTrust() {}

    /** What the package manager says about one package. */
    interface Lookup {
        /** Whether the package offers PebbleKit 2's send service (it is a Pebble phone app). */
        boolean isPebbleApp(String pkg);
        /** The SHA-256 of its signing certificate, lower-case hex; null when unknown or several. */
        String certificate(String pkg);
        /** Whether the package is signed with this certificate (or one it rotated from, Android 9+). */
        boolean signedBy(String pkg, String cert);
    }

    /** The pin: a package and its certificate, or none yet. */
    static final class Pin {
        final String pkg;
        final String cert;
        Pin(String pkg, String cert) { this.pkg = pkg; this.cert = cert; }
        boolean isSet() { return pkg != null && cert != null; }
    }

    /** The answer for one caller: accepted (and the pin to keep, maybe new) or refused. */
    static final class Verdict {
        final boolean ok;
        final Pin pin;
        final boolean pinnedNow;
        private Verdict(boolean ok, Pin pin, boolean pinnedNow) { this.ok = ok; this.pin = pin; this.pinnedNow = pinnedNow; }
    }

    /**
     * A call from a uid that holds these packages (normally one). Accepted when one of them is the
     * pinned package with the pinned certificate, or, with no pin yet, a Pebble phone app with a
     * single known certificate, which is then pinned.
     */
    static Verdict check(Pin pin, String[] callerPackages, Lookup pm) {
        if (callerPackages == null || callerPackages.length == 0) return new Verdict(false, pin, false);
        if (pin != null && pin.isSet()) {
            for (String p : callerPackages) {
                if (pin.pkg.equals(p) && pm.signedBy(p, pin.cert)) return new Verdict(true, pin, false);
            }
            return new Verdict(false, pin, false);
        }
        // Shared uids would make the caller ambiguous: only a uid with one package is pinned.
        if (callerPackages.length != 1) return new Verdict(false, pin, false);
        String p = callerPackages[0];
        if (p == null || !pm.isPebbleApp(p)) return new Verdict(false, pin, false);
        String cert = pm.certificate(p);
        if (cert == null) return new Verdict(false, pin, false);
        return new Verdict(true, new Pin(p, cert), true);
    }

    /**
     * Where to send: the pinned app if it is still there with its certificate; with no pin, the
     * only Pebble phone app installed (none, or several, and nothing is sent until one talks).
     */
    static String target(Pin pin, String[] pebbleApps, Lookup pm) {
        if (pin != null && pin.isSet()) return pm.signedBy(pin.pkg, pin.cert) ? pin.pkg : null;
        if (pebbleApps == null || pebbleApps.length != 1) return null;
        return pm.certificate(pebbleApps[0]) != null ? pebbleApps[0] : null;
    }
}
