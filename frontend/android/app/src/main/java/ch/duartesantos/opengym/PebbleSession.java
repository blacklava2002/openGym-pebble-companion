package ch.duartesantos.opengym;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The workout as the Pebble's phone half keeps it (docs/PEBBLE.md): a Java port of the Pebble app's
 * src/pkjs/session.js (github.com/blacklava2002/openGym-pebble), itself a port of the Zepp OS
 * watch's watch-zepp/lib/session.js. It reads the page's watch snapshot (lib/watch-sync.js
 * buildSnapshot) and makes the events every watch sends.
 *
 * The state is plain JSON in the same shape as the JavaScript's, so it is saved as it is
 * (PebbleBrain.Storage). Absent means null. Every function returns a new object and leaves its
 * arguments as they were (copies, not shared children): the brain keeps the workout from before a
 * snapshot to compare with the one after it.
 *
 * No Android here: plain org.json, so the JVM tests (PebbleBrainTest) run it.
 */
final class PebbleSession {
    private PebbleSession() {}

    /* ---------- JSON helpers ---------- */

    static Double num(Object v) {
        if (!(v instanceof Number)) return null;
        double d = ((Number) v).doubleValue();
        return Double.isNaN(d) || Double.isInfinite(d) ? null : d;
    }

    static Double num(JSONObject o, String k) { return o == null ? null : num(o.opt(k)); }

    static double num0(JSONObject o, String k) { Double d = num(o, k); return d == null ? 0 : d; }

    static String str(Object v) {
        if (v == null || v == JSONObject.NULL) return null;
        if (v instanceof String) return (String) v;
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
        }
        return String.valueOf(v);
    }

    static String str(JSONObject o, String k) { return o == null ? null : str(o.opt(k)); }

    static boolean isTrue(JSONObject o, String k) { return o != null && Boolean.TRUE.equals(o.opt(k)); }

    static JSONObject obj(Object v) { return v instanceof JSONObject ? (JSONObject) v : null; }

    static JSONObject copy(JSONObject o) {
        if (o == null) return null;
        try { return new JSONObject(o.toString()); } catch (JSONException e) { return new JSONObject(); }
    }

    static JSONArray copy(JSONArray a) {
        if (a == null) return null;
        try { return new JSONArray(a.toString()); } catch (JSONException e) { return new JSONArray(); }
    }

    /** put that takes null as "leave it out" (org.json's own put(k, null) removes the key too). */
    static JSONObject put(JSONObject o, String k, Object v) {
        try {
            if (v == null) o.remove(k);
            else if (v instanceof Double) o.put(k, ((Double) v).doubleValue());
            else o.put(k, v);
        } catch (JSONException ignored) {}
        return o;
    }

    static List<String> strings(JSONArray a) {
        List<String> out = new ArrayList<>();
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) { String s = str(a.opt(i)); if (s != null) out.add(s); }
        return out;
    }

    static JSONArray array(List<?> l) { JSONArray a = new JSONArray(); for (Object o : l) a.put(o); return a; }

    static boolean includes(JSONArray a, String v) {
        if (a == null || v == null) return false;
        for (int i = 0; i < a.length(); i++) if (v.equals(str(a.opt(i)))) return true;
        return false;
    }

    static JSONArray entriesOf(JSONObject w) { JSONArray a = w == null ? null : w.optJSONArray("entries"); return a == null ? new JSONArray() : a; }

    static JSONArray setsOf(JSONObject e) { JSONArray a = e == null ? null : e.optJSONArray("sets"); return a == null ? new JSONArray() : a; }

    /* ---------- reading the phone's JSON ---------- */

    private static JSONObject sideRow(JSONObject v) {
        JSONObject o = new JSONObject();
        put(o, "w", num(v, "w"));
        put(o, "r", num(v, "r"));
        put(o, "done", isTrue(v, "done"));
        return o;
    }

    private static JSONObject setRow(Object v0) {
        JSONObject v = obj(v0);
        if (v == null) v = new JSONObject();
        JSONObject row = new JSONObject();
        put(row, "w", num(v, "w"));
        put(row, "r", num(v, "r"));
        put(row, "sec", num(v, "sec"));
        put(row, "done", isTrue(v, "done"));
        put(row, "warmup", isTrue(v, "warmup"));
        put(row, "at", num(v, "at"));
        JSONObject sides = v.optJSONObject("sides");
        if (sides != null) {
            JSONObject s = new JSONObject();
            put(s, "L", sideRow(sides.optJSONObject("L")));
            put(s, "R", sideRow(sides.optJSONObject("R")));
            put(row, "sides", s);
        }
        return row;
    }

    private static JSONObject entry(Object v0) {
        JSONObject v = obj(v0);
        if (v == null || v.opt("id") == null || v.opt("id") == JSONObject.NULL) return null;
        JSONObject e = new JSONObject();
        String id = str(v, "id");
        put(e, "id", id);
        String name = str(v, "name");
        put(e, "name", name != null && !name.isEmpty() ? name : id);
        String mode = str(v, "mode");
        put(e, "mode", "time".equals(mode) || "cardio".equals(mode) ? mode : "reps");
        put(e, "restSec", num(v, "restSec"));
        put(e, "last", str(v, "last"));
        JSONArray sets = new JSONArray();
        JSONArray in = v.optJSONArray("sets");
        if (in != null) for (int i = 0; i < in.length(); i++) sets.put(setRow(in.opt(i)));
        put(e, "sets", sets);
        if (isTrue(v, "bodyweight")) put(e, "bodyweight", true);
        if (isTrue(v, "perSide")) put(e, "perSide", true);
        if (v.opt("group") != null && v.opt("group") != JSONObject.NULL) put(e, "group", str(v, "group"));
        JSONObject best = v.optJSONObject("best");
        if (best != null) {
            JSONObject b = new JSONObject();
            put(b, "w", num(best, "w"));
            put(b, "r", num(best, "r"));
            put(b, "sec", num(best, "sec"));
            put(e, "best", b);
        }
        if (isTrue(v, "assisted")) put(e, "assisted", true);
        put(e, "step", num(v, "step"));
        String unit = str(v, "unit");
        if ("kg".equals(unit) || "lb".equals(unit)) put(e, "unit", unit);
        return e;
    }

    private static JSONArray entries(Object v) {
        JSONArray out = new JSONArray();
        if (!(v instanceof JSONArray)) return out;
        JSONArray a = (JSONArray) v;
        for (int i = 0; i < a.length(); i++) { JSONObject e = entry(a.opt(i)); if (e != null) out.put(e); }
        return out;
    }

    private static JSONObject readySession(Object v0) {
        JSONObject v = obj(v0);
        if (v == null) return null;
        JSONObject o = new JSONObject();
        put(o, "routineIds", array(strings(v.optJSONArray("routineIds"))));
        String name = str(v, "name");
        put(o, "name", name == null ? "" : name);
        put(o, "entries", entries(v.opt("entries")));
        if (v.opt("healthType") != null && v.opt("healthType") != JSONObject.NULL) put(o, "healthType", str(v, "healthType"));
        // The routine's folder on the phone's Plan (openGym 1.4.6), shown under its name.
        String folder = str(v, "folder");
        if (v.opt("folder") instanceof String && !folder.trim().isEmpty()) put(o, "folder", folder.trim());
        return o;
    }

    private static JSONObject active(Object v0, String unit) {
        JSONObject v = obj(v0);
        if (v == null) return null;
        JSONArray es = entries(v.opt("entries"));
        JSONObject o = new JSONObject();
        put(o, "id", str(v, "id"));
        String name = str(v, "name");
        put(o, "name", name == null ? "" : name);
        String u = str(v, "unit");
        put(o, "unit", "lb".equals(u) ? "lb" : "kg".equals(u) ? "kg" : unit);
        put(o, "cur", Math.max(0, Math.min(es.length() - 1, (int) Math.floor(num0(v, "cur")))));
        Double rs = num(v, "restSec");
        put(o, "restSec", rs == null || rs == 0 ? 0.0 : rs);
        JSONObject rest = v.optJSONObject("rest");
        Double endsAt = num(rest, "endsAt");
        if (endsAt != null && endsAt != 0) put(o, "rest", put(new JSONObject(), "endsAt", endsAt));
        put(o, "entries", es);
        put(o, "start", num(v, "start"));
        put(o, "pausedAt", num(v, "pausedAt"));
        put(o, "activeAt", num(v, "activeAt"));
        return o;
    }

    /** The phone's snapshot (its JSON text), or null when it is not one. */
    static JSONObject parseSnapshot(String json) {
        if (json == null) return null;
        JSONObject o;
        try { o = new JSONObject(json); } catch (JSONException e) { return null; }
        String unit = "lb".equals(str(o, "unit")) ? "lb" : "kg";
        JSONObject snap = new JSONObject();
        Double v = num(o, "v");
        put(snap, "v", v == null || v == 0 ? 1.0 : v);
        put(snap, "unit", unit);
        put(snap, "restSec", num(o, "restSec"));
        put(snap, "active", active(o.opt("active"), unit));
        JSONObject ready = o.optJSONObject("ready");
        if (ready != null) {
            JSONObject r = new JSONObject();
            put(r, "today", readySession(ready.opt("today")));
            JSONArray others = new JSONArray();
            JSONArray in = ready.optJSONArray("others");
            if (in != null) for (int i = 0; i < in.length(); i++) { JSONObject rs = readySession(in.opt(i)); if (rs != null) others.put(rs); }
            put(r, "others", others);
            put(snap, "ready", r);
        }
        JSONObject s = o.optJSONObject("settings");
        if (s == null) s = new JSONObject();
        JSONObject settings = new JSONObject();
        put(settings, "restHaptics", !Boolean.FALSE.equals(s.opt("restHaptics")));
        if (s.opt("lang") instanceof String) put(settings, "lang", s.opt("lang"));
        JSONObject show = s.optJSONObject("show");
        JSONObject sh = new JSONObject();
        put(sh, "hr", !(show != null && Boolean.FALSE.equals(show.opt("hr"))));
        put(sh, "last", !(show != null && Boolean.FALSE.equals(show.opt("last"))));
        put(sh, "next", !(show != null && Boolean.FALSE.equals(show.opt("next"))));
        put(settings, "show", sh);
        put(snap, "settings", settings);
        put(snap, "discarded", array(strings(o.optJSONArray("discarded"))));
        // The events the page applied lately (watch-sync.js ackedIds): nothing waits on them here,
        // the queue file holds them, but they tell this side the page is awake.
        put(snap, "acked", array(strings(o.optJSONArray("acked"))));
        JSONObject streak = o.optJSONObject("streak");
        if (streak != null) {
            JSONObject st = new JSONObject();
            put(st, "weeks", Math.max(0, (int) Math.floor(num0(streak, "weeks"))));
            put(st, "thisWeekDone", isTrue(streak, "thisWeekDone"));
            put(snap, "streak", st);
        }
        return snap;
    }

    /* ---------- the exercise ---------- */

    static boolean isTimed(JSONObject e) { return "time".equals(str(e, "mode")); }
    static boolean isCardio(JSONObject e) { return "cardio".equals(str(e, "mode")); }
    static String weightUnit(JSONObject e, String workoutUnit) { String u = str(e, "unit"); return u != null ? u : workoutUnit; }

    /** What one of its kilos or pounds is in `workoutUnit`, for a total that mixes exercises. */
    static double factor(JSONObject e, String workoutUnit) {
        String own = weightUnit(e, workoutUnit);
        if (own.equals(workoutUnit)) return 1;
        return "lb".equals(own) ? 0.45359237 : 1 / 0.45359237;
    }

    /** The step the weight moves in: the phone's, else 2.5 kg / 5 lb. */
    static double stepOf(JSONObject e, String workoutUnit) {
        Double st = num(e, "step");
        if (st != null && st > 0) return st;
        return "lb".equals(weightUnit(e, workoutUnit)) ? 5 : 2.5;
    }

    /** The side up next on a per-side set ("L", then "R"), or null. */
    static String sideUp(JSONObject row) {
        JSONObject sides = row == null ? null : row.optJSONObject("sides");
        if (sides == null) return null;
        if (!isTrue(sides.optJSONObject("L"), "done")) return "L";
        if (!isTrue(sides.optJSONObject("R"), "done")) return "R";
        return null;
    }

    /* ---------- the state ---------- */

    static JSONObject defaultSettings() {
        JSONObject s = new JSONObject();
        put(s, "restHaptics", true);
        JSONObject sh = new JSONObject();
        put(sh, "hr", true);
        put(sh, "last", true);
        put(sh, "next", true);
        put(s, "show", sh);
        return s;
    }

    static JSONObject emptyState() {
        JSONObject s = new JSONObject();
        put(s, "settings", defaultSettings());
        put(s, "unit", "kg");
        put(s, "restSec", 90.0);
        put(s, "finishedHere", new JSONArray());
        put(s, "pending", new JSONObject());
        put(s, "entryIndex", 0);
        put(s, "skipped", new JSONArray());
        put(s, "synced", false);
        put(s, "syncedAt", 0.0);
        return s;
    }

    /** A saved state read back (or nothing): always the full shape. */
    static JSONObject stateOf(JSONObject raw) {
        JSONObject s = emptyState();
        if (raw == null) return s;
        Iterator<String> it = raw.keys();
        while (it.hasNext()) { String k = it.next(); put(s, k, raw.opt(k)); }
        if (raw.optJSONObject("pending") == null) put(s, "pending", new JSONObject());
        if (raw.optJSONArray("finishedHere") == null) put(s, "finishedHere", new JSONArray());
        if (raw.optJSONArray("skipped") == null) put(s, "skipped", new JSONArray());
        return copy(s);
    }

    static String key(String exId, int si, String side) { return side != null ? exId + "#" + si + "#" + side : exId + "#" + si; }

    /** One side of a per-side set done, the row following both sides (the phone's syncSideAggregate). */
    static JSONObject markSide(JSONObject row0, String side, Double w, Double r, double at) {
        JSONObject sides0 = row0.optJSONObject("sides");
        if (sides0 == null) return copy(row0);
        JSONObject row = copy(row0);
        JSONObject sides = row.optJSONObject("sides");
        JSONObject one = sides.optJSONObject(side);
        put(one, "done", true);
        if (w != null) put(one, "w", w);
        if (r != null) put(one, "r", r);
        JSONObject L = sides.optJSONObject("L"), R = sides.optJSONObject("R");
        put(row, "done", isTrue(L, "done") && isTrue(R, "done"));
        put(row, "r", num0(L, "r") + num0(R, "r"));
        put(row, "w", Math.max(num0(L, "w"), num0(R, "w")));
        put(row, "at", Math.max(num0(row0, "at"), at));
        return row;
    }

    /** A snapshot from the phone (parsed), over what this side has. */
    static JSONObject applySnapshot(JSONObject s0, JSONObject snap, double now) {
        JSONObject s = copy(s0);
        put(s, "ready", copy(snap.optJSONObject("ready")));
        put(s, "synced", true);
        if (now != 0) put(s, "syncedAt", now);
        if (str(snap, "unit") != null) put(s, "unit", str(snap, "unit"));
        Double rs = num(snap, "restSec");
        if (rs != null && rs > 0) put(s, "restSec", rs);
        if (snap.optJSONObject("settings") != null) put(s, "settings", copy(snap.optJSONObject("settings")));
        if (snap.optJSONObject("streak") != null) put(s, "streak", copy(snap.optJSONObject("streak")));

        JSONObject cur = s.optJSONObject("workout");
        String wid = str(cur, "id");
        JSONArray discarded = snap.optJSONArray("discarded");
        boolean droppedThere = wid != null && includes(discarded, wid);
        if (droppedThere && wid.equals(str(s, "startedHere"))) s.remove("startedHere");
        boolean unconfirmed = wid != null && wid.equals(str(s, "startedHere"));
        JSONObject next0 = snap.optJSONObject("active");
        String nid = str(next0, "id");
        if (next0 == null || (nid != null && includes(s.optJSONArray("finishedHere"), nid))) {
            // No workout on the phone, or one finished here already.
            if (unconfirmed) return s;
            s.remove("workout");
            put(s, "pending", new JSONObject());
            return s;
        }
        boolean same = nid != null && nid.equals(wid);
        if (nid != null && nid.equals(str(s, "startedHere"))) s.remove("startedHere");
        // The phone runs a different workout than the one started here: keep our own.
        if (!same && unconfirmed) return s;
        if (!same) {
            put(s, "pending", new JSONObject());
            put(s, "skipped", new JSONArray());
            put(s, "entryIndex", (int) num0(next0, "cur"));
        }

        JSONObject pending = copy(s.optJSONObject("pending"));
        if (pending == null) pending = new JSONObject();
        JSONArray es = new JSONArray();
        JSONArray ins = entriesOf(next0);
        for (int ei = 0; ei < ins.length(); ei++) {
            JSONObject e = copy(ins.optJSONObject(ei));
            String exId = str(e, "id");
            JSONArray sets = setsOf(e);
            JSONArray outSets = new JSONArray();
            for (int si = 0; si < sets.length(); si++) {
                JSONObject row0 = sets.optJSONObject(si);
                JSONObject row = copy(row0);
                String k = key(exId, si, null);
                JSONObject p = pending.optJSONObject(k);
                Double at0 = num(row0, "at");
                double rowAt = at0 == null ? Double.POSITIVE_INFINITY : at0;
                if (p != null) {
                    if (isTrue(row0, "done") && rowAt >= num0(p, "at")) pending.remove(k);
                    else {
                        put(row, "done", true);
                        if (num(p, "w") != null) put(row, "w", num(p, "w"));
                        if (num(p, "r") != null) put(row, "r", num(p, "r"));
                        if (num(p, "sec") != null) put(row, "sec", num(p, "sec"));
                        put(row, "at", num(p, "at"));
                    }
                }
                for (String side : new String[] { "L", "R" }) {
                    String ks = key(exId, si, side);
                    JSONObject ps = pending.optJSONObject(ks);
                    if (ps == null) continue;
                    JSONObject sides = row.optJSONObject("sides");
                    if (sides != null && isTrue(sides.optJSONObject(side), "done") && rowAt >= num0(ps, "at")) pending.remove(ks);
                    else if (sides != null) row = markSide(row, side, num(ps, "w"), num(ps, "r"), num0(ps, "at"));
                    else pending.remove(ks);
                }
                outSets.put(row);
            }
            put(e, "sets", outSets);
            es.put(e);
        }
        JSONObject workout = copy(next0);
        put(workout, "entries", es);
        put(s, "workout", workout);
        put(s, "pending", pending);
        put(s, "entryIndex", Math.max(0, Math.min(es.length(), (int) num0(s, "entryIndex"))));
        return s;
    }

    /** A set ticked on the watch. */
    static final class Tick {
        int ei, si;
        String side;
        Double w, r, sec;
        double at;
        String id;
        int hrAvg, hrMax;
    }

    /** [state with it done, the event for the phone (watch-sync.js setDone)], or [s0, null]. */
    static Object[] tick(JSONObject s0, Tick o) {
        JSONObject workout = s0.optJSONObject("workout");
        JSONObject e = entriesOf(workout).optJSONObject(o.ei);
        JSONObject row = e == null ? null : setsOf(e).optJSONObject(o.si);
        if (row == null) return new Object[] { s0, null };
        String oneSide = o.side != null && row.optJSONObject("sides") != null ? o.side : null;
        JSONObject newRow;
        if (oneSide != null) newRow = markSide(row, oneSide, o.w, o.r, o.at);
        else {
            newRow = copy(row);
            put(newRow, "done", true);
            if (o.w != null) put(newRow, "w", o.w);
            if (o.r != null) put(newRow, "r", o.r);
            if (o.sec != null) put(newRow, "sec", o.sec);
            put(newRow, "at", o.at);
        }
        JSONObject s = copy(s0);
        JSONObject pending = s.optJSONObject("pending");
        JSONObject p = new JSONObject();
        put(p, "w", o.w);
        put(p, "r", o.r);
        put(p, "at", o.at);
        put(p, "sec", o.sec);
        put(pending, key(str(e, "id"), o.si, oneSide), p);
        try { s.optJSONObject("workout").getJSONArray("entries").getJSONObject(o.ei).getJSONArray("sets").put(o.si, newRow); } catch (JSONException ignored) {}
        JSONObject ev = new JSONObject();
        put(ev, "id", o.id);
        put(ev, "type", "setDone");
        String wid = str(workout, "id");
        put(ev, "wid", wid == null ? "" : wid);
        put(ev, "exId", str(e, "id"));
        put(ev, "entryIdx", o.ei);
        put(ev, "setIdx", o.si);
        put(ev, "at", Math.round(o.at));
        if (o.w != null) put(ev, "w", o.w);
        if (o.r != null) put(ev, "r", o.r);
        if (o.sec != null) put(ev, "sec", o.sec);
        if (oneSide != null) put(ev, "side", oneSide);
        if (o.hrAvg > 0 && o.hrMax > 0) {
            JSONObject hr = new JSONObject();
            put(hr, "avg", o.hrAvg);
            put(hr, "max", o.hrMax);
            put(ev, "hr", hr);
        }
        return new Object[] { s, ev };
    }

    static boolean isSkipped(JSONObject s, String exId, int si) { return includes(s.optJSONArray("skipped"), key(exId, si, null)); }

    /** A set passed over here: not done, the next one comes up. */
    static JSONObject skip(JSONObject s0, int ei, int si) {
        JSONObject e = entriesOf(s0.optJSONObject("workout")).optJSONObject(ei);
        if (e == null || setsOf(e).optJSONObject(si) == null) return s0;
        String k = key(str(e, "id"), si, null);
        JSONObject s = copy(s0);
        if (!includes(s.optJSONArray("skipped"), k)) {
            List<String> l = strings(s.optJSONArray("skipped"));
            l.add(k);
            Collections.sort(l);
            put(s, "skipped", array(l));
        }
        return s;
    }

    /** The set to do next in an exercise: the one picked, or the first not done and not skipped; -1 for none. */
    static int setIndex(JSONObject s, int ei, int picked) {
        JSONObject e = entriesOf(s.optJSONObject("workout")).optJSONObject(ei);
        if (e == null) return -1;
        JSONArray sets = setsOf(e);
        if (picked >= 0 && sets.optJSONObject(picked) != null && !isTrue(sets.optJSONObject(picked), "done")) return picked;
        String exId = str(e, "id");
        for (int i = 0; i < sets.length(); i++) if (!isTrue(sets.optJSONObject(i), "done") && !isSkipped(s, exId, i)) return i;
        return -1;
    }

    static int setIndex(JSONObject s, int ei) { return setIndex(s, ei, -1); }

    private static boolean open(JSONObject s, int i) { return setIndex(s, i) >= 0; }

    private static int firstOpen(JSONObject s, int from, int to) {
        for (int i = from; i < to; i++) if (open(s, i)) return i;
        return -1;
    }

    /**
     * Where to go after set `si` of exercise `ei`, and whether a rest comes first: {index, rest ? 1 : 0}.
     *   per-side set with a side to go   the same exercise, no rest
     *   superset                          the next exercise of the group in turn; rest after a round
     *   otherwise                         this exercise while it has sets, then the next that has;
     *                                     after the last, the Finish page (index = count)
     */
    static int[] next(JSONObject s, int ei, int si) {
        JSONObject w = s.optJSONObject("workout");
        JSONArray es = entriesOf(w);
        JSONObject e = es.optJSONObject(ei);
        if (e == null) return new int[] { (int) num0(s, "entryIndex"), 0 };
        int count = es.length();
        if (sideUp(setsOf(e).optJSONObject(si)) != null) return new int[] { ei, 0 };
        String g = str(e, "group");
        int o;
        if (g != null) {
            int lo = ei, hi = ei;
            while (lo > 0 && g.equals(str(es.optJSONObject(lo - 1), "group"))) lo--;
            while (hi + 1 < count && g.equals(str(es.optJSONObject(hi + 1), "group"))) hi++;
            if (hi > lo) {
                List<Integer> inTurn = new ArrayList<>();
                for (int i = ei + 1; i <= hi; i++) inTurn.add(i);
                for (int i = lo; i <= ei; i++) inTurn.add(i);
                for (int m : inTurn) if (open(s, m)) return new int[] { m, m <= ei ? 1 : 0 };
                o = firstOpen(s, hi + 1, count);
                if (o < 0) o = firstOpen(s, 0, lo);
                if (o >= 0) return new int[] { o, 1 };
                return new int[] { count, 1 };
            }
        }
        if (open(s, ei)) return new int[] { ei, 1 };
        o = firstOpen(s, ei + 1, count);
        if (o < 0) o = firstOpen(s, 0, ei);
        if (o >= 0) return new int[] { o, 1 };
        return new int[] { count, 1 };
    }

    /** A ready session started here (watch-sync.js start): [state, event]. */
    static Object[] start(JSONObject s0, JSONObject session, String wid, double at, String id) {
        JSONObject workout = new JSONObject();
        put(workout, "id", wid);
        put(workout, "name", str(session, "name"));
        put(workout, "unit", str(s0, "unit"));
        put(workout, "cur", 0);
        put(workout, "restSec", num(s0, "restSec"));
        put(workout, "entries", copy(session.optJSONArray("entries")));
        put(workout, "start", at);
        JSONObject s = copy(s0);
        put(s, "workout", workout);
        put(s, "startedHere", wid);
        put(s, "pending", new JSONObject());
        put(s, "skipped", new JSONArray());
        put(s, "entryIndex", 0);
        JSONObject ev = new JSONObject();
        put(ev, "id", id);
        put(ev, "type", "start");
        put(ev, "routineIds", copy(session.optJSONArray("routineIds")));
        put(ev, "wid", wid);
        put(ev, "at", Math.round(at));
        return new Object[] { s, ev };
    }

    /** The session finished here, or discarded here (the phone drops it unsaved): [state, event]. */
    static Object[] finish(JSONObject s0, double at, String id, boolean discard) {
        JSONObject w = s0.optJSONObject("workout");
        if (w == null) return new Object[] { s0, null };
        JSONObject s = copy(s0);
        s.remove("workout");
        s.remove("startedHere");
        put(s, "pending", new JSONObject());
        put(s, "skipped", new JSONArray());
        String wid = str(w, "id");
        if (wid != null) {
            List<String> f = strings(s0.optJSONArray("finishedHere"));
            f.add(wid);
            while (f.size() > 5) f.remove(0);
            put(s, "finishedHere", array(f));
        }
        JSONObject ev = new JSONObject();
        put(ev, "id", id);
        put(ev, "type", discard ? "discard" : "finish");
        put(ev, "wid", wid == null ? "" : wid);
        put(ev, "at", Math.round(at));
        return new Object[] { s, ev };
    }

    /** Work sets done and in all: {done, all}. */
    static int[] progress(JSONObject s) {
        JSONObject w = s.optJSONObject("workout");
        if (w == null) return new int[] { 0, 0 };
        int done = 0, all = 0;
        JSONArray es = entriesOf(w);
        for (int i = 0; i < es.length(); i++) {
            JSONArray sets = setsOf(es.optJSONObject(i));
            for (int j = 0; j < sets.length(); j++) {
                JSONObject r = sets.optJSONObject(j);
                if (isTrue(r, "warmup")) continue;
                all++;
                if (isTrue(r, "done")) done++;
            }
        }
        return new int[] { done, all };
    }

    /** A heavier weight (lighter when assisted), or more reps at the same; a longer hold. */
    static boolean beatsBest(JSONObject e, List<JSONObject> done, JSONObject best) {
        if (isTimed(e)) {
            Double b = num(best, "sec");
            if (b == null || b <= 0) return false;
            for (JSONObject row : done) if (num0(row, "sec") > b) return true;
            return false;
        }
        Double bw = num(best, "w"), br = num(best, "r");
        if (isCardio(e) || bw == null || br == null || (bw <= 0 && br <= 0)) return false;
        boolean assisted = isTrue(e, "assisted");
        for (JSONObject row : done) {
            double w = num0(row, "w"), r = num0(row, "r");
            if (w != bw) { if (w > 0 && (assisted ? w < bw : w > bw)) return true; }
            else if (r > br) return true;
        }
        return false;
    }

    /** The workout as the summary shows it at its end. */
    static JSONObject summary(JSONObject w, double end, int hrAvg, int hrMax, boolean endedOnPhone) {
        int sets = 0;
        double volume = 0;
        List<String> prs = new ArrayList<>();
        String unit = str(w, "unit");
        if (unit == null) unit = "kg";
        JSONArray es = entriesOf(w);
        for (int i = 0; i < es.length(); i++) {
            JSONObject e = es.optJSONObject(i);
            List<JSONObject> work = new ArrayList<>();
            JSONArray all = setsOf(e);
            for (int j = 0; j < all.length(); j++) if (!isTrue(all.optJSONObject(j), "warmup")) work.add(all.optJSONObject(j));
            double f = factor(e, unit);
            List<JSONObject> doneRows = new ArrayList<>();
            for (JSONObject row : work) {
                JSONObject sides = row.optJSONObject("sides");
                if (sides != null) {
                    for (String side : new String[] { "L", "R" }) {
                        JSONObject one = sides.optJSONObject(side);
                        if (isTrue(one, "done")) volume += num0(one, "w") * num0(one, "r") * f;
                    }
                    if (isTrue(row, "done")) sets++;
                } else if (isTrue(row, "done")) {
                    sets++;
                    if (!isTimed(e) && !isCardio(e)) volume += num0(row, "w") * num0(row, "r") * f;
                }
                if (isTrue(row, "done")) doneRows.add(row);
            }
            JSONObject best = e.optJSONObject("best");
            if (best != null && beatsBest(e, doneRows, best)) prs.add(str(e, "name"));
        }
        JSONObject m = new JSONObject();
        put(m, "name", str(w, "name"));
        put(m, "unit", unit);
        Double start = num(w, "start");
        if (start != null && start != 0) put(m, "duration", Math.max(0, (end - start) / 1000));
        put(m, "sets", sets);
        put(m, "volume", volume);
        put(m, "prs", array(prs));
        if (hrAvg > 0) { put(m, "hrAvg", hrAvg); put(m, "hrMax", hrMax); }
        put(m, "endedOnPhone", endedOnPhone);
        return m;
    }

    /** An id for an event or a workout, unique enough on one phone. */
    static String makeId(String prefix, double now, java.util.Random rand) {
        return prefix + "-" + Long.toString(Math.round(now), 36) + "-" + Long.toString((long) Math.floor(rand.nextDouble() * 2176782336L), 36);
    }
}
