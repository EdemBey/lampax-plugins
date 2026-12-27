package lampax.narutobased;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Naruto Based, the plugin's balancer on the anime.home.kopenkin.tech site's "Lampa-friendly" API: a catalog search names the
 * series (or single episodes), a series lists its seasons and episodes with mirror tokens, the site's play route answers with a
 * redirect to the mp4, and its player route lists the qualities per provider. A row is a language of an episode; open() asks the
 * player route (through r.jina.ai when the site itself does not answer) for the best quality. Moved out of LampaX.
 */
public final class NarutoBased extends Plugin {
    private static final long CACHE_MS = 5 * 60 * 1000;
    private static final long LIFE = 10 * 60_000L, BAD = 5_000L;
    private static final int MAX = 8;

    // qualityCache (5 minutes, by the item's url): the quality map and the external player's options.
    private record Cached(long time, Map<String, String> map, List<Track> options) {}

    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    // Each row's player address (the built-in row's page), by its play url.
    private final Map<String, String> pages = new ConcurrentHashMap<>();
    // The catalog's episodes by their choice handle ("ep:<slug>"), for the pick of an episode card.
    private final Map<String, JSONObject> direct = new ConcurrentHashMap<>();

    // What the plugin keeps after its search: the series' payload, a direct episode, or the candidates left (one card per key).
    private record Held(JSONObject data, List<Choice> choices, List<Own> own, String problem) {}

    private record Slot(long until, Held held) {}

    private final Map<String, Slot> held = new LinkedHashMap<>();

    public NarutoBased() {}

    private synchronized Held getHeld(String key) {
        Slot s = held.get(key);
        if (s != null && s.until <= System.currentTimeMillis()) {
            held.remove(key);
            s = null;
        }
        return s == null ? null : s.held;
    }

    private synchronized void putHeld(String key, Held h, long life) {
        held.remove(key);
        held.put(key, new Slot(System.currentTimeMillis() + life, h));
        while (held.size() > MAX) held.remove(held.keySet().iterator().next());
    }

    private synchronized void forgetHeld(String key) {
        held.remove(key);
    }

    private static String key(Title title) {
        return title.type + "_" + title.tmdb;
    }

    // narutobased_site: no trailing slashes; empty: the default.
    private String site() {
        String s = option("narutobased_site").replaceAll("/+$", "");
        return s.isEmpty() ? Rows.SITE : s;
    }

    // online_mod_narutobased_quality_proxy: JINA unless set; "" means the default (Prefs.text's default in the built-in).
    private String proxy() {
        String p = option("narutobased_quality_proxy");
        return p.isEmpty() ? Rows.JINA : p;
    }

    private static String episodeWord() {
        switch (lang()) {
            case "ru":
                return "Серия";
            case "uk":
                return "Серія";
            case "be":
                return "Серыя";
            default:
                return "Episode";
        }
    }

    @Override
    public void forget(Title title) {
        forgetHeld(key(title));
    }

    @Override
    public List<Item> find(Title title) throws Exception {
        String k = key(title);
        String picked = title.picked() == null ? "" : title.picked();
        if (!picked.isEmpty()) return chosen(title, k, picked);
        Held h = getHeld(k);
        if (h != null) return answer(title, h);
        return search(title, k);
    }

    // The kept find: choices again, the problem, or the rows of the series/direct episode for the asked episode.
    private List<Item> answer(Title title, Held h) throws Problem {
        if (!h.choices.isEmpty()) title.choices(h.choices, false);
        if (h.problem != null) throw new Problem(h.problem);
        return h.data == null ? new ArrayList<Item>() : rows(h, title);
    }

    private List<Item> rows(Held h, Title title) {
        JSONObject directEpisode = h.data.optJSONObject("direct");
        if (directEpisode != null) return map(Rows.episodeRows(site(), directEpisode, title.card));
        int season = title.season, episode = title.episode;
        int[] at = season > 0 && episode > 0 ? title.place(season, episode, h.own == null ? List.<Own>of() : h.own) : new int[] {season, episode};
        if (at == null) return new ArrayList<Item>();
        return map(Rows.rows(site(), h.data, at[0], at[1], title.card));
    }

    private List<Item> map(List<Rows.Out> outs) {
        if (pages.size() > 1500) pages.clear();
        List<Item> items = new ArrayList<>();
        for (Rows.Out o : outs) {
            pages.put(o.item().url(), o.based() == null ? "" : o.based());
            items.add(o.item());
        }
        return items;
    }

    // pick: a series (its slug) or an episode chosen from the list the search left; null: search for it.
    private List<Item> chosen(Title title, String k, String picked) throws Problem {
        if (picked.startsWith("ep:")) {
            JSONObject e = direct.get(picked);
            if (e == null) {
                putHeld(k, new Held(null, List.of(), null, null), BAD);
                return new ArrayList<Item>();
            }
            if (Rows.languages(e).isEmpty()) {
                putHeld(k, new Held(null, List.of(), null, Rows.NO_SOURCES), BAD);
                throw new Problem(Rows.NO_SOURCES);
            }
            try {
                Held h = new Held(new JSONObject().put("direct", e), List.of(), null, null);
                putHeld(k, h, LIFE);
                return map(Rows.episodeRows(site(), e, title.card));
            } catch (JSONException ex) {
                putHeld(k, new Held(null, List.of(), null, Rows.NO_SOURCES), BAD);
                throw new Problem(Rows.NO_SOURCES);
            }
        }
        try {
            String site = site();
            JSONObject p = Rows.series(json(Rows.seriesUrl(site, picked), 20));
            if (p == null) {
                putHeld(k, new Held(null, List.of(), null, null), BAD);
                return new ArrayList<Item>();
            }
            Held h = new Held(p, List.of(), Rows.own(site, p), null);
            putHeld(k, h, LIFE);
            return rows(h, title);
        } catch (IOException e) {
            putHeld(k, new Held(null, List.of(), null, Rows.DOWN), BAD);
            throw new Problem(Rows.DOWN);
        }
    }

    private List<Item> search(Title title, String k) throws Problem {
        String site = site();
        try {
            // search(): the shown title, the card's own names, then the alternative titles; each once (normalized)
            List<String> all = new ArrayList<>();
            all.add(title.name());
            all.add(title.card);
            all.add(title.original);
            all.addAll(title.originals());
            List<String> queries = new ArrayList<>();
            for (String q : all) {
                String n = Rows.norm(q == null ? "" : q);
                boolean seen = false;
                for (String x : queries) seen |= Rows.norm(x).equals(n);
                if (!n.isEmpty() && !seen) queries.add(q);
            }
            for (String q : queries) {
                JSONObject p = Rows.payload(json(Rows.catalogUrl(site, q), 15));
                JSONArray series = Rows.named(p == null ? null : p.optJSONArray("series"), all);
                JSONArray episodes = Rows.named(p == null ? null : p.optJSONArray("episodes"), all);
                if (series != null && series.length() > 0) {
                    List<Choice> cards = Rows.seriesCandidates(series, title.name());
                    if (cards.size() == 1) return chosen(title, k, cards.get(0).id());
                    if (!cards.isEmpty()) {
                        title.choices(cards, false);
                        putHeld(k, new Held(null, cards, null, null), LIFE);
                        return new ArrayList<Item>();
                    }
                    break;
                }
                if (episodes != null && episodes.length() > 0) {
                    for (int i = 0; i < episodes.length(); i++) {
                        JSONObject e = episodes.optJSONObject(i);
                        if (e != null && !e.isNull("slug")) direct.put("ep:" + e.optString("slug"), e);
                    }
                    List<Choice> cards = Rows.episodeCandidates(episodes, title.name(), episodeWord());
                    if (cards.size() == 1 && cards.get(0).data() != null) return chosen(title, k, cards.get(0).data());
                    if (cards.size() > 1) {
                        title.choices(cards, false);
                        putHeld(k, new Held(null, cards, null, null), LIFE);
                        return new ArrayList<Item>();
                    }
                    break;
                }
            }
            putHeld(k, new Held(null, List.of(), null, null), BAD);
            return new ArrayList<Item>();
        } catch (IOException e) {
            putHeld(k, new Held(null, List.of(), null, Rows.DOWN), BAD);
            throw new Problem(Rows.DOWN);
        }
    }

    // An answer that is no JSON is no answer of the site's: the plugin finds nothing in it.
    private static JSONObject json(String url, int seconds) throws IOException {
        Reply a = fetch(url, Map.of(), null, seconds);
        if (a.code() >= 400) throw new IOException("HTTP " + a.code());
        try {
            return new JSONObject(a.body());
        } catch (JSONException e) {
            return null;
        }
    }

    private static String get(String url, int seconds) throws IOException {
        Reply a = fetch(url, Map.of(), null, seconds);
        if (a.code() >= 400) throw new IOException("HTTP " + a.code());
        return a.body();
    }

    // resolveQuality() and startPlayback() for the external player: the best quality the player route lists, else the play
    // route's own address; the list is that address as "Auto" and the route's options.
    @Override
    public Stream open(Item item, boolean later) {
        String url = item.url() == null ? "" : item.url();
        String based = page(url);
        Cached c = cache.get(url);
        if (c != null && System.currentTimeMillis() - c.time >= CACHE_MS) c = null;
        // A playlist's other episodes: startPlayback() gives the external player the play route's address as it is (the player
        // route takes seconds an episode); the player asks qualitySource() when it opens one.
        if (c == null && later) {
            return new Stream(url, Map.of(), List.of(), List.of(), "", "", "", based, animeOf(based));
        }
        if (c == null) c = resolve(url, based);
        List<Track> list = new ArrayList<>();
        list.add(new Track("Auto", url));
        if (c != null) for (Track o : c.options) if (!o.url().isEmpty() && !hasUrl(list, o.url())) list.add(o);
        String best = c == null ? "" : Rows.best(c.map);
        String play = best.isEmpty() ? url : best;
        return new Stream(play, Map.of(), list, List.of(), "", "", "", based, animeOf(based));
    }

    private String page(String url) {
        String p = pages.get(url);
        return p == null ? "" : p;
    }

    private static boolean hasUrl(List<Track> list, String url) {
        for (Track t : list) if (t.url().equals(url)) return true;
        return false;
    }

    private static Anime animeOf(String based) {
        return new Anime("", Rows.malId(based), "", Rows.malEpisode(based));
    }

    @Override
    public boolean bests() {
        return true;
    }

    // The best height the player route lists for "Where to watch"; the answer is kept for the play (qualityCache).
    @Override
    public int best(Item item) {
        String url = item.url() == null ? "" : item.url();
        Cached c = cache.get(url);
        if (c == null || System.currentTimeMillis() - c.time >= CACHE_MS) c = resolve(url, page(url));
        return c == null ? 0 : Rows.height(c.map);
    }

    private Cached resolve(String url, String based) {
        if (based.isEmpty()) return null;
        String text;
        try {
            text = get(based, 20);
        } catch (IOException e) {
            String proxied = Rows.proxied(proxy(), based);
            if (proxied.isEmpty()) return null;
            try {
                text = get(proxied, 30);
            } catch (IOException e2) {
                return null;
            }
        }
        try {
            JSONObject payload = Rows.payload(Rows.jsonText(text));
            String site = site();
            Map<String, String> map = Rows.qualityMap(payload, site);
            if (Rows.best(map).isEmpty()) return null; // No playable sources
            Cached c = new Cached(System.currentTimeMillis(), map, Rows.options(payload, site));
            cache.put(url, c);
            return c;
        } catch (JSONException e) {
            return null;
        }
    }
}
