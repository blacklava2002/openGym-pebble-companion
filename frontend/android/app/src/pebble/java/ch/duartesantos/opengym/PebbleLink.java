package ch.duartesantos.opengym;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import androidx.core.content.ContextCompat;
import java.io.Serializable;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * The phone's end of the Pebble link (docs/PEBBLE.md, watch app: github.com/blacklava2002/openGym-pebble,
 * its companion build): AppMessages through the Pebble phone app, as PebbleKit Android carries them
 * (PebbleWire). One per process, started with the page's plugin (WatchBridgePlugin.load) or by the
 * Pebble app's broadcast (PebbleReceiver) when openGym was not running.
 *
 * The Pebble watch app is a thin screen, so the workout logic runs here (PebbleBrain), in the app's
 * own process, not in the page: a set logged on the wrist goes into the queue file at once, as a
 * Wear OS or Garmin watch's does, and the page applies it when it next runs. The page's snapshot
 * (WatchBridge.sendSnapshot) keeps the brain in step with the phone.
 *
 * Watch → phone: every message is acknowledged (the watch retries what was not), then handled; the
 * screen it should show goes back at once. Phone → watch: one message at a time, the newest screen
 * wins, sent only while the watch app is open (it said something and nothing came back refused).
 *
 * Without the Pebble app, or before the watch app first said hello, every call answers "no Pebble"
 * and the page sends nothing for it. Not in the F-Droid build (src/pebble is the APK's and Play's).
 */
final class PebbleLink {
    private static PebbleLink instance;

    private static final String PREFS = "opengym-pebble";
    /** How long a screen may wait for the Pebble app's answer before it counts as lost. */
    private static final long SEND_TIMEOUT_MS = 10_000;
    /** The same broadcast seen twice (by the manifest's receiver and the running one) within this, once. */
    private static final long DUPLICATE_MS = 5_000;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** The brain and the queue file are used on this thread only. */
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final PebbleBrain brain;
    private long seq;

    /** Whether the watch app has talked to this phone (remembered): the page then sends snapshots. */
    private volatile boolean installed;
    /** Whether the watch app is open now: it talked, and no screen sent since was refused. */
    private volatile boolean open;

    // Sending (main thread): one in flight, the newest waiting.
    private String waiting;
    private String inFlight;
    private int inFlightTx = -1;
    private int tries;
    private int nextTx = 0;
    private final Runnable sendTimeout = () -> onSendResult(inFlightTx, false);

    // Received broadcasts seen lately (io thread): transaction id + data, and when.
    private final Deque<Object[]> seen = new ArrayDeque<>();

    private PebbleLink(Context context) {
        ctx = context.getApplicationContext();
        SharedPreferences p = prefs();
        installed = p.getBoolean("installed", false);
        seq = p.getLong("seq", 0);
        brain = new PebbleBrain(new PebbleBrain.Storage() {
            @Override public String get(String key) { return prefs().getString(key, null); }
            @Override public void set(String key, String value) { prefs().edit().putString(key, value).apply(); }
        }, new Random());
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(PebbleWire.ACTION_RECEIVE);
            f.addAction(PebbleWire.ACTION_RECEIVE_ACK);
            f.addAction(PebbleWire.ACTION_RECEIVE_NACK);
            f.addAction(PebbleWire.ACTION_CONNECTED);
            // Exported: the Pebble phone app is another app (Android 14 wants it said).
            ContextCompat.registerReceiver(ctx, new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent intent) { onIntent(intent); }
            }, f, ContextCompat.RECEIVER_EXPORTED);
        } catch (Exception ignored) {
            // No receiver: the manifest's (PebbleReceiver) still brings the watch's messages.
        }
    }

    private SharedPreferences prefs() { return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    static synchronized PebbleLink get(Context ctx) {
        if (instance == null) instance = new PebbleLink(ctx);
        return instance;
    }

    boolean installed() { return installed; }
    boolean reachable() { return open; }

    /** A broadcast from the Pebble phone app (the running receiver or PebbleReceiver). */
    void onIntent(Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) return;
        switch (action) {
            case PebbleWire.ACTION_RECEIVE: {
                UUID uuid = uuidOf(intent);
                if (!PebbleWire.APP_UUID.equals(uuid)) return; // another watch app's
                int tx = intent.getIntExtra(PebbleWire.EXTRA_TRANSACTION_ID, -1);
                String data = intent.getStringExtra(PebbleWire.EXTRA_MSG_DATA);
                // Acknowledged at once: the watch waits for it, and sends again what was not.
                Intent ack = new Intent(PebbleWire.ACTION_ACK);
                ack.putExtra(PebbleWire.EXTRA_TRANSACTION_ID, tx);
                ctx.sendBroadcast(ack);
                io.execute(() -> handle(tx, data));
                break;
            }
            case PebbleWire.ACTION_RECEIVE_ACK: {
                int tx = intent.getIntExtra(PebbleWire.EXTRA_TRANSACTION_ID, -1);
                main.post(() -> onSendResult(tx, true));
                break;
            }
            case PebbleWire.ACTION_RECEIVE_NACK: {
                int tx = intent.getIntExtra(PebbleWire.EXTRA_TRANSACTION_ID, -1);
                main.post(() -> onSendResult(tx, false));
                break;
            }
            case PebbleWire.ACTION_CONNECTED:
                // The watch is back: if the app was open on it, it says hello again by itself.
                break;
            default:
                break;
        }
    }

    private static UUID uuidOf(Intent intent) {
        try {
            Serializable s = intent.getSerializableExtra(PebbleWire.EXTRA_UUID);
            if (s instanceof UUID) return (UUID) s;
            if (s instanceof String) return UUID.fromString((String) s);
        } catch (Exception ignored) {}
        return null;
    }

    /** io thread. */
    private void handle(int tx, String data) {
        long now = System.currentTimeMillis();
        while (!seen.isEmpty() && now - (Long) seen.peekFirst()[2] > DUPLICATE_MS) seen.pollFirst();
        for (Object[] s : seen) if ((Integer) s[0] == tx && String.valueOf(data).equals(s[1])) return;
        seen.addLast(new Object[] { tx, String.valueOf(data), now });

        Map<String, Object> msg = PebbleWire.decode(data);
        if (msg == null || msg.get("ACTION") == null) return;
        open = true;
        if (!installed) {
            installed = true;
            prefs().edit().putBoolean("installed", true).apply();
            // The page asks status again, finds a Pebble, and sends its snapshot.
            WatchBridgePlugin.notifyState();
        }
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
        try {
            Intent start = new Intent(PebbleWire.ACTION_START);
            start.putExtra(PebbleWire.EXTRA_UUID, PebbleWire.APP_UUID);
            ctx.sendBroadcast(start);
            return true;
        } catch (Exception e) { return false; }
    }

    /* ---------- to the watch: one screen at a time, the newest wins (main thread) ---------- */

    private void show(JSONObject view) {
        String data = PebbleWire.encode(view);
        main.post(() -> { waiting = data; pump(); });
    }

    private void pump() {
        if (inFlight != null || waiting == null) return;
        inFlight = waiting;
        waiting = null;
        inFlightTx = nextTx;
        nextTx = (nextTx + 1) % 256;
        try {
            Intent send = new Intent(PebbleWire.ACTION_SEND);
            send.putExtra(PebbleWire.EXTRA_UUID, PebbleWire.APP_UUID);
            send.putExtra(PebbleWire.EXTRA_TRANSACTION_ID, inFlightTx);
            send.putExtra(PebbleWire.EXTRA_MSG_DATA, inFlight);
            ctx.sendBroadcast(send);
        } catch (Exception e) {
            inFlight = null;
            return;
        }
        main.postDelayed(sendTimeout, SEND_TIMEOUT_MS);
    }

    private void onSendResult(int tx, boolean ok) {
        if (inFlight == null || tx != inFlightTx) return;
        main.removeCallbacks(sendTimeout);
        String was = inFlight;
        inFlight = null;
        if (ok) { tries = 0; pump(); return; }
        // Refused: the watch app is closed (its next hello gets the screen), or busy for a moment.
        if (++tries > 3) { tries = 0; open = false; waiting = null; return; }
        if (waiting == null) waiting = was;
        main.postDelayed(this::pump, 700L * tries);
    }
}
