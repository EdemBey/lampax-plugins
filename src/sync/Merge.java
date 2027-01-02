package lampax.sync;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The app's DriveRows.merge with MarkRuns, in Java that Android 6 has (a plugin's jar gets no desugared Map.merge, getOrDefault or
 * Comparator.comparing). Written twice on purpose: the app keeps its own copy to answer when this plugin can't, and SyncTest of this
 * repository runs both over the same random inputs and wants the same file. Change one, change the other; the test says when they part.
 * The rules: each title, point and mark by itself, changed on one side since the last sync's copy (base), that side's (a removal too);
 * on both the newer. A point is never taken for removed. "seen" counts each device's writes, and a file made without seeing what base
 * holds is merged against safe, the file as read before this device's last write, or else as a first sync.
 */
final class Merge {
    private Merge() {}

    static final int HAND_MAX = 6000, POINTS_MAX = 2000, HISTORY_MAX = 100, BOOK_MAX = 500, MARKS_MAX = 1000; // the app's LocalMine and MarkRuns caps

    static String merge(String base, String safe, String local, String remote, String device, long now) throws JSONException {
        JSONObject r = parsed(remote), b = r == null ? new JSONObject() : object(base), l = object(local);
        TreeMap<String, Long> seen = seen(object(base)); // a file made anew counts on
        if (r == null) r = new JSONObject();
        boolean first = b.length() == 0;
        for (Map.Entry<String, Long> e : seen(r).entrySet()) {
            Long had = seen.get(e.getKey());
            seen.put(e.getKey(), had == null ? e.getValue() : Math.max(had, e.getValue()));
        }
        if (r.has("seen") && !knows(r, b)) { // one without was written by a version that doesn't count: base, as ever
            b = object(safe);
            if (!knows(r, b)) b = new JSONObject();
        }
        JSONObject out = new JSONObject();
        Map<String, Set<String>> titles = new HashMap<>();
        Map<String, Object> was = new HashMap<String, Object>(read(b, titles)), theirs = new HashMap<String, Object>(read(r, titles));
        // A version that knows no runs writes the file without them: what it lacks is not taken off there. runsAt says when they were put
        // back: another time than this device's last sync, and some may be only here still, or here newer
        boolean there = r.has("runs");
        long at = there ? r.optLong("runsAt") : Math.max(System.currentTimeMillis(), b.optLong("runsAt") + 1);
        out.put("runsAt", at);
        if (!there || at != b.optLong("runsAt")) {
            for (Map.Entry<String, JSONArray> e : read(b.has("runs") ? new JSONObject().put("runs", b.get("runs")) : new JSONObject(), titles).entrySet()) {
                Object old = theirs.get(e.getKey());
                theirs.put(e.getKey(), old == null || at(old, 3) < at(e.getValue(), 3) ? e.getValue() : old);
            }
        }
        // What this device had at its last sync and has no more it lost, also when that sync is no base for this file (written over)
        Map<String, Object> mine = new HashMap<String, Object>(read(l, titles));
        for (Map.Entry<String, JSONArray> e : read(object(base), titles).entrySet()) if (!mine.containsKey(e.getKey())) mine.put(e.getKey(), e.getValue());
        Map<String, JSONArray> points = new HashMap<>();
        for (Map.Entry<String, Object> e : three(was, mine, theirs, 3, true).entrySet()) points.put(e.getKey(), (JSONArray) e.getValue());
        cut(points, titles);
        write(out, points, titles);
        out.put("history", list(three(entries(b, "history"), entries(l, "history"), entries(r, "history"), 0, false), HISTORY_MAX));
        for (String kind : new String[] {"book", "like", "wath"}) { // Lampa's three bookmarks, each by itself
            out.put(kind, list(three(entries(b, kind), entries(l, kind), entries(r, kind), 0, false), BOOK_MAX));
        }
        out.put("marks", marks(three(marks(b), marks(l), marks(r), first ? -2 : -1, false)));
        out.put("viewed", list(three(entries(b, "viewed"), entries(l, "viewed"), entries(r, "viewed"), 0, false), MARKS_MAX)); // where the marks start
        out.put("last", map(three(lastOf(b), lastOf(l), lastOf(r), 5, false), 5));
        put(out, seen);
        for (Iterator<String> i = r.keys(); i.hasNext(); ) { // a newer version's field: written back as it was
            String k = i.next();
            if (!out.has(k)) out.put(k, r.get(k));
        }
        // The file's own data, whatever order its keys came in: nothing to write
        if (canon(out).equals(canon(r))) return remote;
        Long had = seen.get(device);
        seen.put(device, had == null ? Math.max(1, now) : Math.max(had + 1, Math.max(1, now)));
        put(out, seen);
        return out.toString();
    }

    // Equal for equal data: an object's keys in order
    private static String canon(Object v) {
        StringBuilder s = new StringBuilder();
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            TreeSet<String> keys = new TreeSet<>();
            for (Iterator<String> i = o.keys(); i.hasNext(); ) keys.add(i.next());
            for (String k : keys) s.append(s.length() == 0 ? '{' : ',').append(JSONObject.quote(k)).append(':').append(canon(o.opt(k)));
            return s.length() == 0 ? "{}" : s.append('}').toString();
        }
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            for (int i = 0; i < a.length(); i++) s.append(i == 0 ? '[' : ',').append(canon(a.opt(i)));
            return s.length() == 0 ? "[]" : s.append(']').toString();
        }
        return v instanceof String ? JSONObject.quote((String) v) : String.valueOf(v);
    }

    private static void put(JSONObject out, TreeMap<String, Long> seen) throws JSONException {
        JSONObject o = new JSONObject();
        for (Map.Entry<String, Long> e : seen.entrySet()) o.put(e.getKey(), e.getValue().longValue());
        out.put("seen", o);
    }

    private static TreeMap<String, Long> seen(JSONObject o) {
        TreeMap<String, Long> out = new TreeMap<>();
        JSONObject s = o.optJSONObject("seen");
        if (s == null) return out;
        for (Iterator<String> i = s.keys(); i.hasNext(); ) {
            String k = i.next();
            out.put(k, s.optLong(k));
        }
        return out;
    }

    // Whether the file was made with all that x holds
    private static boolean knows(JSONObject file, JSONObject x) {
        TreeMap<String, Long> f = seen(file);
        for (Map.Entry<String, Long> e : seen(x).entrySet()) {
            Long n = f.get(e.getKey());
            if ((n == null ? 0L : n) < e.getValue()) return false;
        }
        return true;
    }

    private static Map<String, Object> lastOf(JSONObject o) {
        Map<String, Object> out = new HashMap<>();
        JSONObject m = o.optJSONObject("last");
        if (m == null) return out;
        for (Iterator<String> i = m.keys(); i.hasNext(); ) {
            String k = i.next();
            JSONArray a = m.optJSONArray(k);
            if (a != null) out.put(k, a);
        }
        return out;
    }

    private static JSONObject object(String json) {
        JSONObject o = parsed(json);
        return o == null ? new JSONObject() : o;
    }

    // the text as a JSON object, null when it is not one
    private static JSONObject parsed(String json) {
        try {
            return json == null || !json.trim().startsWith("{") ? null : new JSONObject(json);
        } catch (JSONException e) {
            return null;
        }
    }

    // key -> its JSON (an array); compared as text
    private static Map<String, Object> entries(JSONObject o, String name) {
        Map<String, Object> out = new HashMap<>();
        JSONArray a = o.optJSONArray(name);
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONArray e = a.optJSONArray(i), card = e == null ? null : e.optJSONArray(1);
            if (card != null) {
                String key = card.optString(1) + "_" + card.optInt(0);
                if (!out.containsKey(key)) out.put(key, e);
            }
        }
        return out;
    }

    private static Map<String, Object> marks(JSONObject o) {
        Map<String, Object> out = new HashMap<>();
        JSONObject m = o.optJSONObject("marks");
        if (m == null) return out;
        for (Iterator<String> i = m.keys(); i.hasNext(); ) {
            String k = i.next();
            out.put(k, m.optString(k));
        }
        return out;
    }

    // time: the place of the time in an entry's array, -1 none (this device's wins), -2 none on a first sync (the file's wins).
    // kept: one missing on a side is as it was at the last sync, not removed
    private static Map<String, Object> three(Map<String, Object> base, Map<String, Object> local, Map<String, Object> remote, int time, boolean kept) {
        Set<String> keys = new HashSet<>(local.keySet());
        keys.addAll(remote.keySet());
        keys.addAll(base.keySet());
        Map<String, Object> out = new HashMap<>();
        for (String k : keys) {
            Object b = base.get(k), l = local.get(k), r = remote.get(k);
            if (kept && l == null) l = b;
            if (kept && r == null) r = b;
            boolean localChanged = !same(l, b), remoteChanged = !same(r, b);
            Object got;
            if (!localChanged) got = r;
            else if (!remoteChanged) got = l;
            else if (l == null || r == null) got = l == null ? r : l; // removed on one side, changed on the other: kept
            else got = time == -2 ? r : time < 0 || at(l, time) >= at(r, time) ? l : r;
            if (got != null) out.put(k, got);
        }
        return out;
    }

    private static boolean same(Object a, Object b) {
        return a == null ? b == null : b != null && a.toString().equals(b.toString());
    }

    private static long at(Object entry, int time) {
        return entry instanceof JSONArray ? ((JSONArray) entry).optLong(time) : 0;
    }

    // The newest max of them. Of one time by their keys: the same ones in the same order on every device
    private static List<Map.Entry<String, Object>> newest(Map<String, Object> all, int max, final int time) {
        List<Map.Entry<String, Object>> list = new ArrayList<>(all.entrySet());
        Collections.sort(list, new Comparator<Map.Entry<String, Object>>() {
            @Override
            public int compare(Map.Entry<String, Object> x, Map.Entry<String, Object> y) {
                long a = at(x.getValue(), time), b = at(y.getValue(), time);
                return a == b ? x.getKey().compareTo(y.getKey()) : Long.compare(b, a);
            }
        });
        return list.subList(0, Math.min(max, list.size()));
    }

    private static JSONObject map(Map<String, Object> all, int time) throws JSONException {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, Object> e : newest(all, Integer.MAX_VALUE, time)) out.put(e.getKey(), e.getValue());
        return out;
    }

    private static JSONArray list(Map<String, Object> all, int max) {
        JSONArray out = new JSONArray();
        for (Map.Entry<String, Object> e : newest(all, max, 0)) out.put(e.getValue());
        return out;
    }

    private static JSONObject marks(Map<String, Object> all) throws JSONException {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, Object> e : all.entrySet()) out.put(e.getKey(), e.getValue());
        return out;
    }

    // ---- MarkRuns: episodes marked by hand, kept as runs in the file ----

    // Lampa's key: the hash of the original title for a film; of season, ':' after season 10, episode and the title for an episode
    private static String key(String original, int season, int episode) {
        String s = season == 0 ? original : season + (season > 10 ? ":" : "") + episode + original;
        return Long.toString(Math.abs((long) s.hashCode()));
    }

    // A point as the store has it: [time, duration, percent, updated, card, season, episode]
    private static Map<String, JSONArray> read(JSONObject o, Map<String, Set<String>> titles) {
        Map<String, JSONArray> out = new HashMap<>();
        JSONObject p = o.optJSONObject("points");
        if (p != null) {
            for (Iterator<String> i = p.keys(); i.hasNext(); ) {
                String k = i.next();
                JSONArray a = p.optJSONArray(k);
                if (a != null) out.put(k, a);
            }
        }
        JSONArray all = o.optJSONArray("runs");
        int left = HAND_MAX;
        for (int i = 0; all != null && i < all.length(); i++) {
            JSONArray of = all.optJSONArray(i), runs = of == null ? null : of.optJSONArray(2);
            String card = of == null ? "" : of.optString(0), title = of == null ? "" : of.optString(1);
            if (runs == null || title.isEmpty() || !card.startsWith("tv_")) continue;
            Set<String> known = titles.get(card);
            if (known == null) titles.put(card, known = new TreeSet<>());
            known.add(title);
            for (int j = 0; j < runs.length(); j++) {
                JSONArray r = runs.optJSONArray(j);
                if (r == null || r.optInt(0) <= 0 || r.optInt(1) <= 0) continue;
                for (int e = r.optInt(1); e <= r.optInt(2) && left > 0; e++, left--) {
                    JSONArray point = new JSONArray().put(0).put(0).put(r.optInt(4)).put(r.optLong(3) + r.optInt(5) * (long) (e - r.optInt(1))).put(card).put(r.optInt(0)).put(e);
                    String k = key(title, r.optInt(0), e);
                    JSONArray old = out.get(k);
                    out.put(k, old == null || old.optLong(3) < point.optLong(3) ? point : old);
                }
            }
        }
        return out;
    }

    // The title a point's key is made of, among those known for its card; null: not marked by hand, or none known
    private static String title(String hash, JSONArray p, Map<String, Set<String>> titles) {
        int percent = p.optInt(2), season = p.optInt(5);
        if (p.optInt(0) != 0 || p.optInt(1) != 0 || percent != 0 && percent != 100 || season <= 0 || p.optInt(6) <= 0) return null;
        Set<String> of = titles.get(p.optString(4));
        if (of != null) for (String t : of) if (key(t, season, p.optInt(6)).equals(hash)) return t;
        return null;
    }

    private static boolean byHand(int duration, int percent) {
        return duration == 0 && percent == 100;
    }

    private static int max(boolean run) {
        return run ? HAND_MAX : POINTS_MAX;
    }

    // What is kept: HAND_MAX in runs, POINTS_MAX beside them; the marks by hand go first there, then the oldest. A series' last episode
    // watched stays whatever its age: where to go on from.
    private static void cut(Map<String, JSONArray> points, Map<String, Set<String>> titles) {
        if (points.size() <= POINTS_MAX) return;
        for (boolean run : new boolean[] {true, false}) {
            List<Map.Entry<String, JSONArray>> all = new ArrayList<>();
            for (Map.Entry<String, JSONArray> e : points.entrySet()) if (title(e.getKey(), e.getValue(), titles) != null == run) all.add(e);
            if (all.size() <= max(run)) continue;
            final Map<String, long[]> last = new HashMap<>(); // card -> {season, episode}
            for (Map.Entry<String, JSONArray> e : all) {
                JSONArray p = e.getValue();
                if (p.optInt(5) > 0 && p.optInt(2) >= 90) {
                    long[] was = last.get(p.optString(4));
                    if (was == null || p.optInt(5) > was[0] || p.optInt(5) == was[0] && p.optInt(6) >= was[1]) last.put(p.optString(4), new long[] {p.optInt(5), p.optInt(6)});
                }
            }
            Collections.sort(all, new Comparator<Map.Entry<String, JSONArray>>() {
                @Override
                public int compare(Map.Entry<String, JSONArray> x, Map.Entry<String, JSONArray> y) {
                    JSONArray a = x.getValue(), b = y.getValue();
                    int c = Integer.compare(last(a, last) ? 1 : 0, last(b, last) ? 1 : 0);
                    if (c == 0) c = Integer.compare(byHand(a.optInt(1), a.optInt(2)) ? 0 : 1, byHand(b.optInt(1), b.optInt(2)) ? 0 : 1);
                    if (c == 0) c = Long.compare(a.optLong(3), b.optLong(3));
                    if (c == 0) c = Integer.compare(a.optInt(5), b.optInt(5));
                    if (c == 0) c = Integer.compare(a.optInt(6), b.optInt(6));
                    return c != 0 ? c : x.getKey().compareTo(y.getKey()); // the same ones on every device
                }
            });
            Set<String> gone = new HashSet<>();
            for (int i = 0; i < all.size() - max(run); i++) gone.add(all.get(i).getKey());
            points.keySet().removeAll(gone);
        }
    }

    private static boolean last(JSONArray p, Map<String, long[]> last) {
        long[] l = last.get(p.optString(4));
        return l != null && p.optInt(2) >= 90 && p.optInt(5) == l[0] && p.optInt(6) == l[1];
    }

    // "points" and "runs" (there also when empty: a file without it was written by a version that knows none)
    private static void write(JSONObject out, Map<String, JSONArray> points, Map<String, Set<String>> titles) throws JSONException {
        List<Map.Entry<String, JSONArray>> single = new ArrayList<>();
        Map<String, Map<String, Map<Integer, TreeMap<Integer, long[]>>>> hand = new TreeMap<>(); // card, title, season, episode -> {updated, percent}
        for (Map.Entry<String, JSONArray> e : points.entrySet()) {
            JSONArray p = e.getValue();
            String t = title(e.getKey(), p, titles);
            if (t == null) {
                single.add(e);
                continue;
            }
            Map<String, Map<Integer, TreeMap<Integer, long[]>>> byTitle = hand.get(p.optString(4));
            if (byTitle == null) hand.put(p.optString(4), byTitle = new TreeMap<>());
            Map<Integer, TreeMap<Integer, long[]>> seasons = byTitle.get(t);
            if (seasons == null) byTitle.put(t, seasons = new TreeMap<>());
            TreeMap<Integer, long[]> episodes = seasons.get(p.optInt(5));
            if (episodes == null) seasons.put(p.optInt(5), episodes = new TreeMap<>());
            episodes.put(p.optInt(6), new long[] {p.optLong(3), p.optInt(2)});
        }
        JSONArray all = new JSONArray();
        for (Map.Entry<String, Map<String, Map<Integer, TreeMap<Integer, long[]>>>> card : hand.entrySet()) {
            for (Map.Entry<String, Map<Integer, TreeMap<Integer, long[]>>> title : card.getValue().entrySet()) {
                JSONArray runs = new JSONArray();
                for (Map.Entry<Integer, TreeMap<Integer, long[]>> season : title.getValue().entrySet()) {
                    for (long[] r : joined(season.getValue())) {
                        JSONArray run = new JSONArray().put(season.getKey().intValue()).put((int) r[0]).put((int) r[1]).put(r[2]).put((int) r[3]);
                        runs.put(r[4] == 0 ? run : run.put((int) r[4]));
                    }
                }
                all.put(new JSONArray().put(card.getKey()).put(title.getKey()).put(runs));
            }
        }
        // newest first, in one order everywhere: Drive's file is written again when its text differs
        Collections.sort(single, new Comparator<Map.Entry<String, JSONArray>>() {
            @Override
            public int compare(Map.Entry<String, JSONArray> x, Map.Entry<String, JSONArray> y) {
                int c = Long.compare(-x.getValue().optLong(3), -y.getValue().optLong(3));
                return c != 0 ? c : x.getKey().compareTo(y.getKey());
            }
        });
        JSONObject kept = new JSONObject();
        for (Map.Entry<String, JSONArray> e : single) kept.put(e.getKey(), e.getValue());
        out.put("points", kept).put("runs", all);
    }

    // {first, last, updated, percent, step}: episodes in a row of one time, or each a millisecond after the one before (step 1: Lampa
    // stamps its marks so). No time is changed: a later play or a mark taken back elsewhere must stay the newer one.
    private static List<long[]> joined(TreeMap<Integer, long[]> episodes) {
        List<long[]> runs = new ArrayList<>();
        for (Map.Entry<Integer, long[]> x : episodes.entrySet()) {
            int e = x.getKey();
            long[] p = x.getValue();
            long[] l = runs.isEmpty() ? null : runs.get(runs.size() - 1);
            long step = l == null ? -1 : l[0] == l[1] ? p[0] - l[2] : l[4];
            if (l != null && e == l[1] + 1 && p[1] == l[3] && (step == 0 || step == 1) && p[0] == l[2] + step * (e - l[0])) {
                l[1] = e;
                l[4] = step;
            } else {
                runs.add(new long[] {e, e, p[0], p[1], 0});
            }
        }
        return runs;
    }
}
