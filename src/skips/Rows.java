package lampax.skips;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import local.lampanative.SkipPlugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * online_mod.js animeSkip.prepare, in Java: the marks of one item as an X-DDD-Segments entry, {"aniskip":[…],"url":…,"segments":[…]}.
 * DDD fetches {aniskip}/{url} itself and matches AniSkip by the video's length, so only the YummyAnime timings of the Kodik upload
 * ({segments}) are read here. A port of the app's OnlineSkips (anime, lookup, series, kodikTimings), the same text for the same item.
 */
final class Rows {
    private Rows() {}

    static final String ANISKIP = "https://api.aniskip.com/v2/skip-times/", THEINTRODB = "https://api.theintrodb.org/v4/media",
        INTRODB = "https://api.introdb.app/segments";
    // prepare: setTimeout(finish, 4000); a little less, for the app's own 4 s on this plugin not to cut off what is known by then
    static final long WAIT = 3500;

    /** What reads a path of YummyAnime's API ("/anime?limit=1&…"). */
    interface Yani {
        String get(String path) throws IOException;
    }

    /** The entry, "" when there are none. ask.anime() is the app's own decision (isAnime, l.1743: an id, or animation from ja/zh/ko). */
    static String skips(SkipPlugin.Ask a, Yani yani) throws JSONException {
        if (a.episode() <= 0) return ""; // skipOf: no episode, no anime_skip (a film)
        if (a.anime()) return anime(a, a.animeEpisode() > 0 ? a.animeEpisode() : a.episode(), yani);
        return series(a);
    }

    // isAnime true: {aniskip} for a MAL id, plus {segments} of the Kodik upload; no id and no yani entry gets nothing (l.1855-1859).
    private static String anime(SkipPlugin.Ask a, int episode, Yani yani) throws JSONException {
        String mal = a.mal();
        int ep = episode;
        List<String> segments = List.of();
        if (mal.isEmpty() || !a.voice().isEmpty()) {
            try { // prepare: only a missing MAL id or Kodik's own timings need a YummyAnime lookup
                FutureTask<Found> task = new FutureTask<>(() -> lookup(a, episode, yani));
                Thread t = new Thread(task);
                t.setDaemon(true);
                t.start(); // not CompletableFuture: Android 6 has none
                Found got = task.get(WAIT, TimeUnit.MILLISECONDS);
                if (mal.isEmpty()) {
                    mal = got.mal();
                    ep = got.episode(); // the season rule may renumber the episode; a named id keeps its own
                }
                segments = got.segments() == null ? List.of() : List.of(got.segments());
            } catch (Exception e) {
                // the time passed or yani failed: what is known goes
            }
        }
        return build(mal, ep, segments);
    }

    private record Found(String mal, String segments, int episode) {}

    // entry() (l.1760-1779) then its videos (l.1834-1895): the yani record by shikimori, mal, else Kinopoisk id; with only
    // the Kinopoisk id and season > 1, the season's own entry (episode counts of the earlier TMDB seasons, else the n-th TV part).
    private static Found lookup(SkipPlugin.Ask a, int episode, Yani f) {
        Found none = new Found("", null, episode);
        try {
            String q = yaniQuery(a.shikimori(), a.mal(), a.kinopoisk());
            if (q.isEmpty()) return none;
            JSONArray list = new JSONObject(yani(f, "/anime?limit=1&" + q)).optJSONArray("response");
            JSONObject base = list == null ? null : list.optJSONObject(0);
            if (base == null) return none;
            int ep = episode;
            JSONObject remote = base.optJSONObject("remote_ids");
            int animeId = base.optInt("anime_id");
            int season = a.season();
            if (a.shikimori().isEmpty() && a.mal().isEmpty() && season > 1) {
                int before = 0;
                for (Map.Entry<Integer, Integer> s : a.seasons().entrySet()) if (s.getKey() > 0 && s.getKey() < season) before += s.getValue();
                JSONObject full = new JSONObject(yani(f, "/anime/" + base.optString("anime_url") + "?need_videos=false")).optJSONObject("response");
                if (full == null) return none;
                JSONObject eps = full.optJSONObject("episodes");
                int count = eps == null ? 0 : eps.optInt("count");
                // shortcut (as the plugin): one long entry vs one entry per season is guessed from episode counts
                if (before > 0 && count >= before + episode) ep = before + episode;
                else {
                    JSONArray order = full.optJSONArray("viewing_order");
                    JSONObject part = null;
                    int n = 0;
                    for (int i = 0; order != null && i < order.length(); i++) {
                        JSONObject v = order.optJSONObject(i);
                        JSONObject type = v == null ? null : v.optJSONObject("type");
                        if (type != null && "tv".equals(type.optString("alias")) && ++n == season) part = v;
                    }
                    if (part == null) return none;
                    animeId = part.optInt("anime_id");
                    remote = null; // parts found via viewing_order have no MAL id, so no AniSkip url
                }
            }
            String mal = remote == null ? "" : remote.optString("myanimelist_id", "");
            if (a.voice().isEmpty()) return new Found(mal, null, ep);
            JSONArray videos = new JSONObject(yani(f, "/anime/" + animeId + "/videos")).optJSONArray("response");
            JSONArray seg = kodikTimings(videos, ep, a.voice());
            return new Found(mal, seg.length() == 0 ? null : seg.toString(), ep);
        } catch (Exception e) {
            return none;
        }
    }

    // animeSkip.get's cache (l.1719-1741): one request per path, a failure remembered too, for the life of the plugin (the plugin's cache has no expiry or bound).
    private static final Map<String, String> ANSWERS = new ConcurrentHashMap<>();

    static void forget() { // tests swap the fetch
        ANSWERS.clear();
    }

    private static String yani(Yani f, String path) throws IOException {
        String got = ANSWERS.get(path);
        if (got == null) {
            try {
                got = f.get(path);
            } catch (Exception e) {
                got = "";
            }
            ANSWERS.put(path, got == null ? "" : got);
        }
        if (got == null || got.isEmpty()) throw new IOException("yani " + path.replaceAll("\\?.*", ""));
        return got;
    }

    // entry's query (l.1763): shikimori_ids, else mal_ids, else kp_ids; "" none.
    static String yaniQuery(String shikimori, String mal, int kp) {
        return !shikimori.isEmpty() ? "shikimori_ids=" + shikimori : !mal.isEmpty() ? "mal_ids=" + mal : kp > 0 ? "kp_ids=" + kp : "";
    }

    // Regular TV: TheIntroDB, then IntroDB by IMDb id ({url}); TMDB TV cards only, no specials (seriesUrls, l.1824-1831).
    private static String series(SkipPlugin.Ask a) throws JSONException {
        if (!"tv".equals(a.type()) || a.tmdb() <= 0 || a.season() == 0) return "";
        String tail = "&season=" + a.season() + "&episode=" + a.episode();
        List<String> urls = new ArrayList<>();
        urls.add(THEINTRODB + "?tmdb_id=" + a.tmdb() + tail);
        if (a.imdb().matches("tt\\d+")) urls.add(INTRODB + "?imdb_id=" + a.imdb() + tail);
        return new JSONObject().put("url", urls.size() > 1 ? new JSONArray(urls) : urls.get(0)).toString();
    }

    // aniskipUrls: the episode alone, episodeLength=0 for DDD to fill. Not its neighbours: episodes of one show are often equally
    // long, so the next one's opening passed DDD's length match and showed as a second opening (Devils' Crest S1E9).
    static List<String> aniskipUrls(String mal, int episode) {
        return List.of(ANISKIP + mal + "/" + episode + "?types[]=op&types[]=ed&types[]=mixed-op&types[]=mixed-ed&types[]=recap&episodeLength=0");
    }

    private static String build(String mal, int episode, List<String> segmentsJson) throws JSONException {
        JSONObject o = new JSONObject();
        if (!mal.isEmpty()) o.put("aniskip", new JSONArray(aniskipUrls(mal, episode)));
        if (!segmentsJson.isEmpty()) o.put("segments", new JSONArray(segmentsJson.get(0)));
        return o.length() == 0 ? "" : o.toString();
    }

    private static String norm(String name) {
        return String.valueOf(name == null ? "" : name).toLowerCase(Locale.ROOT).replaceAll("^(озвучка|субтитры|subtitles|voice)\\s+", "").replaceAll("[^a-zа-яё0-9]", "");
    }

    // kodikTimings (l.1786-1811): the Kodik upload of this episode with the voice picked: exact name first, then one name
    // inside the other; its opening/ending as {type,startTime,endTime}. videos: yani /anime/{id}/videos "response".
    static JSONArray kodikTimings(JSONArray videos, int episode, String voice) throws JSONException {
        JSONArray out = new JSONArray();
        String want = norm(voice);
        if (want.length() < 3 || videos == null) return out;
        List<JSONObject> kodik = new ArrayList<>();
        for (int i = 0; i < videos.length(); i++) {
            JSONObject v = videos.optJSONObject(i);
            JSONObject d = v == null ? null : v.optJSONObject("data");
            if (d != null && String.valueOf(v.opt("number")).equals(String.valueOf(episode))
                && d.optString("player").toLowerCase(Locale.ROOT).contains("kodik") && norm(d.optString("dubbing")).length() >= 3) kodik.add(v);
        }
        JSONObject upload = null;
        for (JSONObject v : kodik) if (upload == null && norm(v.getJSONObject("data").optString("dubbing")).equals(want)) upload = v;
        for (JSONObject v : kodik) {
            String have = norm(v.getJSONObject("data").optString("dubbing"));
            if (upload == null && (have.contains(want) || want.contains(have))) upload = v;
        }
        JSONObject skips = upload == null ? null : upload.optJSONObject("skips");
        for (String[] k : new String[][] {{"op", "opening"}, {"ed", "ending"}}) {
            JSONObject t = skips == null ? null : skips.optJSONObject(k[1]);
            double start = t == null ? -1 : t.optDouble("time", Double.NaN), length = t == null ? 0 : t.optDouble("length", Double.NaN);
            if (t != null && start >= 0 && length > 0) out.put(new JSONObject().put("type", k[0]).put("startTime", start).put("endTime", start + length));
        }
        return out;
    }
}
