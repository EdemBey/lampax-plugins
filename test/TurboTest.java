package lampax.turbo;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Turbo's pure parts, as the app tested them while the source was built in (TurboRowsTest, TurboApprovalTest). */
final class TurboTest {
    private TurboTest() {}

    private static String marker(char c) {
        return "//" + Base64.getEncoder().encodeToString((c + "/" + c + "/" + c).getBytes(StandardCharsets.UTF_8));
    }

    // Junk, then base64 of the config with the markers spliced in: decode gives the config back.
    private static void testDecodeSplicedPage() throws Exception {
        String cfg = "{\"lang\":\"en\",\"file\":[{\"title\":\"Season 1\",\"folder\":[{\"title\":\"(RU) DUB\","
            + "\"file\":\"[720p]https://cdn-x.obrut.show/stream/a,[Auto]https://cdn-x.obrut.show/stream/b\"}]}]}";
        String b64 = Base64.getEncoder().encodeToString(cfg.getBytes(StandardCharsets.UTF_8));
        String spliced = b64.substring(0, 20) + marker('t') + b64.substring(20, 50) + marker('b')
            + b64.substring(50, 90) + marker('r') + b64.substring(90);
        String html = "<script>new Player(\"H2wqmz4r3rISXWjHIMxh9cH89lMKhZJJBemTlYNNruYYezRhPCl3UceA9oDXGZAjxfZXFJKd5"
            + spliced + "\");</script>";
        assert Rows.decode(html).similar(new JSONObject(cfg));
    }

    private static void testDecodeWithoutPlaylist() {
        assert Rows.decode("<html>verify</html>") == null;
    }

    private static List<String> qualities(List<Rows.Row> rows) {
        List<String> out = new java.util.ArrayList<>();
        for (Rows.Row r : rows) out.add(r.quality());
        return out;
    }

    // "auto" first, then the qualities highest first, a label without a number last.
    private static void testRowsQualitiesDescending() {
        JSONArray file = new JSONArray(List.of(new JSONObject().put("title", "Voice A").put("file",
            "[480p]https://a.obrut.show/1,[1080p]https://a.obrut.show/2,[hd]https://a.obrut.show/5,"
            + "[Auto]https://a.obrut.show/3,[720]https://a.obrut.show/4")));
        List<Rows.Row> rows = Rows.rows(file, "t", 1, 1);
        assert rows.size() == 5 : rows.size();
        assert List.of("Auto", "1080p", "720p", "480p", "hd").equals(qualities(rows)) : qualities(rows);
    }

    // The episode is the number in its title (turbo's episodeNum), not its place in the list.
    private static void testEpisodeByTitleNumber() {
        JSONArray file = new JSONArray("[{\"title\":\"Season 1\",\"folder\":["
            + "{\"title\":\"Episode 3\",\"folder\":[{\"title\":\"A\",\"file\":\"[720]https://a.obrut.show/3\"}]},"
            + "{\"title\":\"Episode 4\",\"folder\":[{\"title\":\"A\",\"file\":\"[720]https://a.obrut.show/4\"}]},"
            + "{\"title\":\"Bonus\",\"folder\":[{\"title\":\"A\",\"file\":\"[720]https://a.obrut.show/3b\"}]}]}]");
        assert Rows.rows(file, "t", 1, 4).get(0).url().endsWith("/4");
        assert Rows.rows(file, "t", 1, 3).get(0).url().endsWith("/3"); // the first with that number
        assert Rows.rows(file, "t", 1, 1).isEmpty(); // none has it
        assert Rows.rows(file, "t", 0, 0).get(0).url().endsWith("/3"); // a film asked of a series: the first
        assert Rows.episodeNum(new JSONObject().put("title", "Bonus"), 2) == 3;
        // the seasons' span the plugin's seasonSpan gives hashOf: [min, max] of the numbers ("Bonus" is its place, 3)
        assert Rows.series(file) && Arrays.deepEquals(Rows.span(file), new int[][] {{3, 4}});
        assert !Rows.series(new JSONArray("[{\"title\":\"A\",\"file\":\"[720]https://a.obrut.show/f\"}]"));
    }

    private static void testHosts() {
        assert Rows.cdn("lucky.z.superdupercdn.com") && Rows.cdn("superdupercdn.com");
        assert !Rows.cdn("superdupercdn.com.evil.com") && !Rows.cdn("evilsuperdupercdn.com");
        assert Rows.obrut("cdn-x.obrut.show") && Rows.obrut("obrut.show");
        assert !Rows.obrut("obrut.show.evil.com") && !Rows.obrut("xobrut.show");
    }

    private static void testTrustedEmbed() {
        assert Rows.trusted("https://obrut.show/embed/x");
        assert !Rows.trusted("http://obrut.show/embed/x");
        assert !Rows.trusted("https://obrut.show.evil.com/embed/x");
        assert !Rows.trusted("https://evil.com/");
        assert !Rows.trusted("not a url");
    }

    private static List<Rows.Row> twoVoices() {
        JSONArray file = new JSONArray(List.of(
            new JSONObject().put("title", "Dub").put("file", "[480p]https://a.obrut.show/d4,[1080p]https://a.obrut.show/d10,[Auto]https://a.obrut.show/da"),
            new JSONObject().put("title", "Orig").put("file", "[720p]https://a.obrut.show/o7")));
        return Rows.rows(file, "t", 1, 1);
    }

    // dddVoiceovers(): auto (else the best quality) is a voice's stream, the voice holding u is selected.
    private static void testVoiceovers() throws Exception {
        List<Rows.Row> rows = twoVoices();
        assert Rows.voices(rows) == 2;
        JSONArray v = new JSONObject(Rows.voiceovers(rows, "https://a.obrut.show/o7", x -> "P:" + x)).getJSONArray("voiceovers");
        assert v.length() == 2 && !v.getJSONObject(0).getBoolean("selected") && v.getJSONObject(1).getBoolean("selected") : v;
        assert v.getJSONObject(0).getString("url").equals("P:https://a.obrut.show/da");
        assert v.getJSONObject(0).getJSONArray("qualities").getJSONObject(0).getString("name").equals("1080p");
        assert v.getJSONObject(1).getString("url").equals("P:https://a.obrut.show/o7"); // no auto: the best quality
        JSONArray none = new JSONObject(Rows.voiceovers(rows, "unknown", x -> x)).getJSONArray("voiceovers");
        assert none.getJSONObject(0).getBoolean("selected");
    }

    // Two voices of one name (Goliath S3 "TVShows", English and Russian) stay two voices, each with its own qualities.
    private static void testSameNamedVoices() throws Exception {
        JSONArray file = new JSONArray(List.of(
            new JSONObject().put("title", "TVShows").put("file", "[720p]https://a.obrut.show/en"),
            new JSONObject().put("title", "TVShows").put("file", "[720p]https://a.obrut.show/ru")));
        List<Rows.Row> rows = Rows.rows(file, "t", 1, 1);
        assert Rows.voices(rows) == 2 && rows.get(0).voice().equals("TVShows") && rows.get(1).voice().equals("TVShows 2") : rows;
        JSONArray v = new JSONObject(Rows.voiceovers(rows, "https://a.obrut.show/ru", x -> x)).getJSONArray("voiceovers");
        assert v.length() == 2 && v.getJSONObject(1).getBoolean("selected") && v.getJSONObject(1).getString("url").endsWith("/ru") : v;
    }

    // proxyPlaylist() without the CDN hop: relative lines and URI="" attributes become absolute.
    private static void testAbsolute() {
        String out = Rows.absolute("#EXTM3U\n#EXT-X-MEDIA:URI=\"a/b.m3u8\"\n#EXTINF:6,\nseg1.ts\nhttps://x.test/s2.ts\n",
            "https://lucky.z.superdupercdn.com/p/q/hls.m3u8?t=1");
        assert out.equals("#EXTM3U\n#EXT-X-MEDIA:URI=\"https://lucky.z.superdupercdn.com/p/q/a/b.m3u8\"\n#EXTINF:6,\n"
            + "https://lucky.z.superdupercdn.com/p/q/seg1.ts\nhttps://x.test/s2.ts\n") : out;
    }

    // The other qualities sit beside the resolved one, on the same audio track.
    private static void testDerived() {
        assert Rows.derived("https://e.test/p/q/hls-v1-a3.m3u8?t=1/2", 720).equals("https://e.test/p/q/720.mp4:hls:manifest-v1-a3.m3u8");
        assert Rows.derived("https://e.test/p/q/hls.m3u8", 480).equals("https://e.test/p/q/480.mp4:hls:manifest.m3u8");
    }

    private static JSONArray series() {
        return new JSONArray("[{\"title\":\"Season 1\",\"folder\":["
            + "{\"title\":\"Episode 1\",\"folder\":[{\"title\":\"A\",\"file\":\"[720]https://a.obrut.show/1a\"},{\"title\":\"B\",\"file\":\"[720]https://a.obrut.show/1b\"}]},"
            + "{\"title\":\"Episode 2\",\"folder\":[{\"title\":\"A\",\"file\":\"[720]https://a.obrut.show/2a\"}]}]}]");
    }

    // A series row carries its place (from 0) for /turbo/voiceovers; a film's row none.
    private static void testRowPlace() {
        List<Rows.Row> rows = Rows.rows(series(), "t", 1, 2);
        assert rows.size() == 1 && rows.get(0).place().equals("0:1") : rows;
        assert Arrays.equals(Rows.place("0:1"), new int[] {0, 1});
        assert Rows.place("") == null && Rows.place("x:1") == null;
        assert Rows.rows(new JSONArray("[{\"title\":\"A\",\"file\":\"[720]https://a.obrut.show/f\"}]"), "t", 0, 0).get(0).place().isEmpty();
    }

    // The request's own s and ep (or the link u) name the episode, no memory of an earlier find needed.
    private static void testEpisodeFromRequest() {
        assert Rows.episodeVoices(series(), 0, 0).length() == 2;
        assert Rows.episodeVoices(series(), 0, 2) == null && Rows.episodeVoices(series(), 1, 0) == null;
        assert Rows.episodeVoices(series(), -1, 0) == null;
        assert Rows.episodeOf(series(), "https://a.obrut.show/2a").length() == 1;
        assert Rows.episodeOf(series(), "https://a.obrut.show/nope") == null && Rows.episodeOf(series(), "") == null;
        List<Rows.Row> rows = Rows.voiceRows(Rows.episodeVoices(series(), 0, 0), "t", "0:0");
        assert Rows.voices(rows) == 2;
    }

    // The owner's link: by the Kinopoisk id, else the IMDb id; nothing without a setting or an id.
    private static void testOwnEmbed() {
        assert Rows.ownEmbed("1a2b3c4d", "testid", 6712328, "tt1").equals("https://1a2b3c4d.obrut.show/embed/testid/kinopoisk/6712328");
        assert Rows.ownEmbed("https://1a2b3c4d.obrut.show/", "testid", 0, "tt0944947")
            .equals("https://1a2b3c4d.obrut.show/embed/testid/imdb/tt0944947");
        assert Rows.ownEmbed("1a2b3c4d", "", 6712328, null).isEmpty();
        assert Rows.ownEmbed("1a2b3c4d", "testid", 0, "").isEmpty();
        assert Rows.trusted(Rows.ownEmbed("1a2b3c4d", "testid", 1, null));
    }

    // A kinobox Turbo iframe fills the user's fields: host and id out, null when the url is not that shape.
    private static void testOwnParts() {
        String[] q = Rows.ownParts("https://a1b2c3d4.obrut.show/embed/testid/content/testpath");
        assert q != null && q[0].equals("a1b2c3d4.obrut.show") && q[1].equals("testid");
        assert Rows.ownEmbed(q[0], q[1], 6712328, null).equals("https://a1b2c3d4.obrut.show/embed/testid/kinopoisk/6712328");
        assert Rows.ownParts("https://cdn-x.superdupercdn.com/stream/a") == null;
        assert Rows.ownParts("") == null;
    }

    // turbo.test.mjs: masterPlaylist, cdnProxyUrl, proxyPlaylist; slim() as /turbo/playlist answers.
    private static void testOwnServerPlaylists() throws Exception {
        String b = "https://lucky.z.superdupercdn.com/tvseries/abc/sig:2026/";
        List<Rows.Track> tracks = List.of(new Rows.Track(1, "TVShows"), new Rows.Track(3, "Original \"x\""));
        String master = String.join("\n",
            "#EXTM3U",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"TVShows\",DEFAULT=NO,AUTOSELECT=YES,URI=\"" + b + "240.mp4:hls:manifest-v1-a1.m3u8\"",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Original  x\",DEFAULT=YES,AUTOSELECT=YES,URI=\"" + b + "240.mp4:hls:manifest-v1-a3.m3u8\"",
            "#EXT-X-STREAM-INF:BANDWIDTH=2892000,RESOLUTION=1280x720,AUDIO=\"aud\"",
            b + "720.mp4:hls:manifest-v1.m3u8",
            "#EXT-X-STREAM-INF:BANDWIDTH=5592000,RESOLUTION=1920x1080,AUDIO=\"aud\"",
            b + "1080.mp4:hls:manifest-v1.m3u8") + "\n";
        assert Rows.masterPlaylist(b, tracks, 3, new int[] {1080, 720}, 240).equals(master);
        assert Rows.masterPlaylist(b, tracks, 3, new int[] {720, 999, 1080}, 240).equals(master) : "unknown quality skipped";

        String pl = "https://lucky.z.superdupercdn.com/t/h/s:1/hls-v1-a3.m3u8";
        String pb = "https://helper.example";
        String via = pb + "/turbo/cdn/lucky.z.superdupercdn.com/t/h/s:1/";
        assert Rows.cdnProxyUrl(pl + "?x=1", pb).equals(via + "hls-v1-a3.m3u8?x=1");
        assert Rows.proxyPlaylist("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4,\n./seg1.ts\nhttps://other.example/x.m3u8\n"
            + "https://lucky.z.superdupercdn.com/t/h/s:1/seg2.ts\n", pl, pb)
            .equals("#EXTM3U\n#EXT-X-MAP:URI=\"" + via + "init.mp4\"\n#EXTINF:4,\n" + via + "seg1.ts\nhttps://other.example/x.m3u8\n" + via + "seg2.ts\n");
        assert Rows.proxyPlaylist("1080.mp4:hls:manifest-v1-a3.m3u8?t=1\n", pl, pb).equals(via + "1080.mp4:hls:manifest-v1-a3.m3u8?t=1\n");

        JSONArray slim = Rows.slim(new JSONArray("[{\"title\":\"S1\",\"poster\":\"x\",\"folder\":[{\"title\":\"E1\",\"t1\":\"a\",\"file\":\"[720p]u\",\"id\":7}]}]"));
        assert slim.getJSONObject(0).length() == 2 && slim.getJSONObject(0).getString("title").equals("S1");
        JSONObject e = slim.getJSONObject(0).getJSONArray("folder").getJSONObject(0);
        assert e.length() == 3 && e.getString("t1").equals("a") && e.getString("file").equals("[720p]u");
    }

    // ---- Approval ----

    private static Approval.Value ok() {
        return Approval.make("a.obrut.show", "wd_approval=1; x=2", "Mozilla/5.0 (wv)", 5);
    }

    private static void testMarkers() {
        assert Approval.isCheck("<script src=\"/build/wsdk.js\"></script>");
        assert !Approval.isCheck("<script>new Player(\"x\")</script>");
        assert Approval.isPlayer("<script>new Player(\"x\")</script>");
        assert !Approval.isPlayer(null) && !Approval.isCheck(null);
    }

    private static void testApprovalCookie() {
        assert Approval.hasApproval("wd_approval=1");
        assert Approval.hasApproval("x=2; wd_approval=1");
        assert !Approval.hasApproval("x_wd_approval=1; y=2");
        assert !Approval.hasApproval("x=wd_approval=1") && !Approval.hasApproval(null);
    }

    private static void testRecordRoundTrip() {
        Approval.Value a = ok();
        assert a != null;
        assert a.equals(Approval.decode(Approval.encode(a)));
    }

    private static void testRefusesWhatIsNotAnApproval() {
        assert Approval.make("evil.com", "a=b", "ua", 1) == null;
        assert Approval.make("a.obrut.show", "", "ua", 1) == null;
        assert Approval.make("a.obrut.show", "a=b\r\nX: y", "ua", 1) == null;
        assert Approval.make("a.obrut.show", "a=b", "ua\n", 1) == null;
        assert Approval.decode("{") == null && Approval.decode("") == null && Approval.decode(null) == null;
        assert Approval.decode("{\"host\":\"evil.com\",\"cookies\":\"a=b\",\"ua\":\"u\"}") == null;
    }

    // The cookies go to the host the check was passed on, not to the CDN edge, onomovie or a sibling host.
    private static void testCookiesOnlyToTheirHost() {
        Approval.Value a = ok();
        assert "wd_approval=1; x=2".equals(Approval.cookiesFor(a, "a.obrut.show"));
        assert Approval.cookiesFor(a, "cdn-a.obrut.show") == null;
        assert Approval.cookiesFor(a, "b.obrut.show") == null;
        assert Approval.cookiesFor(a, "onomovie.ru") == null;
        assert Approval.cookiesFor(a, "lucky.z.superdupercdn.com") == null;
        assert Approval.cookiesFor(null, "a.obrut.show") == null;
    }

    // Web.parse of the plugin's copy: the helper's URLs as Node's new URL.
    private static void testUrlParse() {
        Web.Url u = Web.parse("HTTPS://Example.com:443/a/./b?x=1#h");
        assert u != null && u.href().equals("https://example.com/a/b?x=1#h") : u;
        assert Web.resolve("b/C.m3u8?t=2", "https://x.test/a/hls.m3u8?t=1").equals("https://x.test/a/b/C.m3u8?t=2");
    }

    public static void main(String[] args) throws Exception {
        testDecodeSplicedPage();
        testDecodeWithoutPlaylist();
        testRowsQualitiesDescending();
        testEpisodeByTitleNumber();
        testHosts();
        testTrustedEmbed();
        testVoiceovers();
        testSameNamedVoices();
        testAbsolute();
        testDerived();
        testRowPlace();
        testEpisodeFromRequest();
        testOwnEmbed();
        testOwnParts();
        testOwnServerPlaylists();
        testMarkers();
        testApprovalCookie();
        testRecordRoundTrip();
        testRefusesWhatIsNotAnApproval();
        testCookiesOnlyToTheirHost();
        testUrlParse();
        System.out.println("TurboTest passed: " + 21 + " tests");
    }
}
