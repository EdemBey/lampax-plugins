package lampax.kodik;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Kodik's franchise handling (plugin/online_mod.js function kodik, lines 15078-15877), moved here with the plugin: which mode
 * a search takes, mergeParts (the franchise's parts in viewing order become consecutive seasons, a single video a one-episode
 * season), the neighbouring part of one Kodik lacks, and a season's voices and episodes. The app's WatchPlace places the list
 * (Title.place with the seasons and rows), as it did for the built-in.
 */
final class Parts {
    private Parts() {}

    /** What one search per shikimori id gave (kodik_api_search_parts, line 15114): results empty on a failure. id 0: none. */
    record Fetched(long id, List<JSONObject> results) {}

    /** A merged season (mergeParts, line 15224): kodikKey is Kodik's own season key when its part has several ("0" = the specials), else null. */
    record Season(int id, String title, boolean single, String kodikKey) {}

    /** The merged list (extract) and the season the plugin opens on (choice.season, an index into seasons). */
    record Merged(List<JSONObject> items, List<Season> seasons, int choice) {}

    enum Mode { SINGLE, MERGED, USUAL }

    // search (15497-15501): the one part of a "Порядок просмотра" pick (part >= 0 with its shikimori id), else the whole franchise when the
    // card carries YummyAnime's order (yaniOrder: yani_order_urls non-empty), else the usual search; a clarification skips all of it
    static Mode mode(boolean clarification, boolean yaniOrder, int partIndex, long onlyShikimori) {
        if (!clarification && partIndex >= 0 && onlyShikimori != 0) return Mode.SINGLE;
        return !clarification && yaniOrder ? Mode.MERGED : Mode.USUAL;
    }

    // the preselected part of a plain open (15536): the pick's id, else the page's own first shikimori id, else none
    static long preselectId(long onlyShikimori, long ownFirstShikimori) {
        return onlyShikimori != 0 ? onlyShikimori : ownFirstShikimori;
    }

    // the part absent in Kodik (15516-15527): the special usually sits as episode 0 of the next part, else the nearest before; the index of
    // the part whose first row opens, -1 when no part has rows (then the title search). all: the parts in the order's order.
    static int neighbour(List<Fetched> all, int part, int ids) {
        for (int p = part + 1; p < all.size() && p < ids; p++) if (!all.get(p).results().isEmpty()) return p;
        for (int q = part; q >= 0; q--) if (q < all.size() && !all.get(q).results().isEmpty()) return q;
        return -1;
    }

    static boolean truthy(JSONObject o, String k) {
        Object v = o.opt(k);
        return v != null && !JSONObject.NULL.equals(v) && !"".equals(v) && !(v instanceof Number n && n.doubleValue() == 0) && !Boolean.FALSE.equals(v);
    }

    // Object.keys(season.episodes).length: a season with episodes
    private static boolean hasEpisodes(JSONObject season) {
        JSONObject eps = season == null ? null : season.optJSONObject("episodes");
        return eps != null && eps.length() > 0;
    }

    // JS Number(key) for the integer-like keys of a season's object: sorted as the engine lists them (ascending), others last
    static List<String> sortedKeys(JSONObject o) {
        List<String> keys = new ArrayList<>();
        for (Iterator<String> it = o == null ? Collections.<String>emptyIterator() : o.keys(); it.hasNext(); ) keys.add(it.next());
        Collections.sort(keys, (a, b) -> Double.compare(a.matches("\\d+") ? Double.parseDouble(a) : Double.MAX_VALUE,
            b.matches("\\d+") ? Double.parseDouble(b) : Double.MAX_VALUE));
        return keys;
    }

    // mergeParts (15179): every season/OVA of a franchise is a title of its own in Kodik, so the seasons are numbered in viewing
    // order. preselectIndex: the part (index in parts) the page is about, -1 none; preselectId: its shikimori id, 0 none.
    // null: nothing to show (the plugin's false: the usual search follows)
    static Merged merge(List<Fetched> parts, int preselectIndex, long preselectId, String selectTitle) throws org.json.JSONException {
        List<JSONObject> items = new ArrayList<>();
        List<Season> seasons = new ArrayList<>();
        Map<Integer, Integer> starts = new LinkedHashMap<>();
        Set<Long> seen = new HashSet<>();
        int wantedId = 0;
        for (int partIndex = 0; partIndex < parts.size(); partIndex++) {
            Fetched part = parts.get(partIndex);
            List<JSONObject> rows = part.results();
            // Empty parts and two urls with one shikimori id must not shift the season order.
            if (rows.isEmpty() || part.id() == 0 || !seen.add(part.id())) continue;
            // Rows of one id may differ (a compilation row has no seasons): take the union.
            List<String> keys = new ArrayList<>();
            for (JSONObject c : rows) {
                JSONObject cs = c.optJSONObject("seasons");
                for (String k : sortedKeys(cs)) if (!keys.contains(k) && hasEpisodes(cs.optJSONObject(k))) keys.add(k);
            }
            Collections.sort(keys, (a, b) -> Double.compare(Double.parseDouble(a), Double.parseDouble(b))); // x - y
            Map<String, Integer> map = new LinkedHashMap<>();
            String title = truthy(rows.get(0), "title") ? rows.get(0).optString("title") : selectTitle;
            starts.put(partIndex, seasons.size() + 1);
            int single = 0;
            if (keys.isEmpty()) {
                // Single video (OVA/film): a season with one episode.
                single = seasons.size() + 1;
                seasons.add(new Season(single, title, true, null));
                if (part.id() == preselectId) wantedId = single;
            } else {
                for (String k : keys) {
                    int sid = seasons.size() + 1;
                    map.put(k, sid);
                    // only beside other seasons is "0" the specials; a lone "0" is the show itself
                    seasons.add(new Season(sid, title + (keys.size() > 1 ? " / " + k : ""), false, keys.size() > 1 ? k : null));
                    if (part.id() == preselectId) wantedId = sid;
                }
            }
            for (JSONObject c : rows) {
                if (!truthy(c, "link")) continue;
                JSONObject mine = new JSONObject();
                if (keys.isEmpty()) {
                    mine.put(String.valueOf(single), new JSONObject().put("episodes", new JSONObject().put("1", c.optString("link"))));
                } else {
                    JSONObject cs = c.optJSONObject("seasons");
                    for (String k : keys) {
                        JSONObject season = cs == null ? null : cs.optJSONObject(k);
                        if (hasEpisodes(season)) mine.put(String.valueOf(map.get(k)), season);
                    }
                }
                if (mine.length() == 0) continue;
                JSONObject copy = new JSONObject();
                for (String f : sortedKeys(c)) copy.put(f, c.get(f));
                copy.put("seasons", mine);
                items.add(copy);
            }
        }
        if (seasons.isEmpty()) return null;
        // Drop seasons no row produced (every link missing).
        Set<Integer> used = new HashSet<>();
        for (JSONObject c : items) for (String k : sortedKeys(c.optJSONObject("seasons"))) used.add(Integer.parseInt(k));
        List<Season> kept = new ArrayList<>();
        for (Season s : seasons) if (used.contains(s.id())) kept.add(s);
        if (kept.isEmpty()) return null;
        int wanted = used.contains(wantedId) ? wantedId : 0;
        // Part absent in Kodik (some OVAs): the special usually sits as episode 0 of the next part.
        if (wanted == 0 && preselectIndex >= 0) {
            int length = starts.isEmpty() ? 0 : Collections.max(starts.keySet()) + 1;
            for (int p = preselectIndex + 1; p < length && wanted == 0; p++) {
                if (starts.containsKey(p) && used.contains(starts.get(p))) wanted = starts.get(p);
            }
            for (int q = preselectIndex; q >= 0 && wanted == 0; q--) {
                if (starts.containsKey(q) && used.contains(starts.get(q))) wanted = starts.get(q);
            }
        }
        int choice = 0;
        for (int i = 0; i < kept.size(); i++) if (kept.get(i).id() == wanted) choice = i;
        return new Merged(items, kept, choice);
    }

    // filter (15656): the voices of a season in the order the rows give them (one per translation id): their translation objects
    static List<JSONObject> voices(Merged m, int seasonId) {
        List<JSONObject> out = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JSONObject c : m.items()) {
            JSONObject cs = c.optJSONObject("seasons"), t = c.optJSONObject("translation");
            if (cs == null || cs.optJSONObject(String.valueOf(seasonId)) == null || t == null) continue;
            if (ids.add(t.optString("id"))) out.add(t);
        }
        return out;
    }

    /** One episode of a voice in a merged season (filtred, line 15719): the translation row it came from, the key and number, the link. */
    record Ep(JSONObject row, int season, String key, int episode, String link) {
        // watch_info.src: the entry's shikimori id (the plugin writes 'shiki:' + translation.shikimori_id for every merged row)
        String src() {
            return "shiki:" + row.optString("shikimori_id");
        }
    }

    // filtred (15719): the episodes of one voice in one season; the voice's first row of that season holds them
    static List<Ep> filtred(Merged m, int seasonId, String voiceId) {
        for (JSONObject c : m.items()) {
            JSONObject cs = c.optJSONObject("seasons"), t = c.optJSONObject("translation");
            JSONObject s = cs == null ? null : cs.optJSONObject(String.valueOf(seasonId));
            if (s == null || t == null || !t.optString("id").equals(voiceId)) continue;
            List<Ep> out = new ArrayList<>();
            JSONObject eps = s.optJSONObject("episodes");
            for (String k : sortedKeys(eps)) {
                Integer n = jsInt(k);
                out.add(new Ep(c, seasonId, k, n == null ? 0 : n, eps.optString(k)));
            }
            return out;
        }
        return List.of();
    }

    private static Integer jsInt(String s) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*([+-]?\\d+)").matcher(s == null ? "" : s);
        if (!m.find()) return null;
        try {
            return Integer.valueOf(m.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // a JSON array of Kodik results as the list merge reads
    static List<JSONObject> list(JSONArray results) {
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; results != null && i < results.length(); i++) if (results.optJSONObject(i) != null) out.add(results.optJSONObject(i));
        return out;
    }
}
