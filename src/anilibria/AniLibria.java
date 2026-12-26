package lampax.anilibria;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * AniLibria.top source plugin, ported from the app's AniLibria and AniLibriaRows
 * (online_mod.js anilibria2, api.anilibria.app).
 */
public final class AniLibria extends Plugin {
    private static final String BASE = "https://api.anilibria.app/api/v1/";
    private static final String VOICE = "AniLibria";
    private static final String UA = "Mozilla/5.0";
    private static final long RELEASE_TTL = 10 * 60 * 1000L;

    private static final Pattern JUNK = Pattern.compile("[\\s.,:;’'`!?]+");
    private static final Pattern DASHES = Pattern.compile("[\\-‐-―⸺⸻﹘﹣－]+");
    private static final String[] ROMAN = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};

    private record Held(JSONObject release, long at) {}

    private final Map<String, Held> releases = new ConcurrentHashMap<>();
    private final Map<String, List<Track>> kept = new ConcurrentHashMap<>();

    public AniLibria() {}

    @Override
    public List<Item> find(Title title) throws Exception {
        String key = title.type + ":" + title.tmdb;
        long now = System.currentTimeMillis();
        Held h = releases.get(key);
        if (h == null || now - h.at() > RELEASE_TTL) {
            JSONObject release = release(title);
            if (release == null) return List.of();
            h = new Held(release, now);
            releases.put(key, h);
        }
        JSONObject ep = episode(h.release(), title.season, title.episode);
        if (ep == null) return List.of();
        List<Track> tracks = qualities(ep);
        kept.clear();
        for (Track t : tracks) kept.put(t.url(), tracks);
        List<Item> items = new ArrayList<>();
        for (Track t : tracks) items.add(new Item(VOICE, t.label(), t.url(), Map.of()));
        return items;
    }

    @Override
    public Stream open(Item item) {
        List<Track> tracks = kept.get(item.url());
        return new Stream(item.url(), item.headers(), tracks == null ? List.of() : tracks, List.of());
    }

    private static JSONObject release(Title title) throws IOException, JSONException {
        int year = 0;
        try {
            year = Integer.parseInt(title.year.trim());
        } catch (RuntimeException e) {
            // no year
        }
        String shown = title.name();
        if (shown == null) shown = "";
        List<String> originals = title.originals();
        if (originals == null) originals = List.of();
        JSONArray found = search(shown);
        JSONObject hit = pick(found, originals, shown, year);
        // Only when the shown title finds nothing, ask the original title once more.
        if (found.length() == 0 && !originals.isEmpty() && !originals.get(0).equals(shown)) {
            hit = pick(search(originals.get(0)), originals, shown, year);
        }
        if (hit == null) return null;
        return get(releaseUrl(hit.optInt("id")));
    }

    private static JSONArray search(String query) throws IOException, JSONException {
        return new JSONArray(ask(searchUrl(query)));
    }

    private static JSONObject get(String url) throws IOException, JSONException {
        return new JSONObject(ask(url));
    }

    private static String ask(String url) throws IOException {
        HttpURLConnection c;
        try {
            c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        } catch (IllegalArgumentException e) {
            throw new IOException("bad URL", e);
        }
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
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

    // encodeURIComponent: a space is %20.
    private static String searchUrl(String query) {
        return BASE + "app/search/releases?query=" + enc(query).replace("+", "%20");
    }

    private static String releaseUrl(int id) {
        return BASE + "anime/releases/" + id;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e); // UTF-8 is always there
        }
    }

    // The plugin's normalizeTitle: lower case, one dash, "е" for "ё", the punctuation a space.
    private static String norm(String s) {
        String t = DASHES.matcher(s.toLowerCase(Locale.ROOT)).replaceAll("-").replace('ё', 'е');
        return JUNK.matcher(t).replaceAll(" ").trim();
    }

    private static boolean contains(List<String> strings, List<String> titles) {
        for (String t : titles) {
            if (t.isEmpty()) continue;
            for (String s : strings) if (!s.isEmpty() && norm(s).contains(norm(t))) return true;
        }
        return false;
    }

    private static boolean equal(List<String> strings, List<String> titles) {
        for (String t : titles) {
            if (t.isEmpty()) continue;
            for (String s : strings) if (!s.isEmpty() && norm(s).equals(norm(t))) return true;
        }
        return false;
    }

    private static List<String> names(JSONObject c) {
        JSONObject n = c.optJSONObject("name");
        List<String> out = new ArrayList<>();
        for (String k : new String[] {"english", "main", "alternative"}) out.add(n == null || n.isNull(k) ? "" : n.optString(k));
        return out;
    }

    // The plugin's search(): releases whose names contain a card title, narrowed by the year (exact, else ±1);
    // one left with an equal name and a year within one is the release. Otherwise null.
    private static JSONObject pick(JSONArray items, List<String> originals, String title, int year) {
        List<JSONObject> cards = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) if (items.optJSONObject(i) != null) cards.add(items.optJSONObject(i));
        List<String> shown = title == null || title.isEmpty() ? List.of() : List.of(title);
        boolean sure = false;
        for (List<String> want : List.of(originals, shown)) {
            if (want.isEmpty()) continue;
            List<JSONObject> tmp = new ArrayList<>();
            for (JSONObject c : cards) if (contains(names(c), want)) tmp.add(c);
            if (!tmp.isEmpty()) {
                cards = tmp;
                sure = true;
            }
        }
        if (cards.size() > 1 && year > 0) {
            List<JSONObject> tmp = new ArrayList<>();
            for (JSONObject c : cards) if (c.optInt("year") == year) tmp.add(c);
            if (tmp.isEmpty()) for (JSONObject c : cards) if (near(c.optInt("year"), year, 2)) tmp.add(c);
            if (!tmp.isEmpty()) cards = tmp;
        }
        if (!sure || cards.size() != 1) return null;
        JSONObject c = cards.get(0);
        boolean yearOk = year <= 0 || c.optInt("year") <= 0 || near(c.optInt("year"), year, 2);
        return yearOk && (equal(names(c), originals) || equal(names(c), shown)) ? c : null;
    }

    private static boolean near(int year, int of, int gap) {
        return year > 0 && year > of - gap && year < of + gap;
    }

    // The episode's HLS links, best first (extractItems): 1080p, 720p, 480p when it has them.
    private static List<Track> qualities(JSONObject episode) {
        List<Track> out = new ArrayList<>();
        for (int q : new int[] {1080, 720, 480}) {
            String url = episode.isNull("hls_" + q) ? "" : episode.optString("hls_" + q).trim();
            if (url.startsWith("https://")) out.add(new Track(q + "p", url));
        }
        return out;
    }

    // A movie release (one episode) or a one-episode release is the film (season 0); else the ordinal.
    private static JSONObject episode(JSONObject release, int season, int episode) {
        JSONArray eps = release.optJSONArray("episodes");
        if (eps == null || eps.length() == 0) return null;
        JSONObject type = release.optJSONObject("type");
        boolean movie = type != null && "MOVIE".equals(type.optString("value"));
        if ((movie && eps.length() == 1) || season < 1) {
            JSONObject first = eps.optJSONObject(0);
            for (int i = 1; i < eps.length(); i++) {
                JSONObject e = eps.optJSONObject(i);
                if (e != null && (first == null || e.optInt("ordinal") < first.optInt("ordinal"))) first = e;
            }
            return first;
        }
        if (season > 1 && !seasonOf(release, season)) return null;
        for (int i = 0; i < eps.length(); i++) {
            JSONObject e = eps.optJSONObject(i);
            if (e != null && e.optInt("ordinal") == episode) return e;
        }
        return null;
    }

    // "… 2", "2nd Season", "Season 2", "II": the season's number standing alone in a name.
    private static boolean seasonOf(JSONObject release, int season) {
        Pattern n = Pattern.compile("(?<!\\d)" + season + "(?!\\d)"
            + (season < ROMAN.length ? "|(?<![A-Za-z])" + ROMAN[season] + "(?![A-Za-z])" : ""));
        for (String name : names(release)) if (n.matcher(name).find()) return true;
        return false;
    }
}
