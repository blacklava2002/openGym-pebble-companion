package ch.duartesantos.opengym;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The Pebble's AppMessages as PebbleKit Android carries them (docs/PEBBLE.md): broadcasts between
 * the Pebble phone app and this one, the dictionary as JSON text ("msg_data"):
 *
 *   [{ "key": 10010, "type": "int", "length": 4, "value": 2 }, { "key": 10011, "type": "string", "length": 6, "value": "Squat" }]
 *
 * The same wire PebbleKit Android 4 writes (com.getpebble:pebblekit, PebbleDictionary.toJsonString),
 * written here so the app needs no library and no receiver that Android 14 refuses. The keys are the
 * watch app's message keys (its package.json), numbered from 10000 in that order by the Pebble SDK.
 *
 * No Android here: the JVM tests run it.
 */
final class PebbleWire {
    private PebbleWire() {}

    /** The Pebble watch app's id (openGym-pebble, its companion build's package.json). */
    static final UUID APP_UUID = UUID.fromString("6f3d2a8e-5b1c-4e7a-9d42-0c8b7a51e3f9");

    static final String ACTION_RECEIVE = "com.getpebble.action.app.RECEIVE";
    static final String ACTION_RECEIVE_ACK = "com.getpebble.action.app.RECEIVE_ACK";
    static final String ACTION_RECEIVE_NACK = "com.getpebble.action.app.RECEIVE_NACK";
    static final String ACTION_SEND = "com.getpebble.action.app.SEND";
    static final String ACTION_ACK = "com.getpebble.action.app.ACK";
    static final String ACTION_NACK = "com.getpebble.action.app.NACK";
    static final String ACTION_START = "com.getpebble.action.app.START";
    static final String ACTION_CONNECTED = "com.getpebble.action.PEBBLE_CONNECTED";
    static final String EXTRA_UUID = "uuid";
    static final String EXTRA_TRANSACTION_ID = "transaction_id";
    static final String EXTRA_MSG_DATA = "msg_data";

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
     * A view (PebbleBrain.view: message key names to numbers and text) as msg_data. Numbers go as
     * 32-bit ints (the watch reads int32), text as C strings: the terminating zero is sent along, so
     * the watch has a proper C string whether or not the phone app adds one of its own.
     */
    static String encode(JSONObject view) {
        JSONArray out = new JSONArray();
        Iterator<String> it = view.keys();
        while (it.hasNext()) {
            String name = it.next();
            Integer key = NUMBER.get(name);
            if (key == null) continue;
            Object v = view.opt(name);
            try {
                JSONObject t = new JSONObject();
                t.put("key", key);
                if (v instanceof Number) {
                    long n = Math.round(((Number) v).doubleValue());
                    t.put("type", "int");
                    t.put("length", 4);
                    t.put("value", (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, n)));
                } else if (v instanceof Boolean) {
                    t.put("type", "int");
                    t.put("length", 4);
                    t.put("value", Boolean.TRUE.equals(v) ? 1 : 0);
                } else if (v instanceof String) {
                    String s = (String) v + "\0";
                    t.put("type", "string");
                    t.put("length", s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
                    t.put("value", s);
                } else continue;
                out.put(t);
            } catch (JSONException ignored) {}
        }
        return out.toString();
    }

    /** msg_data from the watch as message key names to values (Integer or String); null when it is not one. */
    static Map<String, Object> decode(String json) {
        if (json == null || json.isEmpty()) return null;
        JSONArray a;
        try { a = new JSONArray(json); } catch (JSONException e) { return null; }
        Map<String, Object> out = new HashMap<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject t = a.optJSONObject(i);
            if (t == null) continue;
            String name = keyName(t.optInt("key", -1));
            if (name == null) continue;
            String type = t.optString("type", "");
            Object v = t.opt("value");
            if ("string".equals(type)) {
                String s = v == null ? "" : String.valueOf(v);
                int z = s.indexOf('\0');
                out.put(name, z >= 0 ? s.substring(0, z) : s);
            } else if ("int".equals(type) || "uint".equals(type)) {
                if (v instanceof Number) out.put(name, ((Number) v).intValue());
                else try { out.put(name, Integer.parseInt(String.valueOf(v))); } catch (NumberFormatException ignored) {}
            }
        }
        return out;
    }
}
