package ch.duartesantos.opengym;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.json.JSONObject;

/**
 * The Pebble's AppMessages as PebbleKit Android 2 carries them (docs/PEBBLE.md): a bound service
 * on each side (the Pebble phone app's and openGym's PebbleListenerService), one call each way
 * ("UniversalRequestResponse"), a Bundle in and a Bundle back. The AppMessage dictionary is its key
 * numbers to values; PebbleKit2 (src/pebble) turns it into the Bundle.
 *
 * The keys are the watch app's message keys (its package.json), numbered from 10000 in that order
 * by the Pebble SDK.
 *
 * No Android here: the JVM tests run it.
 */
final class PebbleWire {
    private PebbleWire() {}

    /** The Pebble watch app's id (openGym-pebble, its companion build's package.json). */
    static final UUID APP_UUID = UUID.fromString("6f3d2a8e-5b1c-4e7a-9d42-0c8b7a51e3f9");

    // PebbleKit Android 2 (io.rebble.pebblekit2, Apache-2.0): the names both apps agree on.
    /** The Pebble phone app's service, bound to send to the watch. */
    static final String INTENT_SEND_DATA = "io.rebble.pebblekit2.SEND_DATA_TO_WATCH";
    /** openGym's service, bound by the Pebble phone app to bring what the watch sent. */
    static final String INTENT_RECEIVE_DATA = "io.rebble.pebblekit2.RECEIVE_DATA_FROM_WATCH";
    static final String BINDER_REQUEST = "io.rebble.pebblekit2.common.UniversalRequestResponse";
    static final String BINDER_CALLBACK = "io.rebble.pebblekit2.common.SendDataCallback";

    static final String KEY_ACTION = "ACTION";
    static final String KEY_WATCHAPP_UUID = "WATCHAPP_UUID";
    static final String KEY_WATCHES_ID = "WATCHES_ID";
    static final String KEY_WATCH_ID = "WATCH_ID";
    static final String KEY_DATA_DICTIONARY = "DATA_DICTIONARY";
    /** The transmission results (sending) and the receive result (receiving) share this key. */
    static final String KEY_RESULTS = "TRANSMISSION_RESULTS";
    static final String KEY_TYPE = "TYPE";

    static final String ACTION_SEND_DATA_TO_WATCH = "SEND_DATA_TO_WATCH";
    static final String ACTION_RECEIVE_DATA_FROM_WATCH = "ACTION_RECEIVE_DATA_FROM_WATCH";
    static final String ACTION_APP_OPENED = "APP_OPENED";
    static final String ACTION_APP_CLOSED = "APP_CLOSED";
    static final String ACTION_START_APP = "START_APP";

    static final String RESULT_ACK = "ACK";
    static final String RESULT_NACK = "NACK";
    static final String SENT_OK = "SUCCESS";
    static final String SENT_OTHER_APP_OPEN = "FAILED_DIFFERENT_APP_OPEN";
    static final String SENT_NOT_CONNECTED = "FAILED_WATCH_NOT_CONNECTED";

    /** The watch app's message keys, in its package.json's order (10000, 10001, ...). */
    static final String[] KEYS = {
        "ACTION", "AID", "AT", "IDX", "SKEY", "W", "R", "SEC", "HR_AVG", "HR_MAX",
        "SCREEN", "TITLE", "SUB", "TEXT", "STREAK", "STREAK_ON", "ITEMS",
        "MODE", "STEP", "UNIT", "LAST", "HR_SHOW", "PROG", "ALLDONE",
        "REST_END", "REST_TOTAL", "NEXT", "HAPTIC",
        "WSTART", "WPAUSE"
    };
    static final int FIRST_KEY = 10000;

    private static final Map<String, Integer> NUMBER = new HashMap<>();
    static { for (int i = 0; i < KEYS.length; i++) NUMBER.put(KEYS[i], FIRST_KEY + i); }

    static Integer keyNumber(String name) { return NUMBER.get(name); }

    static String keyName(int number) {
        int i = number - FIRST_KEY;
        return i >= 0 && i < KEYS.length ? KEYS[i] : null;
    }

    /**
     * A view (PebbleBrain.view: message key names to numbers and text) as the AppMessage dictionary:
     * key numbers to Integer (sent as Int32, the watch reads int32) or String. Text carries its
     * terminating zero, so the watch has a proper C string whether or not the phone app adds one.
     */
    static Map<Integer, Object> toDictionary(JSONObject view) {
        Map<Integer, Object> out = new LinkedHashMap<>();
        Iterator<String> it = view.keys();
        while (it.hasNext()) {
            String name = it.next();
            Integer key = NUMBER.get(name);
            if (key == null) continue;
            Object v = view.opt(name);
            if (v instanceof Number) {
                long n = Math.round(((Number) v).doubleValue());
                out.put(key, (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, n)));
            } else if (v instanceof Boolean) {
                out.put(key, Boolean.TRUE.equals(v) ? 1 : 0);
            } else if (v instanceof String) {
                out.put(key, (String) v + "\0");
            }
        }
        return out;
    }

    /**
     * The watch's dictionary (key numbers to Long, from any integer type, or String) as message key
     * names to Integer or String; keys that are not the watch app's are left out.
     */
    static Map<String, Object> fromDictionary(Map<Integer, Object> dict) {
        Map<String, Object> out = new HashMap<>();
        if (dict == null) return out;
        for (Map.Entry<Integer, Object> e : dict.entrySet()) {
            String name = e.getKey() == null ? null : keyName(e.getKey());
            if (name == null) continue;
            Object v = e.getValue();
            if (v instanceof String) {
                String s = (String) v;
                int z = s.indexOf('\0');
                out.put(name, z >= 0 ? s.substring(0, z) : s);
            } else if (v instanceof Number) {
                out.put(name, ((Number) v).intValue());
            }
        }
        return out;
    }
}
