package lampax.kodik;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Kodik, the plugin's balancer on kodik-api.com: the search names the title and its voices (the token is fetched at run time by
 * the app and given only to its own plugins), each voice's row is a player page, and open() walks that page down to the HLS
 * links, which are short-lived and so asked only when OK is pressed. The app keeps the placing (Title.place with the list,
 * its seasons and rows). Moved out of LampaX.
 */
public final class Kodik extends Plugin {
    private static final String UA = "Mozilla/5.0";
    private static final Map<String, String> HEADERS = Map.of("User-Agent", UA);
    private static final long LIFE = 10 * 60_000L, BAD = 5_000L;
    private static final int MAX = 8;

    private final Map<String, String> shiki = Collections.synchronizedMap(new LinkedHashMap<String, String>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> e) {
            return size() > 600;
        }
    });
    private volatile String lastPlayer = "", lastInfo = "";
    // The watch-order pick last seen: a new pick forgets what was kept for the card, as the built-in's Online.Part identity did.
    private Plugin.WatchOrder opened;
    // The media of the candidates left by the latest search, by the handle a Choice carries.
    private final Map<String, JSONObject> media = new ConcurrentHashMap<>();

    private record Payload(List<JSONObject> items, List<Own> own, List<PartSeason> seasons, List<PartRow> rows) {}

    // What the plugin keeps after its search: the picked title's list (or merged list), or the candidates left.
    private record Held(Payload payload, List<Choice> choices, boolean kpUsed, String problem) {}

    private record Slot(long until, Held held) {}

    private final Map<String, Slot> held = new LinkedHashMap<>();

    public Kodik() {}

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

    private synchronized void removeHeld(String key) {
        held.remove(key);
    }

    @Override
    public boolean specials() {
        return true;
    }

    @Override
    public boolean parts() {
        return true;
    }

    private static String cardKey(Title title) {
        return title.type + "_" + title.tmdb;
    }

    // The part's own find is kept apart from the card's usual one.
    private static String heldKey(Title title, Plugin.WatchOrder wo) {
        String card = cardKey(title);
        return wo != null ? card + "#" + wo.shikimori() + "@" + wo.part() : card;
    }

    private static String heldKey(Title title) {
        return heldKey(title, title.watchOrder());
    }

    @Override
    public void forget(Title title) {
        removeHeld(heldKey(title));
    }

    @Override
    public List<Item> find(Title title) throws Exception {
        String key = heldKey(title);
        try {
            String picked = title.picked() == null ? "" : title.picked();
            if (!picked.isEmpty()) return chosen(title, picked);
            Plugin.WatchOrder wo = title.watchOrder();
            if (wo != null && wo != opened) {
                opened = wo;
                removeHeld(heldKey(title, wo)); // opened anew: searched anew
            }
            key = heldKey(title, wo);
            Held h = getHeld(key);
            if (h != null) return answer(title, h);
            return normal(title, key, wo);
        } catch (Problem p) {
            if (getHeld(key) == null) putHeld(key, new Held(null, List.of(), false, p.getMessage()), BAD); // a refusal: not asked again for every episode
            throw p;
        } catch (IOException | JSONException e) {
            putHeld(key, new Held(null, List.of(), false, Rows.DOWN), BAD);
            throw new Problem(Rows.DOWN);
        }
    }

    private List<Item> answer(Title title, Held h) throws Problem {
        if (!h.choices.isEmpty()) title.choices(h.choices, false);
        if (h.kpUsed) title.kinopoisk(); // restore the Kinopoisk lookup's state on this thread
        if (h.payload != null) return rowsOf(h.payload, title);
        if (h.problem != null) throw new Problem(h.problem);
        return new ArrayList<Item>();
    }

    // pick: a title chosen from the list the search left (success(data[0])); null: search for it.
    private List<Item> chosen(Title title, String picked) throws Problem, IOException, JSONException {
        String key = heldKey(title);
        JSONObject media = this.media.get(picked);
        if (media == null) {
            putHeld(key, new Held(null, List.of(), false, null), BAD);
            return new ArrayList<Item>();
        }
        String token = appKey("kodik");
        if (token == null) {
            putHeld(key, new Held(null, List.of(), false, Rows.NO_KEY), BAD);
            throw new Problem(Rows.NO_KEY);
        }
        return openMedia(title, key, token, media, true, false);
    }

    private List<Item> normal(Title title, String key, Plugin.WatchOrder wo) throws Problem, IOException, JSONException {
        String token = appKey("kodik");
        if (token == null) {
            putHeld(key, new Held(null, List.of(), false, Rows.NO_KEY), BAD);
            throw new Problem(Rows.NO_KEY);
        }
        if (wo != null && wo.shikimori() == 0) {
            putHeld(key, new Held(null, List.of(), false, null), BAD);
            return new ArrayList<Item>(); // OVA with no Shikimori id: do not fall back to the parent show
        }
        boolean part = wo != null && Parts.mode(false, !wo.urls().isEmpty(), wo.part(), wo.shikimori()) == Parts.Mode.SINGLE;
        if (part) { // l.15497: the one part's rows, else the neighbouring part, else the title search alone
            List<JSONObject> one = onePart(token, wo, title);
            if (one != null) {
                Payload payload = payload(one, null);
                List<Item> rows = rowsOf(payload, title);
                putHeld(key, new Held(payload, List.of(), false, null), LIFE);
                return rows;
            }
        }
        List<String> orderUrls = part ? List.<String>of() : title.order();
        if (!orderUrls.isEmpty()) { // l.15529: the franchise's parts as seasons (mergeParts)
            List<String> ownList = title.own();
            long[] ids = Order.shikimoriIds(orderUrls, ownList, this::yummy, 3000);
            long own = ownList == null || ownList.isEmpty() || !ownList.get(0).matches("\\d+") ? 0 : Long.parseLong(ownList.get(0));
            List<Parts.Fetched> fetched = fetchParts(token, ids);
            Parts.Merged mg = Parts.merge(fetched, -1, Parts.preselectId(0, own), title.showName);
            if (mg != null) {
                Payload payload = payload(mg.items(), mg);
                List<Item> rows = rowsOf(payload, title);
                putHeld(key, new Held(payload, List.of(), false, null), LIFE);
                return rows;
            }
        }
        int year = 0;
        try {
            year = Integer.parseInt(title.showYear.trim());
        } catch (RuntimeException e) {
            // no year
        }
        // online_mod.js kodik: select_title is the Russian title, orig_titles every alternative title + the originals
        String shown = title.filmName();
        List<String> originals = title.filmOriginals();
        String imdb = title.showImdb;
        // The Kinopoisk id first, as the plugin asks; the IMDb id when it names nothing (or no id was found).
        int kp = part ? 0 : title.kinopoisk();
        String byId = part ? "" : Rows.byIdUrl(token, kp, imdb);
        JSONArray found = byId.isEmpty() ? new JSONArray() : results(byId);
        if (found.length() == 0 && kp > 0 && !imdb.isEmpty()) found = results(Rows.byImdbUrl(token, imdb));
        Rows.Pick got = Rows.pick(found, imdb, kp, originals, shown, year);
        // the card's own Shikimori id names one title: its first result, before the title search (KodikRows.byShikimoriUrl)
        List<String> ownList = part ? null : title.own();
        String shiki = ownList == null || ownList.isEmpty() ? "" : Rows.byShikimoriUrl(token, ownList.get(0));
        if (got.media() == null && !got.similars() && !shiki.isEmpty()) {
            JSONArray byShiki = results(shiki);
            if (byShiki.length() > 0 && byShiki.optJSONObject(0) != null) got = new Rows.Pick(byShiki.optJSONObject(0), List.of());
        }
        if (!part && got.media() == null && !got.similars()) {
            String word = Rows.longestWord(shown);
            if (!word.isEmpty()) got = search(token, Rows.byTitlePartUrl(token, word), kp, imdb, originals, shown, year);
        }
        if (got.media() == null && !got.similars()) {
            JSONArray byTitle = results(Rows.byTitleUrl(token, shown));
            got = Rows.orAll(Rows.pick(byTitle, imdb, kp, originals, shown, year), byTitle);
        }
        boolean kpUsed = !part;
        if (got.media() == null) {
            if (got.similars()) {
                if (media.size() > 1000) media.clear();
                List<Choice> choices = Rows.candidates(got.left(), media);
                title.choices(choices, false);
                putHeld(key, new Held(null, choices, kpUsed, Rows.NO_MATCH), LIFE);
                throw new Problem(Rows.NO_MATCH);
            }
            putHeld(key, new Held(null, List.of(), kpUsed, null), BAD);
            return new ArrayList<Item>();
        }
        return openMedia(title, key, token, got.media(), false, kpUsed);
    }

    private List<Item> openMedia(Title title, String key, String token, JSONObject media, boolean picked, boolean kpUsed) throws IOException, JSONException, Problem {
        String url = Rows.detailUrl(token, media);
        if (url.isEmpty()) {
            putHeld(key, new Held(null, List.of(), picked ? false : kpUsed, null), BAD);
            return new ArrayList<Item>();
        }
        JSONArray results = results(url);
        List<JSONObject> its = Rows.ofTitle(results, media);
        Payload payload = payload(its, null);
        List<Item> rows = rowsOf(payload, title);
        putHeld(key, new Held(payload, List.of(), picked ? false : kpUsed, null), LIFE);
        return rows;
    }

    // l.15497-15527: the part by its Shikimori id; Kodik has no such entry (a special inside a season): the next part of the order, where
    // it usually sits as episode 0, else the nearest before. null: neither has rows (the title search follows).
    private List<JSONObject> onePart(String token, Plugin.WatchOrder wo, Title title) throws Problem {
        JSONArray one = new JSONArray();
        try {
            one = results(Rows.detailUrl(token, new JSONObject().put("shikimori_id", wo.shikimori())));
        } catch (IOException | JSONException e) {
            // a failed read is no rows
        }
        if (one.length() > 0 && one.optJSONObject(0) != null) return Rows.ofTitle(one, one.optJSONObject(0));
        long[] ids = Order.shikimoriIds(wo.urls(), wo.own(), this::yummy, 3000);
        List<Parts.Fetched> all = fetchParts(token, ids);
        int at = Parts.neighbour(all, wo.part(), ids.length);
        if (at < 0) return null;
        List<JSONObject> rows = all.get(at).results();
        return Rows.ofTitle(new JSONArray(rows), rows.get(0));
    }

    // kodik_api_search_parts (l.15114): every part's results by its Shikimori id, 4 at a time, 15 s in all (empty: none or failed)
    private List<Parts.Fetched> fetchParts(String token, long[] ids) throws Problem {
        List<Parts.Fetched> all = new ArrayList<>();
        List<Future<Parts.Fetched>> asked = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        for (long id : ids) {
            asked.add(pool.submit(() -> {
                if (id == 0) return new Parts.Fetched(0, List.of());
                try {
                    return new Parts.Fetched(id, Parts.list(results(Rows.detailUrl(token, new JSONObject().put("shikimori_id", id)))));
                } catch (IOException | JSONException e) {
                    return new Parts.Fetched(id, List.of());
                }
            }));
        }
        pool.shutdown();
        long end = System.currentTimeMillis() + 15000;
        for (Future<Parts.Fetched> f : asked) {
            try {
                all.add(f.get(Math.max(0, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS));
            } catch (InterruptedException | ExecutionException | TimeoutException e) {
                if (e instanceof ExecutionException && e.getCause() instanceof Problem) throw (Problem) e.getCause(); // token refused: say so
                all.add(new Parts.Fetched(0, List.of()));
            }
        }
        return all;
    }

    private Payload payload(List<JSONObject> items, Parts.Merged m) {
        List<Own> own = ownOf(items);
        List<PartSeason> seasons = List.of();
        List<PartRow> rows = List.of();
        if (m != null) {
            List<PartSeason> s = new ArrayList<>();
            for (Parts.Season x : m.seasons()) s.add(new PartSeason(x.id(), x.single(), x.kodikKey()));
            List<PartRow> r = new ArrayList<>();
            for (JSONObject c : m.items()) {
                Map<Integer, List<String>> eps = new LinkedHashMap<>();
                JSONObject cs = c.optJSONObject("seasons");
                for (String k : Parts.sortedKeys(cs)) {
                    JSONObject se = cs.optJSONObject(k);
                    if (se == null) continue;
                    eps.put(Integer.parseInt(k), Parts.sortedKeys(se.optJSONObject("episodes")));
                }
                r.add(new PartRow(Parts.truthy(c, "shikimori_id") ? c.optString("shikimori_id") : "", eps));
            }
            seasons = s;
            rows = r;
        }
        return new Payload(items, own, seasons, rows);
    }

    // The list as Kodik's watch_info: every season's episodes, each with its shikimori entry's src.
    private static List<Own> ownOf(List<JSONObject> items) {
        List<Own> out = new ArrayList<>();
        for (String sid : Rows.seasonIds(items)) {
            if (!sid.matches("\\d+")) continue;
            int s = Integer.parseInt(sid);
            TreeSet<Integer> eps = new TreeSet<>();
            String shiki = "";
            for (JSONObject c : items) {
                JSONObject cs = c.optJSONObject("seasons"), se = cs == null ? null : cs.optJSONObject(sid);
                JSONObject es = se == null ? null : se.optJSONObject("episodes");
                if (es == null) continue;
                if (shiki.isEmpty() && c.has("shikimori_id") && !c.isNull("shikimori_id")) shiki = c.optString("shikimori_id");
                for (Iterator<String> it = es.keys(); it.hasNext(); ) {
                    String k = it.next();
                    if (k.matches("\\d+")) eps.add(Integer.parseInt(k));
                }
            }
            String src = shiki.isEmpty() ? "" : "shiki:" + shiki;
            if (eps.isEmpty()) {
                out.add(new Own(s, "0", src, "", false));
                continue;
            }
            for (int e : eps) out.add(new Own(s, String.valueOf(e), src, "", true));
        }
        return out;
    }

    private List<Item> rowsOf(Payload payload, Title title) {
        // episode 0 (an OVA kept there): Kodik's season is the one the season's episode 1 is placed in
        int first = title.episode == 0 && title.season > 0 ? 1 : title.episode;
        Plugin.WatchOrder wo = title.watchOrder();
        boolean single = wo != null && wo.shikimori() != 0 && wo.part() >= 0;
        int[] at = single ? new int[] {title.season, first}
            : title.place(title.season, first, payload.own, "Kodik", payload.seasons, payload.rows);
        if (at == null) return new ArrayList<Item>();
        List<Item> rows = first != title.episode ? Rows.zero(payload.items, at[0], title.showName)
            : Rows.rows(payload.items, at[0], at[1], title.showName);
        for (Item row : rows) shiki.put(row.url(), Rows.shikimoriOf(payload.items, row.url()));
        return rows;
    }

    private Rows.Pick search(String token, String url, int kp, String imdb, List<String> originals, String title, int year)
        throws IOException, JSONException, Problem {
        if (url.isEmpty()) return new Rows.Pick(null, List.of());
        return Rows.pick(results(url), imdb, kp, originals, title, year);
    }

    // A search's "results"; 401/403 drops the cached token (once per run) and says so. Never logs or throws the url (it holds the token).
    private JSONArray results(String url) throws IOException, JSONException, Problem {
        Reply a;
        try {
            a = fetch(url, HEADERS, null, 15);
        } catch (IOException e) {
            throw new IOException("down");
        }
        if (a.code() == 401 || a.code() == 403) {
            badKey("kodik");
            throw new Problem(refused(a.code()));
        }
        if (a.code() >= 400) throw new IOException("HTTP " + a.code());
        JSONArray r = new JSONObject(a.body()).optJSONArray("results");
        return r == null ? new JSONArray() : r;
    }

    // The built-in's Lang.f("Kodik refused its token (HTTP {code})") in the user's language: the app translates whole texts only.
    private static String refused(int code) {
        switch (lang()) {
            case "ru":
                return "Kodik отклонил токен (HTTP " + code + ")";
            case "uk":
                return "Kodik відхилив токен (HTTP " + code + ")";
            case "be":
                return "Kodik адхіліў токен (HTTP " + code + ")";
            default:
                return "Kodik refused its token (HTTP " + code + ")";
        }
    }

    // getStream(): the player page, its script's links path, then the links; the best one.
    @Override
    public Stream open(Item item) throws Exception {
        String link = item.url() == null ? "" : item.url();
        String url = Rows.https(link), origin = Rows.origin(link);
        if (!Rows.trusted(url)) throw new Problem(Rows.NO_LINK);
        try {
            String html = pageAsk(url, null, null, null).body();
            Rows.Page page = Rows.page(html);
            if (page == null) throw new Problem(Rows.NO_LINK);
            String player = origin + page.playerPath();
            if (!Rows.trusted(player)) throw new Problem(Rows.NO_LINK);
            if (!player.equals(lastPlayer)) {
                String path = Rows.linksPath(pageAsk(player, null, null, null).body());
                if (path == null) throw new Problem(Rows.NO_LINK);
                if (!Rows.trusted(origin + path)) throw new Problem(Rows.NO_LINK);
                lastInfo = origin + path;
                lastPlayer = player;
            }
            Reply a = pageAsk(lastInfo, origin, url, page.post());
            if (a.code() >= 400) throw new Problem(Rows.NO_LINK);
            List<Track> qs = new ArrayList<>(Rows.qualities(new JSONObject(a.body()).optJSONObject("links")));
            if (qs.isEmpty()) throw new Problem(Rows.NO_LINK);
            String sh = shiki.get(link);
            return new Stream(qs.get(0).url(), Map.of(), qs, List.of(), "", "", "", "",
                new Anime(sh == null ? "" : sh, "", item.voice() == null ? "" : item.voice(), 0));
        } catch (IOException | JSONException e) {
            throw new Problem(Rows.NO_LINK);
        }
    }

    private static Reply pageAsk(String url, String origin, String referer, String post) throws IOException {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", UA);
        if (origin != null) { // what the plugin's requests to the player carry
            h.put("Origin", origin);
            h.put("Referer", referer);
        }
        try {
            return fetch(url, h, post, 15);
        } catch (IOException e) {
            throw new IOException("down");
        }
    }
}
