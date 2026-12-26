package lampax.fanserials;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import local.lampanative.Plugin;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * FanSerials, the series-only balancer of Lampa's online_mod.js: the embed site's page for a Kinopoisk id carries the seasons,
 * episodes and voices, videos.php gives an episode's coded link and subtitles, asked anew each time. An item is a voice, its url
 * that request.
 */
public final class FanSerials extends Plugin {
    /** A title's page. data null: it has none; notice: what the site says instead, null nothing. */
    private record Page(JSONObject data, String notice, boolean failed) {}

    private final Kept<Page> pages = new Kept<>();

    public FanSerials() {}

    @Override
    public void forget(Title title) {
        pages.drop(title);
    }

    @Override
    public List<Item> find(Title title) throws IOException, Problem {
        Page p = pages.get(title);
        if (p == null) {
            p = load(title);
            pages.put(title, p, p.data != null);
        }
        if (p.failed) throw new IOException("no answer");
        List<Item> items = Rows.items(p.data, title.season, title.episode, http());
        if (items.isEmpty() && p.notice != null && title.type.equals("tv")) throw new Problem(p.notice); // it has series only: a film isn't there anyway
        return items;
    }

    private static Page load(Title title) {
        int kp = title.kinopoisk();
        if (kp <= 0) return new Page(null, null, false); // no sure Kinopoisk id: it is asked by nothing else
        try {
            Reply a = fetch(Rows.pageUrl(kp, http()), Rows.HEADERS);
            if (Rows.notFound(a.code(), a.body())) return new Page(null, null, false);
            if (a.code() >= 400) throw new IOException("HTTP " + a.code());
            return new Page(Rows.playerData(a.body()), Rows.region(a.body()), false);
        } catch (IOException e) {
            return new Page(null, null, true);
        }
    }

    // getStream(): the coded link; an HLS master is read for its variants (the master itself when it can't be).
    @Override
    public Stream open(Item item) throws IOException, JSONException {
        Reply a = fetch(item.url(), Rows.HEADERS);
        if (a.code() >= 400) throw new IOException("HTTP " + a.code());
        JSONObject json = new JSONObject(a.body());
        String file = Rows.decode(json.optString("h", ""));
        if (file == null) return null;
        List<Track> q = List.of();
        if (file.startsWith("https://") && file.endsWith(".m3u8")) {
            try {
                q = Rows.variants(fetch(file, Map.of()).body(), file);
            } catch (IOException e) {
                // the master itself plays, as in online_mod.js
            }
        }
        return new Stream(q.isEmpty() ? file : q.get(0).url(), Map.of(), q, Rows.subtitles(json, item.url()));
    }
}
