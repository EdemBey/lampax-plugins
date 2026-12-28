package lampax.fanserials;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import local.lampanative.Plugin;
import org.json.JSONObject;

/** The parsing of FanSerials, moved here with it from the app. */
public final class FanSerialsTest {
    private FanSerialsTest() {}

    private static final String KEY = "xu0vKTL4wJBuU2j7"; // the plugin's fixed key (line 10883)

    // The inverse of the plugin's decode(): XOR with the key, url-safe base64 without padding.
    private static String encode(String url) {
        byte[] b = url.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < b.length; i++) b[i] = (byte) (b[i] ^ KEY.charAt(i % KEY.length()));
        return Base64.getEncoder().encodeToString(b).replace('+', '-').replace('/', '_').replace("=", "");
    }

    // Made up, in the shape the plugin reads: two seasons, a special, two voices, one episode with its own number.
    private static final String PAGE = """
        <html><script>
        window.playerData = {"voices":{"7":"LostFilm","9":"Кубик в кубе"},"playlist":{"current":{"startSeason":1},"serial":{"list":[
          [{"voices":[{"video_id":101,"voice_id":7},{"video_id":102,"voice_id":9}]},
           {"voices":[{"video_id":103,"voice_id":7}]},
           {"spec_ep":1,"voices":[{"video_id":104,"voice_id":7}]}],
          [{"num":5,"voices":[{"video_id":201,"voice_id":9},{"video_id":202,"voice_id":3}]}]]}}};
        </script></html>""";

    private static void testDecodeIsTheInverse() {
        String url = "https://cdn1.example.com/a/b/c.m3u8";
        assert Rows.decode(encode(url)).equals(url);
        // padding and the url-safe alphabet both ways
        assert Rows.decode(encode("https://x.y/??>>~~")).equals("https://x.y/??>>~~");
        // not a link once decoded, not base64, empty: none
        assert Rows.decode(encode("ftp://x")) == null;
        assert Rows.decode("!!!") == null && Rows.decode("") == null;
    }

    private static void testHostIsALink() {
        String h = Rows.host();
        assert h.startsWith("https://") && !h.endsWith("/") && !h.contains(" ") : "not a host";
        assert Rows.salt("a").length() == 10;
    }

    private static void testUrls() {
        assert Rows.pageUrl(915196, false).equals(Rows.embed(false) + "met/915196");
        assert Rows.videoUrl("101", false).equals(Rows.embed(false) + "videos.php?id=101");
        assert Rows.embed(false).startsWith("https://") && Rows.embed(false).endsWith("/");
    }

    private static void testRowsAVoiceEachOfTheAskedEpisode() {
        JSONObject data = Rows.playerData(PAGE);
        List<Plugin.Item> e1 = Rows.items(data, 1, 1, false);
        assert e1.size() == 2 && e1.get(0).voice().equals("LostFilm") && e1.get(0).url().endsWith("?id=101") : e1;
        assert e1.get(1).voice().equals("Кубик в кубе") && e1.get(1).quality().equals("360p ~ 1080p");
        assert Rows.items(data, 1, 2, false).size() == 1;
        // the special is "sp1" and is not an episode number
        assert Rows.extract(data).get("1").containsKey("sp1");
        // season 2's own episode number, an unknown voice named by its id
        List<Plugin.Item> s2 = Rows.items(data, 2, 5, false);
        assert s2.size() == 2 && s2.get(1).voice().equals("voice 3") : s2;
        // a film card: the first season's first episode
        assert Rows.items(data, 0, 0, false).get(0).url().endsWith("?id=101");
        assert Rows.items(data, 3, 1, false).isEmpty() && Rows.items(data, 1, 7, false).isEmpty();
    }

    private static void testPageWithoutData() {
        assert Rows.playerData("<html>404 Not Found</html>") == null;
        assert Rows.items(null, 1, 1, false).isEmpty();
        assert Rows.region("<p>x</p>") == null;
        assert Rows.region("<script>(function () { var REASON = \"geo\"; })();</script>").equals(Rows.BLOCKED);
        assert Rows.region("<b>Контент недоступен в вашем регионе.</b>").startsWith("Контент");
    }

    private static void testSubtitlesAndLinks() {
        JSONObject v = new JSONObject("{\"cc\":{\"Русский\":\"/s/ru.vtt\",\"English\":\"https://c.d/en.vtt\",\"None\":\"\"}}");
        List<Plugin.Track> s = Rows.subtitles(v, Rows.videoUrl("101", false));
        assert s.size() == 2 && s.stream().anyMatch(t -> t.url().equals(Rows.embed(false) + "s/ru.vtt")) // org.json's key order differs per platform
            && s.stream().anyMatch(t -> t.url().equals("https://c.d/en.vtt")) : s;
        assert Rows.fix("v2/a.m3u8", "https://h.x/p/q/m.m3u8").equals("https://h.x/p/q/v2/a.m3u8");
        assert Rows.fix("//h.y/a", "https://h.x/p").equals("https://h.y/a");
    }

    private static void testMasterVariantsBestFirst() {
        String m = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\n360/i.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080\n1080/i.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720\n720/i.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720\n720b/i.m3u8\n";
        List<Plugin.Track> q = Rows.variants(m, "https://cdn.x/a/master.m3u8");
        assert q.size() == 3 && q.get(0).label().equals("1080p") && q.get(1).url().equals("https://cdn.x/a/720b/i.m3u8") : q;
        assert Rows.variants("#EXTM3U\nplain.m3u8\n", "https://a/b").isEmpty();
    }

    private static void testNotFoundAnswers() {
        assert Rows.notFound(404, "") && Rows.notFound(404, "{}") && Rows.notFound(404, "<p>Сериал не найден :(</p>");
        assert !Rows.notFound(404, "<html>Bad gateway</html>") && !Rows.notFound(500, "");
    }

    private static void testFirstEpisodeAndBandwidthLikeJs() {
        // an object's integer keys walk ascending whatever order they came in
        assert Rows.firstKey(List.of("3", "sp1", "2")).equals("2");
        assert Rows.firstKey(List.of("sp2", "sp1")).equals("sp2");
        // two BANDWIDTH texts compare as text: "900000" beats "1200000" (same height), a missing one counts 0
        assert Rows.bandwidth("900000", "1200000") > 0 && Rows.bandwidth(null, "5") < 0;
        String m = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720\nhi/i.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=1280x720\nlo/i.m3u8\n";
        assert Rows.variants(m, "https://c/m.m3u8").get(0).url().equals("https://c/lo/i.m3u8");
    }

    public static void main(String[] args) throws Exception {
        testDecodeIsTheInverse();
        testHostIsALink();
        testUrls();
        testRowsAVoiceEachOfTheAskedEpisode();
        testPageWithoutData();
        testSubtitlesAndLinks();
        testMasterVariantsBestFirst();
        testNotFoundAnswers();
        testFirstEpisodeAndBandwidthLikeJs();
        System.out.println("FanSerialsTest passed");
    }
}
