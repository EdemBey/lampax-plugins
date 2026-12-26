package lampax.collaps;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import local.lampanative.Plugin;
import org.json.JSONObject;

/**
 * Collaps and Collaps (DASH), the balancer of Lampa's online_mod.js on the nextembed embed API: the page for a Kinopoisk (else
 * IMDb) id carries makePlayer({...}) with the film's source or the seasons' episodes, each with its stream and subtitles. An item
 * is a voice of the episode (or the film), its url the stream itself.
 */
public final class Collaps extends Plugin {
    /** A title's page, null: there is none; failed: neither host answered. */
    private record Page(JSONObject json, boolean failed, long until) {}

    /** The pages of the last few titles, ten minutes each, a failure or nothing for five seconds. Both sources read the same one. */
    private static final class Pages {
        private static final long LIFE = 10 * 60_000L, SHORT = 5_000L;
        private final Map<String, Page> kept = new LinkedHashMap<>(8, 0.75f, true) {
            private static final long serialVersionUID = 1;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Page> eldest) {
                return size() > 4;
            }
        };

        synchronized Page get(String key) {
            Page p = kept.get(key);
            return p == null || System.currentTimeMillis() >= p.until ? null : p;
        }

        synchronized Page put(String key, JSONObject json, boolean failed) {
            Page p = new Page(json, failed, System.currentTimeMillis() + (json == null ? SHORT : LIFE));
            kept.put(key, p);
            return p;
        }

        synchronized void drop(String key) {
            kept.remove(key);
        }
    }

    private final boolean dash;
    private final Pages pages;
    // By the stream's link, the oldest go first: an open list may be older than the episodes a playlist asked since.
    private final Map<String, List<Track>> subtitles = Collections.synchronizedMap(new LinkedHashMap<>() {
        private static final long serialVersionUID = 1;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<Track>> eldest) {
            return size() > 1000;
        }
    });

    public Collaps() {
        this(false, new Pages());
    }

    private Collaps(boolean dash, Pages pages) {
        this.dash = dash;
        this.pages = pages;
    }

    @Override
    public Map<String, Plugin> also() {
        return Map.of("Collaps (DASH)", new Collaps(true, pages));
    }

    private static String key(Title t) {
        return t.type + "_" + t.tmdb;
    }

    @Override
    public void forget(Title title) {
        pages.drop(key(title));
    }

    @Override
    public List<Item> find(Title title) throws IOException {
        Page p = pages.get(key(title));
        if (p == null) p = load(title);
        if (p.failed) throw new IOException("neither host answers");
        List<Item> items = Rows.items(p.json, title.season, title.episode, dash, http());
        for (Item i : items) subtitles.put(i.url(), Rows.subtitles(p.json, i.url(), dash, http()));
        return items;
    }

    @Override
    public Stream open(Item item) {
        List<Track> subs = subtitles.get(item.url());
        return new Stream(item.url(), Rows.HEADERS, List.of(), subs == null ? List.of() : subs);
    }

    // search(): kp/<id>, else imdb/<id>; an empty answer asks imdb/<imdb id> too (when the first was the Kinopoisk one).
    private Page load(Title t) {
        int kp = t.kinopoisk();
        if (kp <= 0 && t.imdb.isEmpty()) return pages.put(key(t), null, false);
        String text = ask(kp > 0 ? "kp/" + kp : "imdb/" + t.imdb);
        if (text != null && text.isEmpty() && kp > 0 && !t.imdb.isEmpty()) text = ask("imdb/" + t.imdb);
        return pages.put(key(t), text == null ? null : Rows.player(text), text == null);
    }

    // collaps_api_search: the first host, the second when the first fails (but for a 404 that says no video); "" is nothing
    // found, null a failure.
    private static String ask(String api) {
        try {
            Answer a = get(Rows.url(api, false, http()));
            if (a.code < 400) return a.body;
            if (Rows.unavailable(a.code, a.body)) return "";
        } catch (IOException e) {
            // the second host is asked, as for any other error
        }
        try {
            Answer a = get(Rows.url(api, true, http()));
            return a.code < 400 ? a.body : Rows.unavailable(a.code, a.body) ? "" : null;
        } catch (SocketTimeoutException e) {
            return null;
        } catch (IOException e) {
            return ""; // not a timeout: nothing found
        }
    }

    private record Answer(int code, String body) {}

    private static Answer get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        try {
            c.setConnectTimeout(10_000);
            c.setReadTimeout(10_000);
            c.setUseCaches(false);
            for (Map.Entry<String, String> h : Rows.HEADERS.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
            int code = c.getResponseCode();
            try (InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) {
                return new Answer(code, in == null ? "" : read(in));
            }
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) >= 0; ) {
            out.write(b, 0, n);
            if (out.size() > 8 << 20) throw new IOException("the page is too large");
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
