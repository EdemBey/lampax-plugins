package lampax.skips;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import local.lampanative.SkipPlugin;
import org.json.JSONArray;
import org.json.JSONObject;

public class SkipsTest {
    static final String AL = "?types[]=op&types[]=ed&types[]=mixed-op&types[]=mixed-ed&types[]=recap&episodeLength=0", ASK = "https://api.aniskip.com/v2/skip-times/";
    static final String BASE = "{\"response\":[{\"anime_id\":77,\"anime_url\":\"slug\",\"remote_ids\":{\"myanimelist_id\":\"555\"}}]}";
    static final List<String> seen = new ArrayList<>();

    // type, tmdb, imdb, season, episode, anime, shikimori, mal, voice, animeEpisode, kinopoisk, seasons
    static SkipPlugin.Ask ask(String type, int tmdb, String imdb, int season, int episode, boolean anime, String shikimori, String mal, String voice, int kp, Map<Integer, Integer> seasons) {
        return new SkipPlugin.Ask(type, tmdb, imdb, season, episode, anime, shikimori, mal, voice, 0, kp, seasons);
    }

    static String lit(String text) throws Exception {
        return new JSONObject(text).toString(); // as both write it
    }

    public static void main(String[] args) throws Exception {
        Rows.Yani none = path -> { throw new IOException("no yani"); };
        // The texts below are written out the same in the app's OnlineSkipsTest.testWrittenOutAnswers: this plugin and the app's own code
        // must give the same text for the same item.
        assert Rows.skips(ask("tv", 5, "tt123", 2, 3, false, "", "", "", 0, Map.of()), none).equals(lit("{\"url\":[\"https://api.theintrodb.org/v4/media?tmdb_id=5&season=2&episode=3\","
            + "\"https://api.introdb.app/segments?imdb_id=tt123&season=2&episode=3\"]}"));
        assert Rows.skips(ask("tv", 5, "", 1, 1, false, "", "", "", 0, Map.of()), none).equals(lit("{\"url\":\"https://api.theintrodb.org/v4/media?tmdb_id=5&season=1&episode=1\"}"));
        assert Rows.skips(ask("tv", 5, "", 1, 4, true, "", "123", "", 0, Map.of()), none).equals(lit("{\"aniskip\":[\"" + ASK + "123/4" + AL + "\"]}"));
        // a row that names its own episode in the anime entry (Naruto Based: S1E12 is the second entry's first)
        assert Rows.skips(new SkipPlugin.Ask("tv", 5, "", 1, 12, true, "", "123", "", 1, 0, Map.of()), none).equals(lit("{\"aniskip\":[\"" + ASK + "123/1" + AL + "\"]}"));
        // none: a film, a special, not a TMDB id, nothing the app can use
        assert Rows.skips(ask("movie", 5, "tt1", 0, 0, false, "", "", "", 0, Map.of()), none).isEmpty();
        assert Rows.skips(ask("tv", 5, "tt1", 0, 1, false, "", "", "", 0, Map.of()), none).isEmpty() : "special";
        assert Rows.skips(ask("tv", 0, "tt1", 1, 1, false, "", "", "", 0, Map.of()), none).isEmpty() : "not a tmdb id";
        assert Rows.skips(ask("movie", 5, "tt1", 1, 1, false, "", "", "", 0, Map.of()), none).isEmpty() : "not a TV card";
        assert Rows.skips(ask("", 0, "", 1, 1, true, "", "", "", 0, Map.of()), none).isEmpty() : "anime without an id, and yani down";

        // the Kodik upload's timings, and the MAL id, from YummyAnime
        Rows.Yani yani = path -> {
            seen.add(path);
            return path.endsWith("/videos")
                ? "{\"response\":[{\"number\":1,\"data\":{\"player\":\"Kodik\",\"dubbing\":\"AniDUB\"},\"skips\":{\"opening\":{\"time\":1,\"length\":89}}}]}" : BASE;
        };
        Rows.forget();
        assert Rows.skips(ask("tv", 5, "", 1, 1, true, "9", "", "AniDUB", 0, Map.of()), yani).equals(lit("{\"aniskip\":[\"" + ASK + "555/1" + AL
            + "\"],\"segments\":[{\"type\":\"op\",\"startTime\":1,\"endTime\":90}]}"));
        assert seen.contains("/anime?limit=1&shikimori_ids=9") && seen.contains("/anime/77/videos") : seen;
        assert Rows.skips(ask("tv", 5, "", 1, 1, true, "9", "", "AniDUB", 0, Map.of()), none).equals(lit("{\"aniskip\":[\"" + ASK + "555/1" + AL
            + "\"],\"segments\":[{\"type\":\"op\",\"startTime\":1,\"endTime\":90}]}")) : "a path is asked once, and what failed is remembered too";
        Rows.forget();
        assert Rows.skips(ask("tv", 5, "", 1, 1, true, "9", "", "AniDUB", 0, Map.of()), none).isEmpty() : "yani down";
        Rows.forget();
        // a known MAL id and no voice need no YummyAnime
        seen.clear();
        assert Rows.skips(ask("tv", 5, "", 1, 2, true, "9", "123", "", 0, Map.of()), yani).contains("/123/2?") && seen.isEmpty();

        // the season rule: only the Kinopoisk id and season > 1
        Map<Integer, Integer> seasons = Map.of(0, 2, 1, 12, 2, 12);
        Rows.Yani one = path -> path.contains("need_videos=false") ? "{\"response\":{\"episodes\":{\"count\":24}}}" : BASE;
        Rows.forget();
        assert Rows.skips(ask("tv", 9, "", 2, 3, true, "", "", "", 4242, seasons), one).equals(lit("{\"aniskip\":[\"" + ASK + "555/15" + AL + "\"]}"));
        Rows.Yani parts = path -> path.contains("need_videos=false") ? "{\"response\":{\"episodes\":{\"count\":12},\"viewing_order\":[{\"anime_id\":1,\"type\":{\"alias\":\"tv\"}},"
            + "{\"anime_id\":8,\"type\":{\"alias\":\"movie\"}},{\"anime_id\":2,\"type\":{\"alias\":\"tv\"}}]}}" : BASE;
        Rows.forget();
        assert Rows.skips(ask("tv", 9, "", 2, 3, true, "", "", "", 4242, seasons), parts).isEmpty() : "the 2nd TV part has no MAL id, so no AniSkip url";
        Rows.forget();
        seen.clear();
        assert Rows.skips(ask("tv", 9, "", 1, 3, true, "", "", "", 4242, seasons), yani).contains("/555/3?") && !seen.toString().contains("need_videos") : seen;
        assert Rows.yaniQuery("1", "2", 5).equals("shikimori_ids=1") && Rows.yaniQuery("", "2", 5).equals("mal_ids=2") && Rows.yaniQuery("", "", 5).equals("kp_ids=5") && Rows.yaniQuery("", "", 0).isEmpty();

        // kodikTimings
        JSONArray v = new JSONArray("[{\"number\":\"2\",\"data\":{\"player\":\"Kodik\",\"dubbing\":\"AniDUB Online\"},\"skips\":{\"opening\":{\"time\":10,\"length\":90}}},"
            + "{\"number\":\"2\",\"data\":{\"player\":\"Kodik\",\"dubbing\":\"AniDUB\"},\"skips\":{\"opening\":{\"time\":5,\"length\":80},\"ending\":{\"time\":1300,\"length\":60}}},"
            + "{\"number\":\"3\",\"data\":{\"player\":\"Kodik\",\"dubbing\":\"AniDUB\"},\"skips\":{}}]");
        JSONArray out = Rows.kodikTimings(v, 2, "Озвучка AniDUB");
        assert out.length() == 2 && out.getJSONObject(0).getDouble("startTime") == 5 && out.getJSONObject(0).getDouble("endTime") == 85 : out;
        assert out.getJSONObject(1).getString("type").equals("ed") && out.getJSONObject(1).getDouble("endTime") == 1360;
        assert Rows.kodikTimings(v, 2, "ab").length() == 0 && Rows.kodikTimings(v, 3, "AniDUB").length() == 0;

        // the plugin itself: YummyAnime is for the app's own plugins, so another's gets none from it, and a series needs nothing
        Skips s = new Skips();
        Rows.forget();
        assert s.skips(ask("tv", 5, "", 1, 1, false, "", "", "", 0, Map.of())).contains("theintrodb");
        assert s.skips(ask("tv", 5, "", 1, 1, true, "9", "", "AniDUB", 0, Map.of())).isEmpty();
        System.out.println("SkipsTest passed");
    }
}
