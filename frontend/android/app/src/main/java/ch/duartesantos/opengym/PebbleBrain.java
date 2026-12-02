package ch.duartesantos.opengym;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The Pebble's brain, on the phone (docs/PEBBLE.md). The Pebble watch app is a thin screen: it shows
 * one screen at a time and sends button actions. This keeps the workout (PebbleSession), decides the
 * screen the watch shows next, and makes the events the page applies (the same queue file as the
 * Wear OS and Garmin watches', WatchBridgePlugin.storeEvent).
 *
 * A Java port of the Pebble app's src/pkjs/controller.js (github.com/blacklava2002/openGym-pebble),
 * where it runs in PebbleKit JS and talks to the openGym server's watch relay. Here it lives in the
 * app's own process instead: the snapshot comes from the page (WatchBridge.sendSnapshot) and the
 * events go straight into the queue file, so no server, no pairing and no open page is needed for
 * the watch to log a set.
 *
 *   watch  --AppMessage {ACTION, AID, ...}-->  PebbleLink --> here --> queue file --> page
 *   watch  <--AppMessage {SCREEN, ...}-------  PebbleLink <-- here <-- snapshot   <-- page
 *
 * No Android here (PebbleLink has that): the JVM tests run it (PebbleBrainTest).
 */
final class PebbleBrain {
    static final int S_STATUS = 0, S_START = 1, S_SET = 2, S_REST = 3, S_FINISH = 4, S_SUMMARY = 5;
    static final int A_HELLO = 1, A_PICK = 2, A_DONE = 3, A_SKIP = 4, A_REST_ADD = 5, A_REST_END = 6,
        A_FINISH_ASK = 7, A_SAVE = 8, A_DISCARD = 9, A_CONTINUE = 10, A_SUMMARY_OK = 11, A_SYNC = 12;
    /** The start list's rows (the watch's MAX_ITEMS): Continue or today's, then every other routine. */
    static final int MAX_ITEMS = 20;
    /** A summary from a copy that had not heard from the page for longer than this shows no numbers. */
    static final long STALE_MS = 60_000;

    /** Where the brain keeps its state between messages (SharedPreferences on the phone). */
    interface Storage {
        String get(String key);
        void set(String key, String value);
    }

    private static final String K_STATE = "og_state", K_UI = "og_ui";

    private final Storage storage;
    private final Random rand;
    private JSONObject state;
    private JSONObject ui;
    /** Events made since the last take(), oldest first: the link stores them in the queue file. */
    private final List<JSONObject> made = new ArrayList<>();

    PebbleBrain(Storage storage, Random rand) {
        this.storage = storage;
        this.rand = rand;
        state = PebbleSession.stateOf(read(K_STATE));
        JSONObject u = emptyUi();
        JSONObject saved = read(K_UI);
        if (saved != null) {
            java.util.Iterator<String> it = saved.keys();
            while (it.hasNext()) { String k = it.next(); PebbleSession.put(u, k, saved.opt(k)); }
        }
        ui = u;
    }

    private JSONObject read(String k) {
        try { String v = storage.get(k); return v == null || v.isEmpty() ? null : new JSONObject(v); } catch (Exception e) { return null; }
    }

    JSONObject state() { return state; }
    JSONObject ui() { return ui; }

    private void commit(JSONObject next, JSONObject ev) {
        state = next;
        storage.set(K_STATE, state.toString());
        if (ev != null) made.add(ev);
    }

    private void setUi(Object... kv) {
        for (int i = 0; i + 1 < kv.length; i += 2) PebbleSession.put(ui, (String) kv[i], kv[i + 1]);
        storage.set(K_UI, ui.toString());
    }

    /** The events made since the last call, oldest first. */
    List<JSONObject> take() {
        List<JSONObject> out = new ArrayList<>(made);
        made.clear();
        return out;
    }

    private static JSONObject emptyUi() {
        JSONObject u = new JSONObject();
        PebbleSession.put(u, "screen", "start");
        PebbleSession.put(u, "hr", hr0());
        PebbleSession.put(u, "lastAid", 0);
        PebbleSession.put(u, "ownRestEnd", 0.0);
        PebbleSession.put(u, "phoneRestSeen", 0.0);
        PebbleSession.put(u, "startList", new JSONArray());
        return u;
    }

    private static JSONObject hr0() {
        JSONObject h = new JSONObject();
        PebbleSession.put(h, "sum", 0);
        PebbleSession.put(h, "n", 0);
        PebbleSession.put(h, "max", 0);
        return h;
    }

    /* ---------- numbers and text as the watch shows them ---------- */

    /** 62.5 -> "62.5", 60 -> "60", 1.25 -> "1.25". */
    static String fmt(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "0";
        double r = Math.round(v * 100) / 100.0;
        if (r == Math.floor(r)) return Long.toString((long) r);
        return BigDecimal.valueOf(r).stripTrailingZeros().toPlainString();
    }

    /** 3125 s -> "52:05", 4000 s -> "1:06:40". */
    static String clock(double sec) {
        long s = Math.max(0, (long) Math.floor(sec));
        long h = s / 3600, m = (s % 3600) / 60, r = s % 60;
        String two = (m < 10 ? "0" : "") + m, rr = (r < 10 ? "0" : "") + r;
        return h > 0 ? h + ":" + two + ":" + rr : m + ":" + rr;
    }

    /** A volume total, short: 12480 -> "12.5k". */
    static String shortVolume(double v) {
        if (v == 0) return "0";
        if (v >= 10000) return fmt(Math.round(v / 100) / 10.0) + "k";
        return fmt(Math.round(v));
    }

    /** Text the watch can hold in one field: no tabs or newlines (they separate rows), at most n characters. */
    static String clip(Object v, int n) {
        String t = v == null ? "" : String.valueOf(v);
        t = t.replaceAll("[\\t\\n\\r]+", " ");
        return t.length() > n ? t.substring(0, n) : t;
    }

    private static final Map<Character, String> PLAIN = new HashMap<>();
    static {
        String[][] pairs = {
            { "×", "x" }, { "✕", "x" }, { "✖", "x" }, { "·", "-" }, { "•", "-" }, { "‐", "-" }, { "‑", "-" },
            { "‒", "-" }, { "–", "-" }, { "—", "-" }, { "―", "-" }, { "−", "-" }, { "‘", "'" }, { "’", "'" },
            { "‚", "'" }, { "‛", "'" }, { "′", "'" }, { "“", "\"" }, { "”", "\"" }, { "„", "\"" }, { "″", "\"" },
            { "…", "..." }, { " ", " " }, { " ", " " }, { " ", " " }, { " ", " " }, { " ", " " }, { "½", "1/2" },
            { "¼", "1/4" }, { "¾", "3/4" }, { "⅓", "1/3" }, { "⅔", "2/3" }, { "°", " deg" }, { "→", "->" },
            { "←", "<-" }, { "≤", "<=" }, { "≥", ">=" }, { "²", "2" }, { "³", "3" }, { "ß", "ss" }, { "æ", "ae" },
            { "Æ", "AE" }, { "ø", "o" }, { "Ø", "O" }, { "œ", "oe" }, { "Œ", "OE" }, { "ł", "l" }, { "Ł", "L" }
        };
        for (String[] p : pairs) PLAIN.put(p[0].charAt(0), p[1]);
    }

    /**
     * Text the watch can draw: the watch's fonts draw plain ASCII well and little else (openGym's
     * "60×10" came out with a box). Symbols as ASCII, accents taken off letters, emoji and other
     * marks dropped; a letter from another script stays, in case the watch's language pack has it.
     */
    static String plain(String v) {
        if (v == null) return "";
        boolean ascii = true;
        for (int i = 0; i < v.length(); i++) if (v.charAt(i) > 0x7e) { ascii = false; break; }
        if (ascii) return v;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            String m = c > 0x7e ? PLAIN.get(c) : null;
            if (m != null) b.append(m); else b.append(c);
        }
        String t = Normalizer.normalize(b.toString(), Normalizer.Form.NFD);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if ((c >= 0x300 && c <= 0x36f) || (c >= 0x200b && c <= 0x200f) || c == 0x2060 || (c >= 0xfe00 && c <= 0xfe0f) || (c >= 0xd800 && c <= 0xdfff)) continue;
            out.append(c);
        }
        return out.toString();
    }

    /** A view with all of its text made plain(). */
    static JSONObject plainView(JSONObject v) {
        JSONObject o = new JSONObject();
        java.util.Iterator<String> it = v.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object x = v.opt(k);
            PebbleSession.put(o, k, x instanceof String ? plain((String) x) : x);
        }
        return o;
    }

    /** A name in at most n characters, cut at a word where it can be: "Mobility and stretching" -> "Mobility and". */
    static String shortName(String v, int n) {
        String t = clip(v, 200).trim();
        if (t.length() <= n) return t;
        int cut = t.substring(0, Math.min(t.length(), n + 1)).lastIndexOf(' ');
        return (cut > n / 2.0 ? t.substring(0, cut) : t.substring(0, n)).trim();
    }

    /** String.join, which Android has only from API 26 (minSdk is 24). */
    static String join(String sep, List<String> parts) {
        StringBuilder b = new StringBuilder();
        boolean first = true;
        for (String p : parts) { if (!first) b.append(sep); b.append(p); first = false; }
        return b.toString();
    }

    /* ---------- where the workout is ---------- */

    /** The exercise and set up now: {ei, si}, si -1 when every set is done or skipped. */
    static int[] current(JSONObject s) {
        JSONObject w = s.optJSONObject("workout");
        if (w == null) return new int[] { 0, -1 };
        int n = PebbleSession.entriesOf(w).length();
        int ei = Math.max(0, Math.min(n, (int) PebbleSession.num0(s, "entryIndex")));
        for (int i = 0; i < n; i++) {
            int at = (ei + i) % n;
            int si = PebbleSession.setIndex(s, at);
            if (si >= 0) return new int[] { at, si };
        }
        return new int[] { n, -1 };
    }

    /** "2:1:L" -> {2, 1, side}; null when it is not one. */
    static Object[] parseKey(String k) {
        String[] p = String.valueOf(k == null ? "" : k).split(":", -1);
        if (p.length < 2) return null;
        try {
            int ei = Integer.parseInt(p[0]), si = Integer.parseInt(p[1]);
            if (ei < 0 || si < 0) return null;
            String side = p.length > 2 && ("L".equals(p[2]) || "R".equals(p[2])) ? p[2] : null;
            return new Object[] { ei, si, side };
        } catch (NumberFormatException e) { return null; }
    }

    /* ---------- the screens, as the watch's dictionaries (by message key name) ---------- */

    private static JSONObject statusView(String title, String text) {
        JSONObject v = new JSONObject();
        PebbleSession.put(v, "SCREEN", S_STATUS);
        PebbleSession.put(v, "TITLE", clip(title, 40));
        PebbleSession.put(v, "TEXT", clip(text, 200));
        return v;
    }

    /** The workout clock: when it started and, paused on the phone, when it stopped (epoch seconds; 0 for none). */
    private static void clockFields(JSONObject w, JSONObject out) {
        Double start = PebbleSession.num(w, "start");
        if (w == null || start == null || !(start > 0)) { PebbleSession.put(out, "WSTART", 0); PebbleSession.put(out, "WPAUSE", 0); return; }
        Double paused = PebbleSession.num(w, "pausedAt");
        PebbleSession.put(out, "WSTART", Math.round(start / 1000));
        PebbleSession.put(out, "WPAUSE", paused != null && paused > 0 ? Math.round(paused / 1000) : 0);
    }

    private static int workIndex(JSONArray sets, int si) {
        int k = 0;
        for (int i = 0; i < sets.length(); i++) {
            JSONObject x = sets.optJSONObject(i);
            if (PebbleSession.isTrue(x, "warmup")) continue;
            if (i == si) return k;
            k++;
        }
        return -1;
    }

    private static int workCount(JSONArray sets) {
        int k = 0;
        for (int i = 0; i < sets.length(); i++) if (!PebbleSession.isTrue(sets.optJSONObject(i), "warmup")) k++;
        return k;
    }

    private static boolean show(JSONObject s, String what) {
        JSONObject settings = s.optJSONObject("settings");
        JSONObject sh = settings == null ? null : settings.optJSONObject("show");
        return sh == null || !Boolean.FALSE.equals(sh.opt(what));
    }

    /** The fields of the set up now (also sent with a rest, so the watch goes on without asking). */
    private static JSONObject setFields(JSONObject s) {
        JSONObject w = s.optJSONObject("workout");
        int[] c = current(s);
        int ei = c[0], si = c[1];
        int[] p = PebbleSession.progress(s);
        JSONObject out = new JSONObject();
        PebbleSession.put(out, "PROG", p[0] + " of " + p[1] + " sets");
        PebbleSession.put(out, "ALLDONE", p[0] >= p[1] ? 1 : 0);
        clockFields(w, out);
        if (w == null || si < 0) { PebbleSession.put(out, "SKEY", ""); return out; }
        JSONObject e = PebbleSession.entriesOf(w).optJSONObject(ei);
        JSONArray sets = PebbleSession.setsOf(e);
        JSONObject row = sets.optJSONObject(si);
        String side = PebbleSession.sideUp(row);
        JSONObject src = side != null ? row.optJSONObject("sides").optJSONObject(side) : row;
        String wunit = PebbleSession.str(w, "unit");
        if (wunit == null) wunit = "kg";
        String unit = PebbleSession.weightUnit(e, wunit);
        String tag = side != null ? ("L".equals(side) ? "Left" : "Right") : (PebbleSession.str(e, "group") != null ? "Superset" : "");
        String sub = PebbleSession.isTrue(row, "warmup") ? "Warm-up"
            : "Set " + (workIndex(sets, si) + 1) + " of " + workCount(sets) + (tag.isEmpty() ? "" : ", " + tag);
        Double sw = PebbleSession.num(src, "w"), sr = PebbleSession.num(src, "r");
        double wv = sw != null ? sw : PebbleSession.num0(row, "w");
        double rv = sr != null ? sr : PebbleSession.num0(row, "r");
        PebbleSession.put(out, "SKEY", ei + ":" + si + ":" + (side == null ? "" : side));
        PebbleSession.put(out, "TITLE", clip(PebbleSession.str(e, "name"), 60));
        PebbleSession.put(out, "SUB", clip(sub, 40));
        String mode = PebbleSession.str(e, "mode");
        PebbleSession.put(out, "MODE", "time".equals(mode) ? 1 : "cardio".equals(mode) ? 2 : 0);
        PebbleSession.put(out, "W", Math.round(wv * 100));
        PebbleSession.put(out, "R", Math.round(rv));
        PebbleSession.put(out, "SEC", Math.round(PebbleSession.num0(row, "sec")));
        PebbleSession.put(out, "STEP", Math.round(PebbleSession.stepOf(e, wunit) * 100));
        PebbleSession.put(out, "UNIT", PebbleSession.isTrue(e, "bodyweight") ? "+" + unit : unit);
        String last = PebbleSession.str(e, "last");
        PebbleSession.put(out, "LAST", show(s, "last") && last != null && !last.isEmpty() ? clip("Last: " + last, 40) : "");
        PebbleSession.put(out, "HR_SHOW", show(s, "hr") ? 1 : 0);
        return out;
    }

    private JSONObject startView() {
        JSONObject s = state;
        List<String[]> rows = new ArrayList<>();
        JSONArray list = new JSONArray();
        JSONObject w = s.optJSONObject("workout");
        if (w != null) {
            int[] p = PebbleSession.progress(s);
            String name = PebbleSession.str(w, "name");
            rows.add(new String[] { "Continue workout", (name == null || name.isEmpty() ? "Workout" : name) + ", " + p[0] + "/" + p[1] });
            list.put(PebbleSession.put(new JSONObject(), "kind", "continue"));
        }
        JSONObject ready = s.optJSONObject("ready");
        JSONObject today = ready == null ? null : ready.optJSONObject("today");
        JSONArray others = ready == null ? null : ready.optJSONArray("others");
        if (others == null) others = new JSONArray();
        boolean hasToday = today != null && PebbleSession.entriesOf(today).length() > 0;
        if (w == null && hasToday) {
            String name = PebbleSession.str(today, "name");
            rows.add(new String[] { name == null || name.isEmpty() ? "Today's workout" : name, "Today, " + PebbleSession.entriesOf(today).length() + " exercises" });
            list.put(PebbleSession.put(new JSONObject(), "kind", "today"));
        }
        if (w == null) {
            for (int i = 0; i < others.length() && rows.size() < MAX_ITEMS; i++) {
                JSONObject r = others.optJSONObject(i);
                int n = PebbleSession.entriesOf(r).length();
                if (n == 0) continue;
                String name = PebbleSession.str(r, "name");
                String folder = PebbleSession.str(r, "folder");
                rows.add(new String[] { name == null || name.isEmpty() ? "Workout" : name, (folder != null ? shortName(folder, 18) + ", " : "") + n + " exercises" });
                JSONObject item = PebbleSession.put(new JSONObject(), "kind", "other");
                PebbleSession.put(item, "idx", i);
                list.put(item);
            }
        }
        setUi("startList", list);
        JSONObject st = s.optJSONObject("streak");
        String note = "";
        if (w == null && rows.isEmpty()) note = "Plan a routine in openGym";
        else if (w == null && !hasToday) note = "Rest day";
        StringBuilder items = new StringBuilder();
        for (String[] r : rows) {
            if (items.length() > 0) items.append('\n');
            // Short enough that 20 rows fit the watch's buffer (1400 bytes): 28 + 1 + 34 + 1 a row at most.
            items.append(clip(r[0], 28)).append('\t').append(clip(r[1], 34));
        }
        JSONObject v = new JSONObject();
        PebbleSession.put(v, "SCREEN", S_START);
        PebbleSession.put(v, "STREAK", st == null ? 0 : (int) PebbleSession.num0(st, "weeks"));
        PebbleSession.put(v, "STREAK_ON", PebbleSession.isTrue(st, "thisWeekDone") ? 1 : 0);
        PebbleSession.put(v, "ITEMS", items.toString());
        PebbleSession.put(v, "TEXT", note);
        return v;
    }

    private static JSONObject summaryView(JSONObject m) {
        JSONObject v = new JSONObject();
        PebbleSession.put(v, "SCREEN", S_SUMMARY);
        String name = PebbleSession.str(m, "name");
        PebbleSession.put(v, "SUB", clip(name == null || name.isEmpty() ? "Workout" : name, 40));
        if (PebbleSession.isTrue(m, "stale")) {
            PebbleSession.put(v, "TITLE", "Ended on your phone");
            PebbleSession.put(v, "TEXT", "Saved in openGym. Your phone has the full summary.");
            return v;
        }
        List<String> lines = new ArrayList<>();
        Double d = PebbleSession.num(m, "duration");
        lines.add((d != null ? clock(d) : "0:00") + "   " + (int) PebbleSession.num0(m, "sets") + " sets   " + shortVolume(PebbleSession.num0(m, "volume")) + " " + PebbleSession.str(m, "unit"));
        int hrAvg = (int) PebbleSession.num0(m, "hrAvg");
        if (hrAvg > 0) lines.add("Heart rate " + hrAvg + " avg / " + (int) PebbleSession.num0(m, "hrMax") + " max");
        List<String> prs = PebbleSession.strings(m.optJSONArray("prs"));
        if (!prs.isEmpty()) {
            String t = "PRs: " + join(", ", prs.subList(0, Math.min(2, prs.size()))) + (prs.size() > 2 ? " +" + (prs.size() - 2) : "");
            lines.add(t);
        }
        PebbleSession.put(v, "TITLE", PebbleSession.isTrue(m, "endedOnPhone") ? "Ended on your phone" : "Workout saved");
        PebbleSession.put(v, "TEXT", clip(join("\n", lines), 200));
        return v;
    }

    /** The screen the watch should show now, its text plain. */
    JSONObject view(long now) { return plainView(rawView(now)); }

    private JSONObject rawView(long now) {
        JSONObject s = state;
        String screen = PebbleSession.str(ui, "screen");
        JSONObject summary = ui.optJSONObject("summary");
        if ("summary".equals(screen) && summary != null) return summaryView(summary);
        JSONObject w = s.optJSONObject("workout");
        if (w == null) {
            if (!PebbleSession.isTrue(s, "synced")) return statusView("Open openGym", "Open openGym on your phone once, so the watch gets your routines.");
            return startView();
        }
        if ("start".equals(screen)) return startView();
        JSONObject f = setFields(s);
        JSONObject rest = ui.optJSONObject("rest");
        if ("rest".equals(screen) && rest != null && PebbleSession.num0(rest, "endsAt") > now) {
            int[] c = current(s);
            JSONObject e = PebbleSession.entriesOf(w).optJSONObject(c[0]);
            JSONObject nrow = e != null && c[1] >= 0 ? PebbleSession.setsOf(e).optJSONObject(c[1]) : null;
            String nword = nrow != null && PebbleSession.isTrue(nrow, "warmup") ? "warm-up" : "set " + (nrow != null ? workIndex(PebbleSession.setsOf(e), c[1]) + 1 : 0);
            String nextLine = show(s, "next") && nrow != null ? clip("Next: " + PebbleSession.str(e, "name") + ", " + nword, 60) : "";
            PebbleSession.put(f, "SCREEN", S_REST);
            PebbleSession.put(f, "REST_END", Math.round(PebbleSession.num0(rest, "endsAt") / 1000));
            PebbleSession.put(f, "REST_TOTAL", Math.max(1, Math.round(PebbleSession.num0(rest, "total"))));
            PebbleSession.put(f, "NEXT", nextLine);
            JSONObject settings = s.optJSONObject("settings");
            PebbleSession.put(f, "HAPTIC", settings == null || !Boolean.FALSE.equals(settings.opt("restHaptics")) ? 1 : 0);
            return f;
        }
        String skey = PebbleSession.str(f, "SKEY");
        if ("finish".equals(screen) || skey == null || skey.isEmpty()) {
            JSONObject v = new JSONObject();
            boolean all = PebbleSession.num0(f, "ALLDONE") != 0;
            PebbleSession.put(v, "SCREEN", S_FINISH);
            PebbleSession.put(v, "TITLE", all ? "All sets done" : "Finish workout?");
            PebbleSession.put(v, "SUB", PebbleSession.str(f, "PROG"));
            PebbleSession.put(v, "PROG", PebbleSession.str(f, "PROG"));
            PebbleSession.put(v, "ALLDONE", all ? 1 : 0);
            PebbleSession.put(v, "WSTART", f.opt("WSTART"));
            PebbleSession.put(v, "WPAUSE", f.opt("WPAUSE"));
            return v;
        }
        PebbleSession.put(f, "SCREEN", S_SET);
        return f;
    }

    /* ---------- the watch's actions ---------- */

    private JSONObject addHr(int avg, int max) {
        JSONObject h = ui.optJSONObject("hr");
        if (h == null) h = hr0();
        if (avg <= 0 || max <= 0) return h;
        JSONObject o = new JSONObject();
        PebbleSession.put(o, "sum", (int) PebbleSession.num0(h, "sum") + avg);
        PebbleSession.put(o, "n", (int) PebbleSession.num0(h, "n") + 1);
        PebbleSession.put(o, "max", Math.max((int) PebbleSession.num0(h, "max"), max));
        return o;
    }

    private int[] hrTotal() {
        JSONObject h = ui.optJSONObject("hr");
        int n = (int) PebbleSession.num0(h, "n");
        if (n <= 0) return new int[] { 0, 0 };
        return new int[] { (int) Math.round(PebbleSession.num0(h, "sum") / n), (int) PebbleSession.num0(h, "max") };
    }

    /**
     * Is set `si` of `e` a warm-up with another warm-up after it? openGym rests between ramp sets by
     * the exercise's or the profile's warm-up rest (supersetFlow.js warmupRestSecFor), often no timer
     * at all, and neither is in the watch snapshot. So the watch starts no rest of its own there:
     * when the phone does start one, it comes in with the next snapshot like any rest started on the
     * phone. The last warm-up, into the first work set, rests like a work set, as on the phone.
     */
    static boolean rampRest(JSONObject e, int si) {
        JSONArray sets = PebbleSession.setsOf(e);
        JSONObject row = sets.optJSONObject(si);
        if (row == null || !PebbleSession.isTrue(row, "warmup")) return false;
        for (int i = si + 1; i < sets.length(); i++) if (!PebbleSession.isTrue(sets.optJSONObject(i), "done")) return PebbleSession.isTrue(sets.optJSONObject(i), "warmup");
        return false;
    }

    private static int intOf(Map<String, Object> msg, String k) {
        Object v = msg.get(k);
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    private JSONObject rest(double endsAt, double total) {
        JSONObject r = new JSONObject();
        PebbleSession.put(r, "endsAt", endsAt);
        PebbleSession.put(r, "total", total);
        return r;
    }

    /**
     * One message from the watch, its keys by name (ACTION, AID, ...). Whether it made an event
     * (take() has it). The caller sends view() after, every time: the watch waits for it.
     */
    boolean handle(Map<String, Object> msg, long now) {
        int a = intOf(msg, "ACTION");
        int aid = intOf(msg, "AID");
        int lastAid = (int) PebbleSession.num0(ui, "lastAid");
        String screen = PebbleSession.str(ui, "screen");
        if (a == A_HELLO) {
            // The watch's counter: lower than ours means the watch app was reinstalled, start over from it.
            if (aid < lastAid) setUi("lastAid", aid);
            JSONObject rest = ui.optJSONObject("rest");
            // A fresh launch: a summary seen before is not shown again.
            if ("summary".equals(screen)) { screen = "start"; ui.remove("summary"); }
            boolean hasW = state.optJSONObject("workout") != null;
            if (hasW && ("start".equals(screen) || ("rest".equals(screen) && !(rest != null && PebbleSession.num0(rest, "endsAt") > now)))) screen = "set";
            if (!hasW) screen = "start";
            setUi("screen", screen);
            return false;
        }
        // Every other action is applied once: the watch sends again what it is not sure arrived.
        if (aid != 0) {
            if (aid <= lastAid) return false;
            setUi("lastAid", aid);
        }
        int atSec = intOf(msg, "AT");
        double at = atSec > 0 ? atSec * 1000.0 : now;
        JSONObject s = state;
        JSONObject w = s.optJSONObject("workout");
        Object[] res;
        switch (a) {
            case A_PICK: {
                JSONArray list = ui.optJSONArray("startList");
                JSONObject item = list == null ? null : list.optJSONObject(intOf(msg, "IDX"));
                if (item == null) return false;
                String kind = PebbleSession.str(item, "kind");
                if ("continue".equals(kind)) { if (w != null) setUi("screen", "set"); return false; }
                if (w != null) return false;
                JSONObject ready = s.optJSONObject("ready");
                JSONObject session = null;
                if (ready != null) session = "today".equals(kind) ? ready.optJSONObject("today") : (ready.optJSONArray("others") == null ? null : ready.optJSONArray("others").optJSONObject((int) PebbleSession.num0(item, "idx")));
                if (session == null || PebbleSession.entriesOf(session).length() == 0) return false;
                res = PebbleSession.start(s, session, PebbleSession.makeId("watch", at, rand), at, PebbleSession.makeId("ev", at, rand));
                commit((JSONObject) res[0], (JSONObject) res[1]);
                ui.remove("rest");
                ui.remove("summary");
                setUi("screen", "set", "hr", hr0());
                return true;
            }
            case A_DONE: {
                Object[] k = parseKey((String) msg.get("SKEY"));
                if (w == null || k == null) return false;
                int ei = (Integer) k[0], si = (Integer) k[1];
                JSONObject e = PebbleSession.entriesOf(w).optJSONObject(ei);
                JSONObject row = e == null ? null : PebbleSession.setsOf(e).optJSONObject(si);
                if (row == null) return false;
                boolean timed = PebbleSession.isTimed(e);
                PebbleSession.Tick t = new PebbleSession.Tick();
                t.ei = ei;
                t.si = si;
                t.side = (String) k[2];
                t.w = timed ? null : intOf(msg, "W") / 100.0;
                t.r = timed ? null : (double) intOf(msg, "R");
                t.sec = timed ? (double) intOf(msg, "SEC") : null;
                t.at = at;
                t.id = PebbleSession.makeId("ev", at, rand);
                int ha = intOf(msg, "HR_AVG"), hm = intOf(msg, "HR_MAX");
                if (ha > 0 && hm > 0) { t.hrAvg = ha; t.hrMax = hm; }
                res = PebbleSession.tick(s, t);
                if (res[1] == null) return false;
                JSONObject ticked = (JSONObject) res[0];
                int[] nx = PebbleSession.next(ticked, ei, si);
                JSONObject withIdx = PebbleSession.copy(ticked);
                PebbleSession.put(withIdx, "entryIndex", nx[0]);
                commit(withIdx, (JSONObject) res[1]);
                int count = PebbleSession.entriesOf(ticked.optJSONObject("workout")).length();
                double restSec = 0;
                if (!rampRest(e, si)) {
                    Double er = PebbleSession.num(e, "restSec"), wr = PebbleSession.num(ticked.optJSONObject("workout"), "restSec"), sr = PebbleSession.num(ticked, "restSec");
                    restSec = er != null && er != 0 ? er : wr != null && wr != 0 ? wr : sr != null ? sr : 0;
                }
                double endsAt = at + restSec * 1000;
                JSONObject hr = addHr(t.hrAvg, t.hrMax);
                if (nx[1] == 1 && restSec > 0 && nx[0] < count && endsAt > now) {
                    setUi("screen", "rest", "rest", rest(endsAt, restSec), "ownRestEnd", endsAt, "hr", hr);
                } else {
                    ui.remove("rest");
                    setUi("screen", nx[0] >= count ? "finish" : "set", "hr", hr);
                }
                return true;
            }
            case A_SKIP: {
                Object[] k = parseKey((String) msg.get("SKEY"));
                if (w == null || k == null) return false;
                int ei = (Integer) k[0], si = (Integer) k[1];
                JSONObject skipped = PebbleSession.skip(s, ei, si);
                int[] nx = PebbleSession.next(skipped, ei, si);
                JSONObject next = PebbleSession.copy(skipped);
                PebbleSession.put(next, "entryIndex", nx[0]);
                commit(next, null);
                ui.remove("rest");
                setUi("screen", nx[0] >= PebbleSession.entriesOf(skipped.optJSONObject("workout")).length() ? "finish" : "set");
                return false;
            }
            case A_REST_ADD: {
                JSONObject r = ui.optJSONObject("rest");
                if (r != null) {
                    JSONObject r2 = rest(PebbleSession.num0(r, "endsAt") + 15000, PebbleSession.num0(r, "total") + 15);
                    setUi("rest", r2, "ownRestEnd", PebbleSession.num0(r2, "endsAt"));
                }
                return false;
            }
            case A_REST_END:
                ui.remove("rest");
                setUi("screen", w != null ? "set" : "start");
                return false;
            case A_FINISH_ASK:
                if (w != null) { ui.remove("rest"); setUi("screen", "finish"); }
                return false;
            case A_CONTINUE:
                setUi("screen", w != null ? "set" : "start");
                return false;
            case A_SAVE:
            case A_DISCARD: {
                if (w == null) { setUi("screen", "start"); return false; }
                boolean discard = a == A_DISCARD;
                res = PebbleSession.finish(s, at, PebbleSession.makeId("ev", at, rand), discard);
                commit((JSONObject) res[0], (JSONObject) res[1]);
                ui.remove("rest");
                if (discard) { ui.remove("summary"); setUi("screen", "start"); }
                else { int[] h = hrTotal(); setUi("screen", "summary", "summary", PebbleSession.summary(w, at, h[0], h[1], false)); }
                return true;
            }
            case A_SUMMARY_OK:
                ui.remove("summary");
                setUi("screen", "start");
                return false;
            case A_SYNC:
            default:
                return false;
        }
    }

    /* ---------- the page's snapshot ---------- */

    private static boolean near(double a, double b, double ms) { return a != 0 && b != 0 && Math.abs(a - b) <= ms; }

    /**
     * A snapshot from the page (WatchBridge.sendSnapshot's json). Whether the watch's screen may have
     * changed (the caller sends view()).
     */
    boolean onSnapshot(String json, long now) {
        JSONObject snap = PebbleSession.parseSnapshot(json);
        if (snap == null) return false;
        JSONObject before = state.optJSONObject("workout");
        double beforeAt = PebbleSession.num0(state, "syncedAt");
        commit(PebbleSession.applySnapshot(state, snap, now), null);
        afterSnapshot(before, now, beforeAt);
        return true;
    }

    /** What a snapshot changed for the screen on the watch. */
    private void afterSnapshot(JSONObject before, long now, double beforeAt) {
        JSONObject s = state;
        String screen = PebbleSession.str(ui, "screen");
        JSONObject w = s.optJSONObject("workout");
        if (before != null && w == null && ("set".equals(screen) || "rest".equals(screen) || "finish".equals(screen))) {
            // Finished or discarded on the phone while the watch had it. A copy that had not heard from
            // the page for a while may miss sets logged there: no numbers from it then.
            int[] h = hrTotal();
            JSONObject m = PebbleSession.summary(before, now, h[0], h[1], true);
            if (!(beforeAt > 0) || now - beforeAt > STALE_MS) PebbleSession.put(m, "stale", true);
            ui.remove("rest");
            setUi("screen", "summary", "summary", m);
            return;
        }
        if ("set".equals(screen) && w != null) {
            // A rest started on the phone runs here too, once; the phone's copy of our own rest does not.
            JSONObject r = w.optJSONObject("rest");
            double endsAt = PebbleSession.num0(r, "endsAt");
            if (r != null && endsAt > now + 1500 && !near(endsAt, PebbleSession.num0(ui, "ownRestEnd"), 3000) && !near(endsAt, PebbleSession.num0(ui, "phoneRestSeen"), 1500)) {
                setUi("screen", "rest", "rest", rest(endsAt, Math.max(1, (endsAt - now) / 1000)), "phoneRestSeen", endsAt);
            }
        }
    }

    /** Whether a workout runs here (for the link: the watch app is worth opening). */
    boolean hasWorkout() { return state.optJSONObject("workout") != null; }
}
