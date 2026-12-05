package ch.duartesantos.opengym;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.security.MessageDigest;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * The phone's end of the Pebble link (docs/PEBBLE.md, watch app: github.com/blacklava2002/openGym-pebble,
 * its companion build "openGym Companion"): AppMessages with the Pebble phone app over PebbleKit
 * Android 2, a bound service each way (PebbleKit2). One per process.
 *
 * Locked to one Pebble app (PebbleTrust): every call into openGym carries the caller's uid, and
 * only the pinned Pebble phone app, signed with its pinned certificate, is heard. openGym sends
 * only to that app. No broadcasts: nothing for another app to read or fake.
 *
 * The Pebble watch app is a thin screen, so the workout logic runs here (PebbleBrain), in the app's
 * own process, not in the page: a set logged on the wrist goes into the queue file at once, as a
 * Wear OS or Garmin watch's does, and the page applies it when it next runs. The page's snapshot
 * (WatchBridge.sendSnapshot) keeps the brain in step with the phone.
 *
 * Watch → phone: each message is handled, then acknowledged (the watch sends again what was not),
 * and the screen it should show goes back. Phone → watch: one message at a time, the newest screen
 * wins, sent only while the watch app is open.
 *
 * Not in the F-Droid build (src/pebble is the APK's and Play's).
 */
final class PebbleLink {
    private static PebbleLink instance;

    private static final String PREFS = "opengym-pebble";
    /** How long a screen may wait for the Pebble app's answer before it counts as lost. */
    private static final long SEND_TIMEOUT_MS = 10_000;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** The brain and the queue file are used on this thread only. */
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    /** Calls to the Pebble app (a binder call blocks a moment). */
    private final ExecutorService out = Executors.newSingleThreadExecutor();
    private final PebbleBrain brain;
    private final PebbleTrust.Lookup lookup;
    private final PebbleKit2.Listener listener;
    private long seq;

    /** Whether the watch app has talked to this phone (remembered): the page then sends snapshots. */
    private volatile boolean installed;
    /** Whether the watch app is open now: the Pebble app said so, or it sent something. */
    private volatile boolean open;

    // Sending (main thread): one in flight, the newest waiting; the Pebble app's service.
    private Bundle waiting;
    private boolean startWaiting;
    private int inFlight = -1;
    private Bundle inFlightData;
    private int tries;
    private int nextCall = 0;
    private IBinder service;
    private String boundTo;
    private ServiceConnection connection;
    private final Runnable sendTimeout = () -> onSendResult(inFlight, Sent.FAILED);

    private enum Sent { OK, CLOSED, FAILED }

    private PebbleLink(Context context) {
        ctx = context.getApplicationContext();
        SharedPreferences p = prefs();
        installed = p.getBoolean("installed", false);
        seq = p.getLong("seq", 0);
        brain = new PebbleBrain(new PebbleBrain.Storage() {
            @Override public String get(String key) { return prefs().getString(key, null); }
            @Override public void set(String key, String value) { prefs().edit().putString(key, value).apply(); }
        }, new Random());
        lookup = new PackageLookup(ctx);
        listener = new PebbleKit2.Listener() {
            @Override void request(Bundle data, int callingUid, PebbleKit2.Reply reply) { onRequest(data, callingUid, reply); }
        };
    }

    private SharedPreferences prefs() { return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    static synchronized PebbleLink get(Context ctx) {
        if (instance == null) instance = new PebbleLink(ctx);
        return instance;
    }

    boolean installed() { return installed; }
    boolean reachable() { return open; }
    IBinder listener() { return listener; }

    /* ---------- who may talk to openGym ---------- */

    private PebbleTrust.Pin pin() {
        SharedPreferences p = prefs();
        return new PebbleTrust.Pin(p.getString("pebble_app", null), p.getString("pebble_cert", null));
    }

    /** Whether this uid is the pinned Pebble app (pinning it if none was yet). Binder thread. */
    private synchronized boolean trusted(int uid) {
        String[] pkgs = ctx.getPackageManager().getPackagesForUid(uid);
        PebbleTrust.Verdict v = PebbleTrust.check(pin(), pkgs, lookup);
        if (v.ok && v.pinnedNow) {
            prefs().edit().putString("pebble_app", v.pin.pkg).putString("pebble_cert", v.pin.cert).apply();
        }
        return v.ok;
    }

    /* ---------- from the Pebble app (binder thread) ---------- */

    private void onRequest(Bundle data, int uid, PebbleKit2.Reply reply) {
        String action = data.getString(PebbleWire.KEY_ACTION);
        boolean ours = PebbleWire.APP_UUID.equals(uuidOf(data.getString(PebbleWire.KEY_WATCHAPP_UUID)));
        if (!ours || !trusted(uid)) {
            // Another watch app's, or not the Pebble app: refused, and nothing read.
            reply.send(PebbleWire.ACTION_RECEIVE_DATA_FROM_WATCH.equals(action) ? PebbleKit2.received(false) : new Bundle());
            return;
        }
        if (PebbleWire.ACTION_RECEIVE_DATA_FROM_WATCH.equals(action)) {
            Map<String, Object> msg = PebbleWire.fromDictionary(PebbleKit2.fromBundle(data.getBundle(PebbleWire.KEY_DATA_DICTIONARY)));
            io.execute(() -> {
                boolean ok = handle(msg);
                // Acknowledged once its events are in the queue file: the watch sends again what was not.
                reply.send(PebbleKit2.received(ok));
            });
        } else if (PebbleWire.ACTION_APP_OPENED.equals(action)) {
            open = true;
            markInstalled();
            reply.send(new Bundle());
        } else if (PebbleWire.ACTION_APP_CLOSED.equals(action)) {
            open = false;
            reply.send(new Bundle());
            main.post(() -> { waiting = null; if (inFlight < 0) unbind(); });
        } else {
            reply.send(new Bundle());
        }
    }

    private static UUID uuidOf(String s) {
        try { return s == null ? null : UUID.fromString(s); } catch (IllegalArgumentException e) { return null; }
    }

    private void markInstalled() {
        if (installed) return;
        installed = true;
        prefs().edit().putBoolean("installed", true).apply();
        // The page asks status again, finds a Pebble, and sends its snapshot.
        WatchBridgePlugin.notifyState();
    }

    /** io thread. */
    private boolean handle(Map<String, Object> msg) {
        if (msg.get("ACTION") == null) return false;
        long now = System.currentTimeMillis();
        open = true;
        markInstalled();
        brain.handle(msg, now);
        List<JSONObject> events = brain.take();
        boolean any = false;
        for (JSONObject ev : events) {
            String json = ev.toString();
            // Ordered by the event's own time, as a Garmin's are (one queue for both).
            if (WatchBridgePlugin.storeEvent(ctx, json, GarminMessages.seqOf(json, ++seq))) any = true;
        }
        if (!events.isEmpty()) prefs().edit().putLong("seq", seq).apply();
        if (any) WatchBridgePlugin.notifyEvent();
        // Every message gets the screen back: the watch waits for it before it moves on.
        show(brain.view(now));
        return true;
    }

    /** The page's snapshot (WatchBridge.sendSnapshot's json). Whether the open watch app is sent the new screen. */
    boolean send(String json) {
        if (json == null) return false;
        io.execute(() -> {
            long now = System.currentTimeMillis();
            if (brain.onSnapshot(json, now) && open) show(brain.view(now));
        });
        return open;
    }

    /** A workout started on the phone: the watch app opens on the Pebble (it then says hello). */
    boolean openApp() {
        if (!installed) return false;
        main.post(() -> { startWaiting = true; pump(); });
        return true;
    }

    /* ---------- to the watch: one call at a time, the newest screen wins (main thread) ---------- */

    private void show(JSONObject view) {
        Bundle dict = PebbleKit2.toBundle(PebbleWire.toDictionary(view));
        main.post(() -> { waiting = dict; pump(); });
    }

    private void pump() {
        if (inFlight >= 0 || (waiting == null && !startWaiting)) return;
        if (service == null) { bind(); return; }
        Bundle req = new Bundle();
        req.putString(PebbleWire.KEY_WATCHAPP_UUID, PebbleWire.APP_UUID.toString());
        if (startWaiting) {
            startWaiting = false;
            req.putString(PebbleWire.KEY_ACTION, PebbleWire.ACTION_START_APP);
            inFlightData = null;
        } else {
            req.putString(PebbleWire.KEY_ACTION, PebbleWire.ACTION_SEND_DATA_TO_WATCH);
            req.putBundle(PebbleWire.KEY_DATA_DICTIONARY, waiting);
            inFlightData = waiting;
            waiting = null;
        }
        int call = nextCall++;
        inFlight = call;
        IBinder to = service;
        out.execute(() -> {
            boolean went = PebbleKit2.call(to, req, answer -> main.post(() -> onSendResult(call, sentOf(answer))));
            if (!went) main.post(() -> { dropService(); onSendResult(call, Sent.FAILED); });
        });
        main.postDelayed(sendTimeout, SEND_TIMEOUT_MS);
    }

    /** The transmission results: one per watch. Sent when any took it. */
    private static Sent sentOf(Bundle answer) {
        Bundle results = answer == null ? null : answer.getBundle(PebbleWire.KEY_RESULTS);
        if (results == null || results.isEmpty()) return Sent.FAILED;
        boolean closed = true;
        for (String watch : results.keySet()) {
            Bundle r = results.getBundle(watch);
            String type = r == null ? null : r.getString(PebbleWire.KEY_TYPE);
            if (PebbleWire.SENT_OK.equals(type)) return Sent.OK;
            if (!PebbleWire.SENT_OTHER_APP_OPEN.equals(type) && !PebbleWire.SENT_NOT_CONNECTED.equals(type)) closed = false;
        }
        return closed ? Sent.CLOSED : Sent.FAILED;
    }

    private void onSendResult(int call, Sent result) {
        if (call != inFlight) return;
        main.removeCallbacks(sendTimeout);
        inFlight = -1;
        Bundle was = inFlightData;
        inFlightData = null;
        if (result == Sent.OK || was == null) { tries = 0; pump(); return; }
        if (result == Sent.CLOSED) {
            // The watch app is closed, or the watch away: its next hello gets the screen.
            tries = 0; open = false; waiting = null;
            return;
        }
        if (++tries > 3) { tries = 0; open = false; waiting = null; return; }
        if (waiting == null) waiting = was;
        main.postDelayed(this::pump, 700L * tries);
    }

    /* ---------- the Pebble app's service (main thread) ---------- */

    private void bind() {
        if (connection != null) return;
        String target = PebbleTrust.target(pin(), pebbleApps(), lookup);
        if (target == null) { waiting = null; startWaiting = false; return; }
        ServiceConnection c = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (connection != this) return;
                if (!target.equals(name.getPackageName())) { unbind(); return; }
                service = binder;
                boundTo = target;
                pump();
            }
            @Override public void onServiceDisconnected(ComponentName name) { if (connection == this) service = null; }
            @Override public void onBindingDied(ComponentName name) { if (connection == this) unbind(); }
            @Override public void onNullBinding(ComponentName name) { if (connection == this) unbind(); }
        };
        try {
            Intent i = new Intent(PebbleWire.INTENT_SEND_DATA).setPackage(target);
            if (ctx.bindService(i, c, Context.BIND_AUTO_CREATE)) connection = c;
            else ctx.unbindService(c);
        } catch (Exception e) {
            connection = null;
        }
        if (connection == null) { waiting = null; startWaiting = false; }
    }

    private void dropService() { if (service != null) unbind(); }

    private void unbind() {
        ServiceConnection c = connection;
        connection = null;
        service = null;
        boundTo = null;
        if (c != null) try { ctx.unbindService(c); } catch (Exception ignored) {}
    }

    /** The Pebble phone apps installed: those that offer PebbleKit 2's send service. */
    private String[] pebbleApps() {
        Set<String> pkgs = new LinkedHashSet<>();
        try {
            for (ResolveInfo r : ctx.getPackageManager().queryIntentServices(new Intent(PebbleWire.INTENT_SEND_DATA), 0)) {
                if (r.serviceInfo != null) pkgs.add(r.serviceInfo.packageName);
            }
        } catch (Exception ignored) {}
        return pkgs.toArray(new String[0]);
    }

    /** The package manager's answers for PebbleTrust. */
    private static final class PackageLookup implements PebbleTrust.Lookup {
        private final Context ctx;
        PackageLookup(Context ctx) { this.ctx = ctx; }

        @Override
        public boolean isPebbleApp(String pkg) {
            try {
                Intent i = new Intent(PebbleWire.INTENT_SEND_DATA).setPackage(pkg);
                return !ctx.getPackageManager().queryIntentServices(i, 0).isEmpty();
            } catch (Exception e) { return false; }
        }

        @Override
        public String certificate(String pkg) {
            Signature[] signers = signers(pkg);
            if (signers == null || signers.length != 1) return null;
            return sha256(signers[0].toByteArray());
        }

        @Override
        public boolean signedBy(String pkg, String cert) {
            if (pkg == null || cert == null) return false;
            PackageManager pm = ctx.getPackageManager();
            if (Build.VERSION.SDK_INT >= 28) {
                try {
                    // The current key, or one it rotated from: Android checks the lineage.
                    return pm.hasSigningCertificate(pkg, hex(cert), PackageManager.CERT_INPUT_SHA256);
                } catch (Exception e) { return false; }
            }
            return cert.equals(certificate(pkg));
        }

        @SuppressWarnings("deprecation")
        private Signature[] signers(String pkg) {
            PackageManager pm = ctx.getPackageManager();
            try {
                if (Build.VERSION.SDK_INT >= 28) {
                    PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
                    return pi.signingInfo == null ? null : pi.signingInfo.getApkContentsSigners();
                }
                return pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures;
            } catch (Exception e) { return null; }
        }

        private static String sha256(byte[] b) {
            try {
                StringBuilder s = new StringBuilder();
                for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x));
                return s.toString();
            } catch (Exception e) { return null; }
        }

        private static byte[] hex(String s) {
            byte[] out = new byte[s.length() / 2];
            for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
            return out;
        }
    }
}
