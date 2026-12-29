package lampax.torrents;

import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import local.lampanative.Releases;
import lampax.torrents.Rows.Entry;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The torrent search of the Lampa TorBox plugin's native mode (torbox-lampa-plugin.js searchPublicTrackers, ~1897): Torrentio,
 * the public Jackett parsers MaxVol and Jacred, and Comet (the owner's call, 2026-12-09), merged by hash, each release once.
 * With the user's key of his link service Torrentio and Comet answer through it (their links, their cached marks); without,
 * they list plain torrents. Moved here from the app's TorBoxDirect (the owner's call, 2026-12-27). The key never goes in
 * a log line or in what is thrown (Rows.redact).
 */
public final class Torrents extends Releases {
    private static final String TAG = "LampaNative"; // the app's own log tag
    // The names the app kept these two under before the search was a plugin: a user's choices stay his (PluginStore.old)
    static final String PARSERS_KEY = "torbox_parsers", COMET_KEY = "torbox_comet";
    private static final String TORRENTIO = "https://torrentio.strem.fun/";
    private static final String COMET = "https://cometfortheweebs.midnightignite.me/"; // the owner's own Comet instance
    private static final long LISTED_FOR = 600_000;

    private static final class Listed {
        final long at;
        final List<Entry> list;

        Listed(long at, List<Entry> list) {
            this.at = at;
            this.list = list;
        }
    }

    private final Map<String, Listed> keptTio = new ConcurrentHashMap<>(); // Torrentio's and Comet's part, kept to re-ask the parsers alone
    private final Map<String, Listed> listed = new ConcurrentHashMap<>(); // a title's list: the second page's, and a play's

    public Torrents() {}

    @Override
    public List<Option> options() {
        return List.of(
            new Option(PARSERS_KEY, "Torrent parsers", "With your TorBox key: also search the public Jackett parsers MaxVol and Jacred, as the TorBox "
                + "plugin does (more releases, with dates and voices, but also other titles of the same Russian name). Off: Torrentio only.", SWITCH, List.<String>of()),
            new Option(COMET_KEY, "Comet", "Also search Comet, a Stremio addon like Torrentio (cometfortheweebs.midnightignite.me): more releases; "
                + "your TorBox key goes to it too. Off: Torrentio only.", SWITCH, List.<String>of()));
    }

    @Override
    public List<Release> find(Query q) throws IOException {
        try {
            List<Release> out = new ArrayList<>();
            for (Entry e : listed(q)) out.add(Rows.shown(e, q.season > 0 ? q.episode : 0));
            return out;
        } catch (IOException | JSONException e) {
            throw new IOException(Rows.redact(String.valueOf(e), q.key)); // what the app logs of it
        }
    }

    // ---- HTTP

    private static final class Got {
        final int code;
        final String body;

        Got(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    // As the app asked them itself: 10 s to connect, ms for each part of the answer, no redirect followed.
    private static Got get(String url, int ms) throws IOException {
        Answer a = ask("GET", url, Map.<String, String>of(), null, ms, false);
        try (InputStream in = a.body()) {
            return new Got(a.code(), Rows.read(in));
        }
    }

    private static String enc(String s) throws IOException {
        return URLEncoder.encode(s, "UTF-8");
    }

    // ---- the list

    private static void sweep(Map<String, Listed> kept, long now) {
        for (Iterator<Listed> i = kept.values().iterator(); i.hasNext(); ) if (now - i.next().at >= LISTED_FOR) i.remove();
    }

    // The plugin's searchPublicTrackers: Torrentio and the parsers at once, merged by hash. A Torrentio that fails (a bad
    // key's "TB error" too) leaves the parsers' rows; none from either throws Torrentio's error.
    private List<Entry> listed(Query q) throws IOException, JSONException {
        boolean ova = q.imdb.isEmpty() && q.season == 0 && q.kitsu > 0; // by Kitsu's id alone: its first episode, as a series (the answer names the file)
        String id = ova ? "kitsu:" + q.kitsu + ":1" : q.season > 0 ? q.imdb + ":" + q.season + ":" + q.episode : q.imdb;
        String at = (ova || q.season > 0 ? "series/" : "movie/") + id;
        // the same episode by Kitsu's id, asked too and merged by hash: Kitsu numbers each entry's episodes from 1 (a film: its one)
        String kitsu = ova || q.kitsu <= 0 ? "" : "series/kitsu:" + q.kitsu + ":" + (q.season > 0 ? q.episode : 1);
        String name = q.name, year = q.year;
        // asked: what the list's Search chose: the parsers are asked by it alone, with no title match, even when the setting has
        // them off; "?…": tried first, before the title's own (Auto for a CIS title: kp<id>)
        String asked = q.first.isEmpty() ? q.asked : "?" + q.first;
        boolean parsersOn = !option(PARSERS_KEY).isEmpty(), cometOn = !option(COMET_KEY).isEmpty();
        boolean keyed = !q.key.isEmpty() && !q.service.isEmpty();
        // another key, another Comet setting: another list
        String held = (kitsu.isEmpty() ? at : at + "|" + kitsu) + (name.isEmpty() ? "" : "|" + name + "|" + year) + "|" + (cometOn ? "c" : "") + "|"
            + (keyed ? q.service + "=" + q.key : "");
        String key = held + "|" + (parsersOn ? "p" : "") + "|asked|" + asked;
        long now = System.currentTimeMillis();
        Listed l = listed.get(key);
        if (l != null && now - l.at < LISTED_FOR) return l.list;
        sweep(listed, now);
        sweep(keptTio, now);
        Listed kept = asked.isEmpty() ? null : keptTio.get(held); // Torrentio's part of an earlier list is kept
        // the third-party parsers only when Settings turns them on (off by default), and by an IMDb id (not an OVA's Kitsu one)
        boolean byName = !name.isEmpty() && !id.startsWith("tt") && !id.startsWith("kitsu:");
        int season = q.season;
        // a parser did, or none is to be asked: with no IMDb id an empty list is then "none", not a failure
        AtomicBoolean answered = new AtomicBoolean(!parsersOn && (asked.isEmpty() || asked.startsWith("?")));
        FutureTask<List<Entry>> parsers = new FutureTask<>(() -> {
            if (!asked.isEmpty() && !asked.startsWith("?")) return parsed(asked, List.<String>of(), season, answered);
            if (!parsersOn) return List.<Entry>of();
            if (asked.startsWith("?")) { // Auto for a CIS title: kp<id> first, the rest as without it when it finds nothing
                List<Entry> first = parsed(asked.substring(1), List.<String>of(), season, answered);
                if (!first.isEmpty()) return first;
            }
            if (byName) { // the original name first: the trackers' own for a Russian title, whose card may be in English
                List<String> all = new ArrayList<>(q.names());
                if (!all.contains(name)) all.add(name);
                for (String n : all) {
                    List<Entry> rows = parsed(Rows.parserQuery("", n, year), all, season, answered);
                    if (!rows.isEmpty()) return rows;
                }
                return List.<Entry>of();
            }
            if (!id.startsWith("tt")) return List.<Entry>of();
            List<String> names = q.names();
            List<Entry> rows = parsed(q.imdb, names, season, answered);
            // the indexers don't know a new title's IMDb id yet (Тяжёлый люкс, tt52720249: 0 by id, 25 by name): by its
            // names then (TMDB's for that id, the card's own when given), each once, until one answers
            List<String> tried = new ArrayList<>();
            List<String> by = new ArrayList<>(names);
            if (!name.isEmpty()) by.add(0, name);
            for (String n : by) {
                if (!rows.isEmpty() || tried.size() >= 2) break;
                if (n.isEmpty() || tried.contains(n)) continue;
                tried.add(n);
                List<String> also = new ArrayList<>(names);
                if (!also.contains(n)) also.add(n);
                rows = parsed(Rows.parserQuery("", n, year), also, season, answered);
            }
            return rows;
        });
        new Thread(parsers, "parsers").start();
        // Comet beside Torrentio, by the same id (the owner's call, 2026-12-09); one that fails leaves Torrentio's rows
        FutureTask<List<Entry>> comet = new FutureTask<>(() -> kept != null || byName || !cometOn ? List.<Entry>of() : comet(at, keyed ? q.service : "", keyed ? q.key : ""));
        new Thread(comet, "comet").start();
        List<Entry> tio = List.of();
        IOException failed = null;
        boolean broken = false; // Kitsu's list or the parsers' search did not come to its end: an empty list is no "none"
        try {
            if (kept != null) tio = kept.list;
            else if (byName) failed = new IOException("no IMDb id: the parsers only"); // Torrentio knows titles by IMDb id alone
            else tio = torrentio(at, keyed ? q.service : "", keyed ? q.key : "");
        } catch (IOException e) {
            failed = e;
        }
        if (!kitsu.isEmpty() && kept == null) {
            try {
                tio = Rows.merge(tio, torrentio(kitsu, keyed ? q.service : "", keyed ? q.key : ""));
            } catch (IOException e) {
                Log.w(TAG, "torrentio " + kitsu + ": " + Rows.redact(String.valueOf(e), q.key)); // IMDb's list stays
                broken = true;
            }
        }
        List<Entry> found;
        try {
            found = parsers.get();
        } catch (InterruptedException | ExecutionException e) {
            found = List.of();
            broken = true;
        }
        try {
            tio = Rows.merge(tio, comet.get());
        } catch (InterruptedException | ExecutionException e) {
            Log.w(TAG, "comet " + at + ": " + Rows.redact(String.valueOf(e.getCause()), q.key));
        }
        if (kept == null && failed == null) keptTio.put(held, new Listed(now, tio));
        List<Entry> list = Rows.dedupe(Rows.merge(found, tio));
        if (list.isEmpty() && failed != null && (!byName || broken || !answered.get())) throw failed;
        listed.put(key, new Listed(now, list));
        return list;
    }

    // With a key in the path Torrentio answers through the service (its links and cached marks); without, its plain list
    // (infoHash and fileIdx kept, no links): all a release's other episodes need.
    private static List<Entry> torrentio(String at, String service, String key) throws IOException, JSONException {
        Got a = get(TORRENTIO + (key.isEmpty() ? "" : service + "=" + enc(key) + "/") + "stream/" + at + ".json", 10000);
        if (a.code != 200) throw new IOException("Torrentio HTTP " + a.code);
        JSONArray streams = new JSONObject(a.body).optJSONArray("streams");
        if (streams == null) streams = new JSONArray();
        String bad = Rows.tbError(streams);
        if (bad != null) throw new IOException("Torrentio: " + bad); // a bad or expired key: one "TB error" stream
        return Rows.entries(streams);
    }

    private static List<Entry> comet(String at, String service, String key) throws IOException, JSONException {
        Got a = get(COMET + Rows.cometConfig(service, key) + "/stream/" + at + ".json", 10000);
        if (a.code != 200) throw new IOException("Comet HTTP " + a.code); // not the URL: it holds the key
        JSONArray streams = new JSONObject(a.body).optJSONArray("streams");
        return Rows.cometEntries(streams == null ? new JSONArray() : streams);
    }

    // The plugin's PUBLIC_PARSERS (~70), tried in turn: the first with a valid hash answers. No key goes to them.
    private static final String[] PARSERS = {"jr.maxvol.pro", "jacred.xyz"};
    private static final long PARSER_COOLDOWN = 15 * 60_000;
    private static final int PARSER_TIMEOUT = 5_000; // plugin CONST ~55
    // shortcut: kept in memory, the plugin keeps it in localStorage (ParserHealth); a restart forgets a cooldown
    private final Map<String, Long> cooling = new ConcurrentHashMap<>();

    // The plugin's searchParsers: GET https://<host>/api/v2.0/indexers/all/results?Query=<imdb> (it asks by IMDb id when it has
    // one, and we always do); a timeout, 5xx or network error cools that parser down 15 min, a 4xx doesn't. Never throws.
    // query: an IMDb id, else "<name> <year>"; names: the title's, to keep its rows (Rows.ofThis)
    private List<Entry> parsed(String query, List<String> names, int season, AtomicBoolean answered) {
        long now = System.currentTimeMillis();
        List<String> active = new ArrayList<>();
        for (String p : PARSERS) {
            Long until = cooling.get(p);
            if (until == null || until <= now) active.add(p);
        }
        if (active.isEmpty()) active.addAll(List.of(PARSERS)); // all cooling: the plugin tries them all
        for (String p : active) {
            try {
                Got a = get("https://" + p + "/api/v2.0/indexers/all/results?Query=" + enc(query), PARSER_TIMEOUT);
                if (a.code >= 500) {
                    cooling.put(p, System.currentTimeMillis() + PARSER_COOLDOWN);
                    continue;
                }
                if (a.code != 200) continue;
                JSONArray results = new JSONObject(a.body).optJSONArray("Results");
                answered.set(true);
                List<Entry> rows = Rows.parserEntries(results == null ? new JSONArray() : results, names, season);
                if (!rows.isEmpty()) {
                    cooling.remove(p);
                    return rows;
                }
            } catch (IOException | JSONException e) {
                cooling.put(p, System.currentTimeMillis() + PARSER_COOLDOWN);
                Log.w(TAG, "parser " + p + ": " + e);
            }
        }
        return List.of();
    }

    // ---- a release's other episodes (the owner's call, 2026-12-16): each its own torrent, played as one playlist

    private static final int LISTS_AT_ONCE = 24; // a season's episodes
    private static final Pattern LISTED_AT = Pattern.compile("series/(tt\\d+):(\\d+):(\\d+)(\\|.*)?");
    // Found releases kept for the run: a repeat play asks only the episodes not found yet. Key: Rows.memoryKey.
    private final Map<String, Map<Integer, Entry>> memory = new HashMap<>();

    private static int number(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // The chosen torrent's row among its episode's list (kept from the list's screen; else asked again by the title's IMDb id,
    // for a play whose list isn't kept: Continue, after a restart): the IMDb id it is listed under, and the row.
    private Object[] chosenRow(String hash, int season, int episode, String asked) {
        for (Map.Entry<String, Listed> l : listed.entrySet()) {
            Matcher m = LISTED_AT.matcher(l.getKey());
            if (!m.matches() || number(m.group(2)) != season || number(m.group(3)) != episode) continue;
            for (Entry e : l.getValue().list) if (e.hash().equalsIgnoreCase(hash)) return new Object[] {m.group(1), e};
        }
        if (asked.matches("tt\\d+")) {
            try {
                for (Entry e : torrentio("series/" + asked + ":" + season + ":" + episode, "", "")) {
                    if (e.hash().equalsIgnoreCase(hash)) return new Object[] {asked, e};
                }
            } catch (IOException | JSONException x) {
                Log.w(TAG, "torrents release list: " + x);
            }
        }
        return null;
    }

    // One episode's torrent among the same release's others (Rows.sameRelease on the raw rows). Every other episode of the
    // season up to the last aired is asked of Torrentio at once, with no key in the path, and not the ones found before
    // (memory: a repeat play asks only what is missing). Each side ends at the first episode without the release, or at one
    // that is the chosen torrent. Torrentio alone: with Comet and the parsers (jacred, 5 s and more) a list took over the
    // time (the owner, 2026-12-16: «очень долго»).
    @Override
    public Map<Integer, Release> run(Query q, String hash, int last, long by) {
        int season = q.season, episode = q.episode;
        Object[] row = chosenRow(hash, season, episode, q.imdb);
        if (row == null) return Map.of();
        String imdb = (String) row[0];
        Entry from = (Entry) row[1];
        if (Rows.release(from.title()).isEmpty()) return Map.of(); // a pack: its own files are the playlist
        Map<Integer, Entry> kept;
        synchronized (memory) { // no computeIfAbsent on Android 6
            String k = Rows.memoryKey(imdb, season, from.title());
            kept = memory.get(k);
            if (kept == null) memory.put(k, kept = new ConcurrentHashMap<>());
        }
        Map<Integer, Entry> found = kept;
        found.put(episode, from);
        List<Integer> back = Rows.before(episode), ahead = Rows.after(episode, last);
        List<Integer> todo = new ArrayList<>(Rows.unknown(ahead, found)); // the next ones first: the most watched
        todo.addAll(Rows.unknown(back, found));
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(todo.size(), LISTS_AT_ONCE)));
        try {
            Map<Integer, Future<List<Entry>>> lists = new HashMap<>();
            for (int n : todo) lists.put(n, pool.submit(() -> torrentio("series/" + imdb + ":" + season + ":" + n, "", "")));
            Rows.At at = n -> {
                Entry k = found.get(n);
                if (k != null) return k;
                try {
                    Entry e = Rows.sameRelease(lists.get(n).get(Math.max(0, by - System.currentTimeMillis()), TimeUnit.MILLISECONDS), from.title());
                    if (e == null) return null;
                    found.put(n, e);
                    return e;
                } catch (Exception x) { // an episode not listed in time ends its side
                    Log.w(TAG, "torrents release S" + season + "E" + n + ": " + x);
                    return null;
                }
            };
            Map<Integer, Release> out = new LinkedHashMap<>();
            for (Map.Entry<Integer, Entry> e : Rows.side(back, at, hash).entrySet()) out.put(e.getKey(), Rows.shown(e.getValue(), e.getKey()));
            for (Map.Entry<Integer, Entry> e : Rows.side(ahead, at, hash).entrySet()) out.put(e.getKey(), Rows.shown(e.getValue(), e.getKey()));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }
}
