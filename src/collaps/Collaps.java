package lampax.collaps;

import java.io.IOException;
import java.net.SocketTimeoutException;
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
    private record Page(JSONObject json, boolean failed) {}

    private final boolean dash;
    private final Kept<Page> pages; // both sources read the same one
    // By the stream's link, the oldest go first: an open list may be older than the episodes a playlist asked since.
    private final Map<String, List<Track>> subtitles = Collections.synchronizedMap(new LinkedHashMap<>() {
        private static final long serialVersionUID = 1;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<Track>> eldest) {
            return size() > 1000;
        }
    });

    public Collaps() {
        this(false, new Kept<>());
    }

    private Collaps(boolean dash, Kept<Page> pages) {
        this.dash = dash;
        this.pages = pages;
    }

    @Override
    public Map<String, Plugin> also() {
        return Map.of("Collaps (DASH)", new Collaps(true, pages));
    }

    @Override
    public void forget(Title title) {
        pages.drop(title);
    }

    @Override
    public List<Item> find(Title title) throws IOException {
        Page p = pages.get(title);
        if (p == null) {
            p = load(title);
            pages.put(title, p, p.json != null);
        }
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
    private static Page load(Title t) {
        int kp = t.kinopoisk();
        if (kp <= 0 && t.imdb.isEmpty()) return new Page(null, false);
        String text = ask(kp > 0 ? "kp/" + kp : "imdb/" + t.imdb);
        if (text != null && text.isEmpty() && kp > 0 && !t.imdb.isEmpty()) text = ask("imdb/" + t.imdb);
        return new Page(text == null ? null : Rows.player(text), text == null);
    }

    // collaps_api_search: the first host, the second when the first fails (but for a 404 that says no video); "" is nothing
    // found, null a failure.
    private static String ask(String api) {
        try {
            Reply a = fetch(Rows.url(api, false, http()), Rows.HEADERS);
            if (a.code() < 400) return a.body();
            if (Rows.unavailable(a.code(), a.body())) return "";
        } catch (IOException e) {
            // the second host is asked, as for any other error
        }
        try {
            Reply a = fetch(Rows.url(api, true, http()), Rows.HEADERS);
            return a.code() < 400 ? a.body() : Rows.unavailable(a.code(), a.body()) ? "" : null;
        } catch (SocketTimeoutException e) {
            return null;
        } catch (IOException e) {
            return ""; // not a timeout: nothing found
        }
    }
}
