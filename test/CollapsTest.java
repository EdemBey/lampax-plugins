package lampax.collaps;

import java.util.List;
import local.lampanative.Plugin;
import org.json.JSONObject;

/** The parsing of Collaps, moved here with it from the app. */
public final class CollapsTest {
    private CollapsTest() {}

    // Shaped as the embed page's makePlayer call (the fields filtred() reads); the page has newlines inside.
    private static final String SERIES = "<script>\nmakePlayer({\"title\":\"Show\",\"playlist\":{\"seasons\":[\n"
        + "{\"season\":2,\"episodes\":[{\"episode\":\"1\",\"title\":\"S2E1\",\"hls\":\"//v.example/s2e1.m3u8\"}]},\n"
        + "{\"season\":1,\"episodes\":[{\"episode\":\"1\",\"title\":\"One\",\"hls\":\"https://v.example/1.m3u8\",\"dash\":\"https://v.example/1.mpd\","
        + "\"cc\":[{\"name\":\"Русский\",\"url\":\"//v.example/ru.vtt\"}],"
        + "\"audio\":{\"names\":[\"Eng\",\"delete\",\"Дубляж\",\"Дубляж\"],\"order\":[2,0,1]}},\n"
        + "{\"episode\":\"2\",\"title\":\"Two\",\"hls\":\"https://v.example/2.m3u8\",\"dasha\":\"https://v.example/2a.mpd\",\"dash\":\"https://v.example/2.mpd\"},\n"
        + "{\"episode\":\"3\",\"title\":\"No link\"}]}]}});</script>";
    private static final String FILM = "makePlayer({\"title\":\"Movie\",\"qualityByWidth\":{\"1920\":1080,\"1280\":720,\"640\":360},"
        + "\"source\":{\"hls\":\"https://v.example/f.m3u8\",\"dash\":\"https://v.example/f.mpd\"}});";

    private static void testUrlsAndHeaders() {
        assert Rows.url("kp/61237", false, false).equals("https://api.nextembed.ws/embed/kp/61237");
        assert Rows.url("imdb/tt1", true, false).equals("https://api.kinogram.best/embed/imdb/tt1");
        assert Rows.HEADERS.get("Origin").equals("https://api.nextembed.ws") && Rows.HEADERS.get("Referer").equals("https://api.nextembed.ws/");
    }

    private static void testUnavailable() {
        assert Rows.unavailable(404, "{}") && Rows.unavailable(404, "<p>видео недоступно</p>");
        assert !Rows.unavailable(404, "<p>other</p>") && !Rows.unavailable(500, "{}");
    }

    private static void testSeasonsSortedAndEpisodeAsked() {
        JSONObject j = Rows.player(SERIES);
        // season 0: the first season (sorted: season 1), its first episode; the stream link gets &vp
        List<Plugin.Item> r = Rows.items(j, 0, 0, false, false);
        assert r.size() == 2 && r.get(0).title().equals("One") && r.get(0).url().equals("https://v.example/1.m3u8&vp") : r;
        assert r.get(0).quality().equals("360p ~ 720p");
        assert Rows.items(j, 1, 2, false, false).get(0).url().equals("https://v.example/2.m3u8&vp");
        // a "//host" link gets https; the episode with no link is left out
        assert Rows.items(j, 2, 1, false, false).get(0).url().equals("https://v.example/s2e1.m3u8&vp");
        assert Rows.items(j, 1, 3, false, false).isEmpty() && Rows.items(j, 3, 1, false, false).isEmpty();
    }

    private static void testDashPrefersDashaThenDash() {
        JSONObject j = Rows.player(SERIES);
        assert Rows.items(j, 1, 2, true, false).get(0).url().equals("https://v.example/2a.mpd&vp");
        List<Plugin.Item> one = Rows.items(j, 1, 1, true, false);
        assert one.get(0).url().equals("https://v.example/1.mpd&vp") && one.get(0).quality().equals("360p ~ 1080p");
        // no dash: the HLS link
        assert Rows.items(j, 2, 1, true, false).get(0).url().equals("https://v.example/s2e1.m3u8&vp");
    }

    private static void testSubtitlesOfTheRow() {
        JSONObject j = Rows.player(SERIES);
        List<Plugin.Track> s = Rows.subtitles(j, "https://v.example/1.m3u8&vp", false, false);
        assert s.size() == 1 && s.get(0).label().equals("Русский") && s.get(0).url().equals("https://v.example/ru.vtt") : s;
        assert Rows.subtitles(j, "https://v.example/2.m3u8&vp", false, false).isEmpty();
    }

    private static void testFilmQualityByWidth() {
        JSONObject j = Rows.player(FILM);
        List<Plugin.Item> r = Rows.items(j, 0, 0, false, false);
        // without DASH the widths above 720 count for nothing
        assert r.size() == 1 && r.get(0).title().equals("Movie") && r.get(0).quality().equals("720p") && r.get(0).url().equals("https://v.example/f.m3u8&vp");
        List<Plugin.Item> d = Rows.items(j, 0, 0, true, false);
        assert d.get(0).quality().equals("1080p") && d.get(0).url().equals("https://v.example/f.mpd&vp");
        assert Rows.items(Rows.player("makePlayer({\"source\":{\"hls\":\"x\"}});"), 0, 0, false, false).get(0).title().isEmpty(); // the app gives the film's
    }

    // The live page's shape (2026-12-02): a function and an expression inside p2p
    private static void testLivePageP2p() {
        JSONObject j = Rows.player("<script>makePlayer({ blocked: false , title: \"T\", source: { hls: \"https://v.example/f.m3u8\" },\n"
                + " qualityByWidth: {\"864\":480}, p2p: { geo: [\"DK\"], tracker: function () { if (a) b = false; return 1 },\n longDownload: 300 * 1000 } }\n);</script>");
        assert j != null && j.optString("title").equals("T") && !j.has("p2p");
        assert Rows.items(j, 0, 0, false, false).size() == 1;
    }

    private static void testNothing() {
        assert Rows.player("<html>no player</html>") == null && Rows.player("") == null;
        assert Rows.items(null, 1, 1, false, false).isEmpty();
    }

    // Deviation from online_mod.js (the owner's call, 2026-12-10): audio.names by audio.order (none: 1000), "delete" dropped,
    // a name twice once; each is a voice row whose audio entry carries the raw names and its index in them.
    private static void testAudioNamesAreVoices() {
        JSONObject j = Rows.player(SERIES);
        List<Plugin.Item> r = Rows.items(j, 1, 1, false, false);
        assert r.size() == 2 && r.get(0).voice().equals("Дубляж") && r.get(1).voice().equals("Eng") : r;
        assert r.get(0).audio().equals(new Plugin.Audio(List.of("Eng", "delete", "Дубляж", "Дубляж"), 2)) : r.get(0).audio();
        assert r.get(1).audio().pick() == 0 && r.get(0).url().equals(r.get(1).url());
        assert Rows.items(j, 1, 2, false, false).size() == 1 && Rows.items(j, 1, 2, false, false).get(0).voice().isEmpty();
        assert Rows.items(Rows.player(FILM), 0, 0, false, false).get(0).audio() == null;
    }

    private static void testHttp() {
        assert Rows.url("kp/1", false, true).equals("http://api.nextembed.ws/embed/kp/1");
        assert Rows.items(Rows.player(FILM), 0, 0, false, true).get(0).url().equals("http://v.example/f.m3u8&vp");
    }

    public static void main(String[] args) {
        testUrlsAndHeaders();
        testUnavailable();
        testSeasonsSortedAndEpisodeAsked();
        testDashPrefersDashaThenDash();
        testSubtitlesOfTheRow();
        testFilmQualityByWidth();
        testLivePageP2p();
        testNothing();
        testAudioNamesAreVoices();
        testHttp();
        System.out.println("CollapsTest passed");
    }
}
