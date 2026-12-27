package lampax.narutobased;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONObject;

/** The parsing of Naruto Based, moved here with it from the app. */
public final class NarutoBasedTest {
    private NarutoBasedTest() {}

    // The shapes the plugin's code reads (/api/series/<slug>, /api/catalog, /api/player/based); values are made up.
    private static final String SERIES = """
        {"ok":true,"data":{"series":{"slug":"jjk","titleRussian":"Магическая битва","titleEnglish":"Jujutsu Kaisen","seasons":[
           {"slug":"s1","aliases":["s1b"],"year":2020},{"slug":"s2","year":2023},{"slug":"s3"}]},
         "episodes":[
           {"slug":"e1","seasonSlug":"s1","episodeNumber":1,"malId":"40748","mirrors":[
             {"sourceCode":4,"token":"t4","language":"sub"},{"sourceCode":"14","token":"t14","language":"dub"},
             {"sourceCode":4,"token":"t4","language":"sub"},{"sourceCode":99,"token":"x","language":"sub"}]},
           {"slug":"e1","seasonSlug":"s1","episodeNumber":9,"mirrors":[]},
           {"slug":"e2","seasonSlug":"s1b","episodeNumber":2,"mirrors":[{"sourceCode":"5","token":"t5","language":"sub"}]},
           {"slug":"e3","seasonSlug":"s2","episodeNumber":1,"malId":"51009","mirrors":[{"sourceCode":"4","token":"***","language":"sub"},{"sourceCode":"26","token":"t26","language":"sub"}]},
           {"slug":"e4","seasonSlug":"s3","episodeNumber":1,"mirrors":[{"sourceCode":"4","token":"***","language":"sub"}]}]}}""";

    private static List<Plugin.Item> items(List<Rows.Out> out) {
        List<Plugin.Item> list = new ArrayList<>();
        for (Rows.Out o : out) list.add(o.item());
        return list;
    }

    private static void testUrls() {
        assert Rows.catalogUrl(Rows.SITE, "Магическая битва").equals("https://anime.home.kopenkin.tech/api/catalog?page=1&q=%D0%9C%D0%B0%D0%B3%D0%B8%D1%87%D0%B5%D1%81%D0%BA%D0%B0%D1%8F%20%D0%B1%D0%B8%D1%82%D0%B2%D0%B0");
        assert Rows.seriesUrl(Rows.SITE, "a b/c").equals("https://anime.home.kopenkin.tech/api/series/a%20b%2Fc");
        assert Rows.proxied(Rows.JINA, "https://x/y?a=1").equals("https://r.jina.ai/https%3A%2F%2Fx%2Fy%3Fa%3D1");
        assert Rows.payload(new JSONObject("{\"ok\":false,\"data\":{}}")) == null;
        assert Rows.payload(new JSONObject("{\"series\":[]}")).has("series") && Rows.payload(new JSONObject("{\"data\":{\"a\":1}}")).has("a");
        try {
            assert Rows.jsonText("Markdown: {\"a\":2} end").getInt("a") == 2;
            boolean threw = false;
            try {
                Rows.jsonText("no json");
            } catch (org.json.JSONException e) {
                threw = true;
            }
            assert threw;
        } catch (org.json.JSONException e) {
            throw new AssertionError(e);
        }
    }

    private static void testSeasonsAndRows() {
        JSONObject p = Rows.series(new JSONObject(SERIES));
        // s3 has only a starred token: not a playable season; the second "e1" slug is a duplicate and dropped
        assert p != null && Rows.seasons(p).size() == 2;
        List<Plugin.Item> r = items(Rows.rows(Rows.SITE, p, 1, 1, "JJK"));
        assert r.size() == 2 && r.get(0).voice().equals("Subtitles") && r.get(1).voice().equals("Dub") : r;
        assert r.get(0).url().equals("https://anime.home.kopenkin.tech/api/lampa/play/e1?language=sub") && r.get(0).quality().equals("auto");
        // the same source pair once, only the language's own mirrors, the anime id and number of the episode
        List<Rows.Out> out = Rows.rows(Rows.SITE, p, 1, 1, "JJK");
        assert out.get(0).based().equals("https://anime.home.kopenkin.tech/api/player/based?source=4%3At4&malId=40748&episode=1") : out.get(0).based();
        assert out.get(1).based().endsWith("source=14%3At14&malId=40748&episode=1") && Rows.malId(out.get(0).based()).equals("40748");
        // season 1 episode 2 sits in the season by an alias, has only "sub"; season 0 / episode 0: the first ones
        out = Rows.rows(Rows.SITE, p, 1, 2, "JJK");
        assert out.size() == 1 && out.get(0).based().endsWith("source=5%3At5");
        assert Rows.rows(Rows.SITE, p, 0, 0, "JJK").size() == 2;
        out = Rows.rows(Rows.SITE, p, 2, 1, "JJK");
        assert out.get(0).item().url().endsWith("/e3?language=sub") && Rows.rows(Rows.SITE, p, 3, 1, "JJK").isEmpty();
        assert Rows.rows(Rows.SITE, p, 1, 5, "JJK").isEmpty();
        assert Rows.series(new JSONObject("{\"series\":{},\"episodes\":[]}")) == null;
        // the watch's own list: every episode of every playable season, its MAL entry and number
        List<Plugin.Own> own = Rows.own(Rows.SITE, p);
        assert own.size() == 3 : own.size(); // s1 (e1 and its alias e2), s2 e3; s3 is not a playable season
        assert own.get(0).season() == 1 && own.get(0).number().equals("1") && own.get(0).entry().equals("40748") && own.get(0).src().equals("shiki:40748") && own.get(0).listed();
        boolean found = false;
        for (Plugin.Own o : own) if (o.number().equals("2")) found = o.season() == 1 && o.entry().isEmpty() && o.src().equals("naruto-based:e2") && o.listed();
        assert found : own;
    }

    // Mushoku Tensei as the site has it: a season per MAL entry, a special between them.
    private static final int[][] MUSHOKU = {{39535, 11}, {45576, 12}, {55818, 1}, {51179, 12}, {55888, 12}, {59193, 14}};

    private static JSONObject mushoku() {
        JSONArray seasons = new JSONArray(), eps = new JSONArray();
        for (int[] s : MUSHOKU) {
            seasons.put(new JSONObject().put("slug", "m" + s[0]));
            for (int e = s[1]; e > 0; e--) eps.put(new JSONObject().put("slug", s[0] + "-" + e).put("seasonSlug", "m" + s[0]).put("episodeNumber", e)
                .put("malId", s[0]).put("mirrors", new JSONArray("[{\"sourceCode\":26,\"token\":\"t\",\"language\":\"dub\"}]")));
        }
        return new JSONObject().put("series", new JSONObject().put("seasons", seasons)).put("episodes", eps);
    }

    private static void testEpisodePlacedByOwnList() {
        JSONObject p = mushoku();
        List<Plugin.Own> own = Rows.own(Rows.SITE, p);
        assert own.size() == 62 : own.size();
        assert own.get(0).season() == 1 && own.get(0).number().equals("11") && own.get(0).entry().equals("39535");
        assert own.get(11).season() == 2 && own.get(11).number().equals("12") && own.get(11).entry().equals("45576");
        // the skip marks are asked by the entry's own number
        List<Rows.Out> r = Rows.rows(Rows.SITE, p, 2, 1, "x");
        String based = r.get(0).based();
        assert Rows.malId(based).equals("45576") && Rows.malEpisode(based) == 1 && Rows.malEpisode("") == 0;
    }

    // The catalog's substring hits for a short alternative title are not the card's: only a name of the card's counts
    private static void testNamed() {
        JSONArray found = new JSONArray("[{\"slug\":\"orphen\",\"titleEnglish\":\"Sorcerous Stabber Orphen\"},"
            + "{\"slug\":\"jjk\",\"titleRussian\":\"Магическая Битва\",\"titleRomaji\":\"Jujutsu Kaisen\"},{\"slug\":\"e\",\"showTitle\":\"Jujutsu  kaisen!\"}]");
        assert Rows.named(found, List.of("Breaking Bad", "BB", "Во все тяжкие")).length() == 0;
        JSONArray jjk = Rows.named(found, java.util.Arrays.asList("магическая битва", null, ""));
        assert jjk.length() == 1 && jjk.getJSONObject(0).getString("slug").equals("jjk");
        assert Rows.named(found, List.of("Jujutsu Kaisen")).length() == 2; // the series and an episode of it
        assert Rows.named(null, List.of("x")).length() == 0;
    }

    private static void testCandidates() {
        JSONArray series = new JSONArray("[{\"slug\":\"jjk\",\"titleRussian\":\"Магическая битва\",\"titleRomaji\":\"Jujutsu Kaisen\","
            + "\"seasons\":[{\"year\":\"2020\",\"episodesWithPayload\":24},{\"year\":2023,\"episodesWithPayload\":\"23\"}]}]");
        Plugin.Choice c = Rows.seriesCandidates(series, "x").get(0);
        assert c.id().equals("jjk") && c.title().equals("Магическая битва") && c.year().equals("2023") && c.seasons() == 2 && c.episodes() == 47 : c;
        JSONArray eps = new JSONArray("[{\"slug\":\"a\",\"showTitleRussian\":\"Шоу\",\"episodeNumber\":3,\"title\":\"Имя\",\"releasedAt\":\"2021-06-15T12:00:00Z\"},{\"slug\":\"a\"}]");
        List<Plugin.Choice> e = Rows.episodeCandidates(eps, "x", "Episode");
        // one a slug; the key is empty so the choice is never kept; data is the episode's handle
        assert e.size() == 1 && e.get(0).title().equals("Шоу · Episode 3 — Имя") && e.get(0).key() != null && e.get(0).key().isEmpty()
            && "ep:a".equals(e.get(0).data()) && e.get(0).seasons() == 1 && e.get(0).episodes() == 1 && e.get(0).year().length() == 4 : e;
    }

    private static void testQualities() {
        JSONObject p = new JSONObject("""
            {"ok":true,"data":{"sources":[
              {"quality":"720p","src":"//a/720.mp4","provider":"Mail.ru"},{"quality":"1080p","src":"/p/1080","provider":"dzen"},
              {"quality":"720p","src":"https://b/720.mp4","provider":"VK"},{"quality":"","src":"https://c/auto.mp4"},{"src":""}]}}""");
        JSONObject d = Rows.payload(p);
        Map<String, String> map = Rows.qualityMap(d, Rows.SITE);
        // best quality first, the preferred provider (vk before mail) takes a label; a relative link hangs off the site
        assert map.keySet().toString().equals("[1080p, 720p, auto]") && map.get("720p").equals("https://b/720.mp4") : map;
        assert map.get("1080p").equals("https://anime.home.kopenkin.tech/p/1080") && Rows.best(map).equals(map.get("1080p"));
        // the options: provider order (dzen, vk, mail, none), a label once
        List<Plugin.Track> opts = Rows.options(d, Rows.SITE);
        assert opts.size() == 3 && opts.get(0).label().equals("1080p") && opts.get(1).label().equals("720p") && opts.get(2).label().equals("auto") : opts;
        assert opts.get(1).url().equals("https://b/720.mp4");
        // a lone src answer
        JSONObject one = new JSONObject("{\"src\":\"//x/y.mp4\",\"quality\":\"480p\",\"provider\":\"vk\"}");
        assert Rows.qualityMap(one, Rows.SITE).get("480p").equals("https://x/y.mp4") && Rows.options(one, Rows.SITE).size() == 1;
        assert Rows.best(Rows.qualityMap(new JSONObject("{}"), Rows.SITE)).isEmpty();
        // the best height for "Where to watch": 1080 here, 0 when only "auto" or nothing is listed
        assert Rows.height(map) == 1080 && Rows.height(Map.of("auto", "x")) == 0 && Rows.height(Map.of()) == 0;
        // within one provider the best quality comes first (the built-in's order; an ascending sort broke it)
        JSONObject one3 = new JSONObject("{\"ok\":true,\"data\":{\"sources\":[{\"quality\":\"360p\",\"src\":\"//a/360\",\"provider\":\"Allvideo\"},"
            + "{\"quality\":\"1080p\",\"src\":\"//a/1080\",\"provider\":\"Allvideo\"},{\"quality\":\"720p\",\"src\":\"//a/720\",\"provider\":\"Allvideo\"}]}}");
        List<Plugin.Track> best3 = Rows.options(Rows.payload(one3), Rows.SITE);
        assert best3.size() == 3 && best3.get(0).label().equals("1080p") && best3.get(1).label().equals("720p") && best3.get(2).label().equals("360p") : best3;
    }

    public static void main(String[] args) {
        testUrls();
        testSeasonsAndRows();
        testEpisodePlacedByOwnList();
        testNamed();
        testCandidates();
        testQualities();
        System.out.println("NarutoBasedTest passed");
    }
}
