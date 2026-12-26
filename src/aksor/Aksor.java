package lampax.aksor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Aksor, YummyAnime's own player (player.aksor.tv). It lists an anime's episodes by YummyAnime's anime_id, which is found from
 * the TMDB id: arm.haglund.dev gives the MAL entries of a title with their TMDB seasons, the YummyAnime mirror
 * (github.com/EdemBey/yani-mirror) the anime_id and the episode count of each. A title arm doesn't know (Avatar: The Last
 * Airbender) is looked up in the mirror by its Kinopoisk id.
 */
public final class Aksor extends Plugin {
    private static final String API = "https://player.aksor.tv/api/";
    private static final String MIRROR = "https://edembey.github.io/yani-mirror/";
    private static final String ARM = "https://arm.haglund.dev/api/v2/themoviedb?id=";
    private static final Map<String, String> HEADERS = Map.of("Referer", "https://player.aksor.tv/"); // 403 without it
    private static final String[][] QUALITIES = {{"q4k", "2160p"}, {"q2k", "1440p"}, {"q1080", "1080p"}, {"q720", "720p"}, {"q480", "480p"}, {"q360", "360p"}};
    private static final long TTL = 10 * 60 * 1000L;

    /** An anime of YummyAnime; episodes: how many it has, 0 not known. */
    record Part(int id, int episodes) {}

    /** An episode as YummyAnime counts it. offset: the episodes of the season's parts before this one. */
    record Place(int id, int episode, int offset) {}

    interface Parts {
        Part get(int mal) throws IOException, JSONException;
    }

    private record Held(JSONArray list, long at) {}

    private final Map<String, Held> lists = new ConcurrentHashMap<>(); // answers by url: a playlist asks every episode of a title
    private final Map<Integer, Part> parts = new ConcurrentHashMap<>();
    private final Map<String, List<Track>> kept = new ConcurrentHashMap<>();
    private volatile String asked = "";

    public Aksor() {}

    @Override
    public List<Item> find(Title title) throws Exception {
        String key = title.type + title.tmdb;
        if (!key.equals(asked)) { // only the last title is kept
            asked = key;
            lists.clear();
            parts.clear();
            kept.clear();
        }
        JSONArray entries = list(ARM + title.tmdb, "");
        List<JSONObject> own = own(entries, title.type, title.imdb);
        Place at = !own.isEmpty() ? place(own, title.season, title.episode, this::part) : byKinopoisk(title);
        if (at == null) return List.of();
        List<Item> items = new ArrayList<>();
        for (JSONObject e : episodes(list(API + "anime/" + at.id(), "items"), at)) {
            String video = ask(API + "video/" + e.optString("id"));
            if (video == null) continue;
            List<Track> tracks = new ArrayList<>();
            for (Track t : qualities(new JSONObject(video).optJSONObject("qualities"))) if (there(t.url())) tracks.add(t);
            for (Track t : tracks) {
                kept.put(t.url(), tracks);
                items.add(new Item(voice(e), t.label(), t.url(), HEADERS));
            }
        }
        return items;
    }

    @Override
    public Stream open(Item item) {
        List<Track> tracks = kept.get(item.url());
        return new Stream(item.url(), HEADERS, tracks == null ? List.of() : tracks, List.of());
    }

    /**
     * arm's entries that are this title, oldest first (by MAL id). TMDB counts films and series apart, so one number is a film
     * and some other series: a film's entry is a MOVIE with no season, a series' one anything else but its films and OVAs.
     */
    static List<JSONObject> own(JSONArray entries, String type, String imdb) {
        TreeMap<Integer, JSONObject> out = new TreeMap<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject e = entries.optJSONObject(i);
            if (e == null || e.optInt("myanimelist") == 0) continue;
            String media = e.optString("media");
            boolean film = media.equals("MOVIE");
            if (type.equals("movie")) {
                String id = e.isNull("imdb") ? "" : e.optString("imdb");
                if (!film || !e.isNull("themoviedb-season") || !imdb.isEmpty() && !id.isEmpty() && !id.equals(imdb)) continue;
            } else if (film || media.equals("OVA") || e.optInt("themoviedb-season", 1) == 0) {
                continue;
            }
            out.put(e.optInt("myanimelist"), e);
        }
        return new ArrayList<>(out.values());
    }

    /**
     * Where TMDB's episode is: a season may be several anime in a row (Mushoku Tensei's first is 11 and 12 episodes). null: not
     * known for sure.
     */
    static Place place(List<JSONObject> entries, int season, int episode, Parts parts) throws IOException, JSONException {
        if (season == 0) { // a film
            Part p = entries.size() == 1 ? parts.get(entries.get(0).optInt("myanimelist")) : null;
            return p == null ? null : new Place(p.id(), 1, 0);
        }
        int before = 0;
        boolean started = false;
        for (JSONObject e : entries) {
            // One entry with no season is the whole show. shortcut: only its season 1 is found, TMDB's episode counts aren't given to plugins
            int s = !e.isNull("themoviedb-season") ? e.optInt("themoviedb-season") : entries.size() == 1 ? 1 : 0;
            if (s != season) {
                // another season amid this one: arm contradicts itself (Jujutsu Kaisen: 1, 2, 1), what follows can't be counted
                if (started) return null;
                continue;
            }
            started = true;
            Part p = parts.get(e.optInt("myanimelist"));
            if (p == null) return null;
            if (episode <= before + p.episodes() || p.episodes() == 0) return new Place(p.id(), episode - before, before);
            before += p.episodes();
        }
        return null;
    }

    /** The episode's uploads, one a voice. A later part may go on with the numbers of the one before it (13, 14…). */
    static List<JSONObject> episodes(JSONArray items, Place at) throws JSONException {
        int first = Integer.MAX_VALUE;
        for (int i = 0; i < items.length(); i++) {
            String n = items.getJSONObject(i).optString("episode");
            if (n.matches("\\d{1,5}")) first = Math.min(first, Integer.parseInt(n));
        }
        String want = String.valueOf(at.offset() > 0 && first > at.offset() ? at.offset() + at.episode() : at.episode());
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) if (items.getJSONObject(i).optString("episode").equals(want)) out.add(items.getJSONObject(i));
        return out;
    }

    static String voice(JSONObject e) {
        String studio = e.isNull("studio_name") ? "" : e.optString("studio_name").trim();
        if (!e.optBoolean("is_subtitle")) return studio;
        return studio.isEmpty() || studio.equalsIgnoreCase("subtitles") ? "Субтитры" : studio + " (субтитры)";
    }

    static List<Track> qualities(JSONObject q) {
        List<Track> out = new ArrayList<>();
        for (String[] k : QUALITIES) {
            String url = q == null || q.isNull(k[0]) ? "" : q.optString(k[0]).trim();
            if (url.startsWith("http")) out.add(new Track(k[1], url.replace(" ", "%20"))); // ".../MC Entertainment/25/1080.mpd"
        }
        return out;
    }

    // The mirror's Kinopoisk index names the first anime with the id: enough for a film and for a show of one entry, season 1.
    private Place byKinopoisk(Title title) throws IOException, JSONException {
        if (title.season > 1) return null;
        int kp = title.kinopoisk();
        JSONObject r = kp <= 0 ? null : record("kp", kp);
        if (r == null) return null;
        JSONObject ids = r.optJSONObject("remote_ids"), type = r.optJSONObject("type");
        String imdb = ids == null || ids.isNull("imdb_id") ? "" : ids.optString("imdb_id");
        if (!imdb.isEmpty() && !title.imdb.isEmpty() && !imdb.equals(title.imdb)) return null;
        boolean film = type != null && type.optString("alias").equals("movie");
        if (film != title.type.equals("movie")) return null;
        JSONArray order = r.optJSONArray("viewing_order");
        int shows = 0;
        for (int i = 0; order != null && i < order.length(); i++) {
            JSONObject t = order.getJSONObject(i).optJSONObject("type");
            if (t != null && t.optString("alias").equals("tv")) shows++;
        }
        return !film && shows > 1 ? null : new Place(r.optInt("anime_id"), film ? 1 : title.episode, 0);
    }

    private Part part(int mal) throws IOException, JSONException {
        Part p = parts.get(mal);
        if (p != null) return p;
        JSONObject r = record("mal", mal);
        if (r == null) return null;
        JSONObject eps = r.optJSONObject("episodes");
        p = new Part(r.optInt("anime_id"), eps == null ? 0 : eps.optInt("count"));
        parts.put(mal, p);
        return p;
    }

    // The mirror's files: i/<kind>/NN.json is id -> anime_url, a/NNN.json is anime_url -> record.
    private static JSONObject record(String kind, int id) throws IOException, JSONException {
        String index = ask(MIRROR + "i/" + kind + "/" + pad(id % 100, 2) + ".json");
        String url = index == null ? "" : new JSONObject(index).optString(String.valueOf(id));
        if (url.isEmpty()) return null;
        String file = ask(MIRROR + "a/" + pad(fnv(url) % 512, 3) + ".json");
        return file == null ? null : new JSONObject(file).optJSONObject(url);
    }

    static long fnv(String s) {
        long h = 0x811c9dc5L;
        for (int i = 0; i < s.length(); i++) h = ((h ^ s.charAt(i)) * 0x01000193L) & 0xffffffffL;
        return h;
    }

    private static String pad(long n, int width) {
        StringBuilder s = new StringBuilder(Long.toString(n));
        while (s.length() < width) s.insert(0, '0');
        return s.toString();
    }

    // The array an address answers with (under a name, "" the answer itself); empty when it has none.
    private JSONArray list(String url, String name) throws IOException, JSONException {
        Held h = lists.get(url);
        long now = System.currentTimeMillis();
        if (h != null && now - h.at() < TTL) return h.list();
        String text = ask(url);
        JSONArray a = text == null ? null : name.isEmpty() ? new JSONArray(text) : new JSONObject(text).optJSONArray(name);
        if (a == null) a = new JSONArray();
        lists.put(url, new Held(a, now));
        return a;
    }

    // Aksor lists voices whose files are deleted (Hunter x Hunter's JAM, all of Mushoku Tensei's second season, 2026-12-26): only what
    // its server confirms is shown. A TV asking every source at once may get no answer in time: asked twice, then not shown either.
    static boolean there(String url) {
        for (int i = 0; i < 2; i++) {
            try {
                HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
                try {
                    c.setRequestMethod("HEAD");
                    c.setConnectTimeout(3000);
                    c.setReadTimeout(3000);
                    for (Map.Entry<String, String> h : HEADERS.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
                    return c.getResponseCode() < 400;
                } finally {
                    c.disconnect();
                }
            } catch (IOException | IllegalArgumentException e) {
                // once more
            }
        }
        return false;
    }

    // null: 404, it has no such thing.
    private static String ask(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        try {
            c.setConnectTimeout(5000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0");
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
            if (code == 404) return null;
            if (code >= 400) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }
}
