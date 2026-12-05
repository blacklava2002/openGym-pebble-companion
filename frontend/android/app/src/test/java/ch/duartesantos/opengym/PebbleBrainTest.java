package ch.duartesantos.opengym;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * The Pebble's brain (PebbleBrain, PebbleSession) against a fake page: the snapshot the page sends,
 * the events it applies the way watch-sync.js does. The Pebble app's own tests
 * (openGym-pebble test/watch-flow.test.mjs) ported, so the two builds behave the same.
 */
public class PebbleBrainTest {

    static final class MemStorage implements PebbleBrain.Storage {
        final Map<String, String> m = new HashMap<>();
        @Override public String get(String key) { return m.get(key); }
        @Override public void set(String key, String value) { m.put(key, value); }
    }

    static JSONObject row(double w, double r, boolean warmup) throws Exception {
        JSONObject o = new JSONObject();
        o.put("w", w);
        o.put("r", r);
        o.put("done", false);
        o.put("warmup", warmup);
        return o;
    }

    static JSONObject entry(String id, String name, int restSec, String group, JSONObject... sets) throws Exception {
        JSONObject e = new JSONObject();
        e.put("id", id);
        e.put("name", name);
        e.put("restSec", restSec);
        if (group != null) e.put("group", group);
        JSONArray a = new JSONArray();
        for (JSONObject s : sets) a.put(s);
        e.put("sets", a);
        return e;
    }

    /** A squat with two ramp sets and two work sets, then a 3-station superset of one set each. */
    static JSONObject day() throws Exception {
        JSONObject d = new JSONObject();
        d.put("routineIds", new JSONArray().put("r-lower"));
        d.put("name", "Lower Body");
        JSONObject sq = entry("sq", "Squat", 120, null, row(45, 10, true), row(95, 5, true), row(135, 10, false), row(135, 10, false));
        sq.put("last", "135×10, 135×10");
        d.put("entries", new JSONArray()
            .put(sq)
            .put(entry("bsq", "Barbell Full Squat", 0, "g1", row(135, 10, false)))
            .put(entry("gob", "Goblet Squat", 0, "g1", row(60, 10, false)))
            .put(entry("calf", "Standing Calf Raise", 90, "g1", row(0, 13, false))));
        return d;
    }

    /** The page as the watch sees it: its snapshot, and the events applied as watch-sync.js does. */
    static final class Page {
        final JSONObject ready;
        JSONObject active;
        final List<JSONObject> events = new ArrayList<>();
        JSONObject extra = new JSONObject();

        Page(JSONObject today) throws Exception {
            ready = new JSONObject().put("today", today).put("others", new JSONArray());
        }

        void apply(JSONObject ev) throws Exception {
            for (JSONObject x : events) if (x.getString("id").equals(ev.getString("id"))) return;
            events.add(ev);
            String type = ev.getString("type");
            if ("start".equals(type)) {
                JSONObject today = ready.getJSONObject("today");
                active = new JSONObject().put("id", ev.getString("wid")).put("name", today.getString("name")).put("start", ev.getLong("at"))
                    .put("entries", new JSONArray(today.getJSONArray("entries").toString()));
                for (java.util.Iterator<String> it = extra.keys(); it.hasNext();) { String k = it.next(); active.put(k, extra.get(k)); }
            } else if ("setDone".equals(type) && active != null) {
                JSONObject s = active.getJSONArray("entries").getJSONObject(ev.getInt("entryIdx")).getJSONArray("sets").getJSONObject(ev.getInt("setIdx"));
                s.put("done", true);
                s.put("at", ev.getLong("at"));
                if (ev.has("w")) s.put("w", ev.getDouble("w"));
                if (ev.has("r")) s.put("r", ev.getDouble("r"));
                if (ev.has("sec")) s.put("sec", ev.getDouble("sec"));
            } else if (("finish".equals(type) || "discard".equals(type)) && active != null) active = null;
        }

        String snapshot() throws Exception {
            JSONObject o = new JSONObject().put("v", 1).put("unit", "lb").put("ready", ready);
            if (active != null) o.put("active", active);
            return o.toString();
        }
    }

    int aid = 0;

    Map<String, Object> msg(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        m.put("AID", ++aid);
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** One message from the watch, then what the page does with the events it made. */
    void send(PebbleBrain b, Page p, Map<String, Object> m, long now) throws Exception {
        b.handle(m, now);
        for (JSONObject ev : b.take()) p.apply(ev);
    }

    PebbleBrain brain;
    Page page;

    void begin(long now) throws Exception {
        page = new Page(day());
        brain = new PebbleBrain(new MemStorage(), new Random(1));
        brain.onSnapshot(page.snapshot(), now);
        send(brain, page, msg("ACTION", PebbleBrain.A_HELLO, "AID", 0), now);
        brain.view(now);
        send(brain, page, msg("ACTION", PebbleBrain.A_PICK, "IDX", 0), now);
        brain.onSnapshot(page.snapshot(), now);
    }

    @Test
    public void lastLineIsPlainText() throws Exception {
        begin(1_000_000);
        JSONObject v = brain.view(1_000_000);
        assertEquals("Last: 135x10, 135x10", v.getString("LAST"));
        for (java.util.Iterator<String> it = v.keys(); it.hasNext();) {
            Object x = v.get(it.next());
            if (x instanceof String) assertFalse((String) x, ((String) x).matches(".*[^\\x00-\\x7e].*"));
        }
        assertEquals("Romanian Deadlift - \"slow\"...", PebbleBrain.plain("Romanian Deadlift – “slow”…"));
        assertEquals("Creme Brulee Curl", PebbleBrain.plain("Crème Brûlée Curl"));
        assertEquals("Push-ups ", PebbleBrain.plain("Push-ups 💪"));
    }

    JSONObject tick(long[] now) throws Exception {
        JSONObject v = brain.view(now[0]);
        now[0] += 20_000;
        send(brain, page, msg("ACTION", PebbleBrain.A_DONE, "SKEY", v.getString("SKEY"), "W", v.getInt("W"), "R", v.getInt("R")), now[0]);
        return brain.view(now[0]);
    }

    @Test
    public void noWatchRestBetweenWarmupsAndSupersetRunsOnce() throws Exception {
        long[] now = { 2_000_000 };
        begin(now[0]);
        JSONObject v = tick(now);
        assertEquals(PebbleBrain.S_SET, v.getInt("SCREEN"));
        assertEquals("Warm-up", v.getString("SUB"));
        v = tick(now);
        assertEquals(PebbleBrain.S_REST, v.getInt("SCREEN"));
        assertEquals(120, v.getInt("REST_TOTAL"));
        assertEquals("Next: Squat, set 1", v.getString("NEXT"));
        send(brain, page, msg("ACTION", PebbleBrain.A_REST_END), now[0]);
        v = tick(now);
        assertEquals(PebbleBrain.S_REST, v.getInt("SCREEN"));
        assertEquals("Next: Squat, set 2", v.getString("NEXT"));
        send(brain, page, msg("ACTION", PebbleBrain.A_REST_END), now[0]);
        brain.onSnapshot(page.snapshot(), now[0]);
        List<String> seen = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            v = brain.view(now[0]);
            if (v.getInt("SCREEN") == PebbleBrain.S_REST) { send(brain, page, msg("ACTION", PebbleBrain.A_REST_END), now[0]); continue; }
            if (v.getInt("SCREEN") != PebbleBrain.S_SET) break;
            seen.add(v.getString("TITLE") + " / " + v.getString("SUB"));
            now[0] += 20_000;
            send(brain, page, msg("ACTION", PebbleBrain.A_DONE, "SKEY", v.getString("SKEY"), "W", v.getInt("W"), "R", v.getInt("R")), now[0]);
        }
        assertEquals(Arrays.asList("Squat / Set 2 of 2", "Barbell Full Squat / Set 1 of 1, Superset", "Goblet Squat / Set 1 of 1, Superset", "Standing Calf Raise / Set 1 of 1, Superset"), seen);
        assertEquals(PebbleBrain.S_FINISH, brain.view(now[0]).getInt("SCREEN"));
        // Every set reached the page, in order, as setDone events of this workout.
        int done = 0;
        for (JSONObject ev : page.events) if ("setDone".equals(ev.getString("type"))) done++;
        assertEquals(7, done);
    }

    @Test
    public void phoneRestShowsOnWatch() throws Exception {
        long now = 3_000_000;
        begin(now);
        JSONObject v = brain.view(now);
        now += 10_000;
        send(brain, page, msg("ACTION", PebbleBrain.A_DONE, "SKEY", v.getString("SKEY"), "W", v.getInt("W"), "R", v.getInt("R")), now);
        assertEquals(PebbleBrain.S_SET, brain.view(now).getInt("SCREEN"));
        page.active.put("rest", new JSONObject().put("endsAt", now + 60_000));
        brain.onSnapshot(page.snapshot(), now + 2_000);
        v = brain.view(now + 2_000);
        assertEquals(PebbleBrain.S_REST, v.getInt("SCREEN"));
        assertEquals(Math.round((now + 60_000) / 1000.0), v.getLong("REST_END"));
    }

    @Test
    public void workoutClockFromThePhone() throws Exception {
        long now = 4_000_000;
        page = new Page(day());
        page.extra.put("pausedAt", now + 30_000);
        brain = new PebbleBrain(new MemStorage(), new Random(2));
        brain.onSnapshot(page.snapshot(), now);
        send(brain, page, msg("ACTION", PebbleBrain.A_HELLO, "AID", 0), now);
        brain.view(now);
        send(brain, page, msg("ACTION", PebbleBrain.A_PICK, "IDX", 0), now);
        brain.onSnapshot(page.snapshot(), now);
        JSONObject v = brain.view(now);
        assertEquals(Math.round(now / 1000.0), v.getLong("WSTART"));
        assertEquals(Math.round((now + 30_000) / 1000.0), v.getLong("WPAUSE"));
    }

    @Test
    public void endedOnThePhone() throws Exception {
        long now = 5_000_000;
        begin(now);
        page.active = null;
        brain.onSnapshot(page.snapshot(), now + 1_000);
        JSONObject v = brain.view(now + 1_000);
        assertEquals(PebbleBrain.S_SUMMARY, v.getInt("SCREEN"));
        assertEquals("Ended on your phone", v.getString("TITLE"));
        // Long without a snapshot, then ended there: no numbers from a stale copy.
        begin(now);
        page.active = null;
        brain.onSnapshot(page.snapshot(), now + 120_000);
        v = brain.view(now + 120_000);
        assertEquals("Saved in openGym. Your phone has the full summary.", v.getString("TEXT"));
    }

    @Test
    public void noSnapshotYetAsksForTheApp() throws Exception {
        PebbleBrain b = new PebbleBrain(new MemStorage(), new Random(3));
        b.handle(msg("ACTION", PebbleBrain.A_HELLO, "AID", 0), 1);
        JSONObject v = b.view(1);
        assertEquals(PebbleBrain.S_STATUS, v.getInt("SCREEN"));
        assertEquals("Open openGym", v.getString("TITLE"));
    }

    @Test
    public void startAndFinishEventsAndDuplicates() throws Exception {
        long now = 6_000_000;
        begin(now);
        JSONObject start = page.events.get(0);
        assertEquals("start", start.getString("type"));
        assertTrue(start.getString("wid").startsWith("watch-"));
        assertEquals("r-lower", start.getJSONArray("routineIds").getString(0));
        // An action the watch sends twice (its retry) is applied once.
        JSONObject v = brain.view(now);
        Map<String, Object> m = msg("ACTION", PebbleBrain.A_DONE, "SKEY", v.getString("SKEY"), "W", v.getInt("W"), "R", v.getInt("R"));
        assertTrue(brain.handle(m, now + 1000));
        assertFalse(brain.handle(m, now + 2000));
        assertEquals(1, brain.take().size());
        send(brain, page, msg("ACTION", PebbleBrain.A_SAVE), now + 3000);
        JSONObject last = page.events.get(page.events.size() - 1);
        assertEquals("finish", last.getString("type"));
        assertEquals(start.getString("wid"), last.getString("wid"));
        assertEquals(PebbleBrain.S_SUMMARY, brain.view(now + 3000).getInt("SCREEN"));
        assertNull(page.active);
    }

    @Test
    public void stateSurvivesARestart() throws Exception {
        MemStorage st = new MemStorage();
        Page p = new Page(day());
        PebbleBrain b = new PebbleBrain(st, new Random(4));
        b.onSnapshot(p.snapshot(), 1000);
        b.handle(msg("ACTION", PebbleBrain.A_HELLO, "AID", 0), 1000);
        b.view(1000);
        b.handle(msg("ACTION", PebbleBrain.A_PICK, "IDX", 0), 1000);
        // The process went away (the phone needed the memory): a new brain from what was saved.
        PebbleBrain again = new PebbleBrain(st, new Random(5));
        assertTrue(again.hasWorkout());
        assertEquals(PebbleBrain.S_SET, again.view(2000).getInt("SCREEN"));
    }

    @Test
    public void wireRoundTrip() throws Exception {
        JSONObject view = new JSONObject().put("SCREEN", 2).put("TITLE", "Squat").put("W", 13500).put("NOPE", 1);
        Map<Integer, Object> d = PebbleWire.toDictionary(view);
        assertEquals(3, d.size());
        assertEquals(2, d.get(10010));
        assertEquals("Squat\0", d.get(10011));
        assertEquals(13500, d.get(10005));
        // From the watch: every integer type arrives as a Long.
        Map<Integer, Object> fromWatch = new HashMap<>();
        fromWatch.put(10000, 3L);
        fromWatch.put(10004, "0:2:\0");
        fromWatch.put(10005, 13500L);
        fromWatch.put(99, 1L);
        Map<String, Object> m = PebbleWire.fromDictionary(fromWatch);
        assertEquals(3, m.size());
        assertEquals(3, m.get("ACTION"));
        assertEquals("0:2:", m.get("SKEY"));
        assertEquals(13500, m.get("W"));
        assertTrue(PebbleWire.fromDictionary(null).isEmpty());
    }

    /** A package manager with two apps that can talk Pebble: the real one and a look-alike. */
    private static final class FakePm implements PebbleTrust.Lookup {
        final Map<String, String> certs = new HashMap<>();
        final java.util.Set<String> pebble = new java.util.HashSet<>();
        @Override public boolean isPebbleApp(String pkg) { return pebble.contains(pkg); }
        @Override public String certificate(String pkg) { return certs.get(pkg); }
        @Override public boolean signedBy(String pkg, String cert) { return cert != null && cert.equals(certs.get(pkg)); }
    }

    @Test
    public void onlyThePinnedPebbleAppIsHeard() {
        FakePm pm = new FakePm();
        pm.pebble.add("coredevices.pebble");
        pm.certs.put("coredevices.pebble", "aa");
        pm.certs.put("evil.app", "bb");
        PebbleTrust.Pin none = new PebbleTrust.Pin(null, null);

        // Not a Pebble app: refused, nothing pinned.
        PebbleTrust.Verdict v = PebbleTrust.check(none, new String[] { "evil.app" }, pm);
        assertFalse(v.ok);
        // The Pebble app: accepted and pinned with its certificate.
        v = PebbleTrust.check(none, new String[] { "coredevices.pebble" }, pm);
        assertTrue(v.ok);
        assertTrue(v.pinnedNow);
        assertEquals("coredevices.pebble", v.pin.pkg);
        assertEquals("aa", v.pin.cert);
        PebbleTrust.Pin pin = v.pin;

        // Then: the same app again, without pinning anew.
        v = PebbleTrust.check(pin, new String[] { "coredevices.pebble" }, pm);
        assertTrue(v.ok);
        assertFalse(v.pinnedNow);
        // A second Pebble app (or one pretending to be): refused.
        pm.pebble.add("evil.app");
        assertFalse(PebbleTrust.check(pin, new String[] { "evil.app" }, pm).ok);
        // A look-alike installed under the real name with another key: refused, and not sent to.
        pm.certs.put("coredevices.pebble", "cc");
        assertFalse(PebbleTrust.check(pin, new String[] { "coredevices.pebble" }, pm).ok);
        assertNull(PebbleTrust.target(pin, new String[] { "coredevices.pebble" }, pm));
        pm.certs.put("coredevices.pebble", "aa");
        assertEquals("coredevices.pebble", PebbleTrust.target(pin, new String[] { "coredevices.pebble", "evil.app" }, pm));

        // No caller, or a shared uid before anything is pinned: refused.
        assertFalse(PebbleTrust.check(none, null, pm).ok);
        assertFalse(PebbleTrust.check(none, new String[] { "coredevices.pebble", "evil.app" }, pm).ok);
        // Nothing pinned and two Pebble apps installed: nothing sent until one talks.
        assertNull(PebbleTrust.target(none, new String[] { "coredevices.pebble", "evil.app" }, pm));
    }

    @Test
    public void startListShowsFoldersCutAtAWord() throws Exception {
        JSONObject today = day();
        Page p = new Page(today);
        JSONArray others = p.ready.getJSONArray("others");
        for (int i = 0; i < 14; i++) {
            JSONObject r = new JSONObject().put("routineIds", new JSONArray().put("r" + i)).put("name", "Routine " + i).put("folder", "Mobility and stretching")
                .put("entries", new JSONArray().put(entry("e" + i, "Thing", 60, null, row(0, 10, false))).put(entry("f" + i, "Other", 60, null, row(0, 10, false))));
            others.put(r);
        }
        PebbleBrain b = new PebbleBrain(new MemStorage(), new Random(6));
        b.onSnapshot(p.snapshot(), 1000);
        JSONObject v = b.view(1000);
        String[] rows = v.getString("ITEMS").split("\n");
        assertEquals(15, rows.length);
        assertEquals("Routine 13\tMobility and, 2 exercises", rows[14]);
        assertTrue(v.getString("ITEMS").getBytes("UTF-8").length < 1400);
        b.handle(msg("ACTION", PebbleBrain.A_PICK, "IDX", 14), 1000);
        JSONObject ev = b.take().get(0);
        assertEquals("r13", ev.getJSONArray("routineIds").getString(0));
    }
}
