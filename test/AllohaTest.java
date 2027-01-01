package lampax.alloha;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Alloha's pure parts, as the app tested them while the source was built in (AllohaSignTest, AllohaReportTest, AllohaVoicesTest,
 * HlsRewriteTest and the bnsi, search and route cases of AllohaApiTest): the same cases against the plugin's copies.
 */
final class AllohaTest {
    private AllohaTest() {}

    // ---- Ported from alloha-sign.test.mjs: the Node worker and the app must sign the same bytes.
    private static final String VIEWPORT = "GrQENotW5DxG1cVJ52p1B1LlmVkUT2W2GGXc1tMw1tUhZtl68w3HRyWqaaZdWGWk2TTTX30HceQVVWVcNMOaMMNW";

    // Captured from a live player page together with the Borth it sent.
    private static void testBorthMatchesThePlayerByteForByte() {
        String signed = "cGlWWW16NkQ1M2t8MTc5NTMwMTE5OXw3a3pDc01HeHNLQmtRVVVxVkUyWUo2VThWc21GaWZqa2tBZGtGdGJ1WXlr";
        assert (Sign.YB + "|" + signed).equals(Sign.borthFor(VIEWPORT)) : Sign.borthFor(VIEWPORT);
    }

    private static void testSignatureIsAPermutationAtAnyLength() {
        for (String viewport : new String[] {"a", "abc", VIEWPORT, "x".repeat(64)}) {
            String signed = Sign.borthFor(viewport).substring(Sign.YB.length() + 1);
            assert signed.length() == viewport.length() : viewport;
            char[] a = signed.toCharArray();
            char[] b = viewport.toCharArray();
            Arrays.sort(a);
            Arrays.sort(b);
            assert Arrays.equals(a, b) : viewport;
        }
    }

    // episodeKey separates films but ignores cache-busting params.
    private static void testEpisodeKey() {
        String a = "https://lutheran-as.stravers.live/?token_movie=aaa&token=t&translation=197&season=1&episode=4";
        String b = "https://lutheran-as.stravers.live/?token_movie=aaa&token=t&translation=197&season=1&episode=5";
        String c = "https://lutheran-as.stravers.live/?token_movie=bbb&token=t&translation=197&season=1&episode=4";
        assert !Sign.episodeKey(a).equals(Sign.episodeKey(b));
        assert !Sign.episodeKey(a).equals(Sign.episodeKey(c));
        assert Sign.episodeKey(a).equals(Sign.episodeKey(a + "&x=1"));
        assert !Sign.episodeKey("https://x.live/embed?id=1").equals(Sign.episodeKey("https://x.live/embed?id=2"));
    }

    // A series' page asks for the picked episode; a film's page is left alone.
    private static void testWithEpisode() {
        String page = "https://x.live/?token_movie=a&token=t&translation=197";
        assert Sign.withEpisode(page, 1, 3).equals(page + "&season=1&episode=3");
        assert Sign.withEpisode(page + "&season=1&episode=1", 2, 5).equals(page + "&season=2&episode=5");
        assert Sign.withEpisode(page, 0, 0).equals(page);
    }

    // An origin is serialised in lower case with a default port dropped, as a browser does.
    private static void testOriginIsLowerCase() {
        assert Sign.originOf("https://Lutheran-as.stravers.live/?token_movie=a&token=b").equals("https://lutheran-as.stravers.live");
        assert Sign.originOf("HTTPS://Example.com:443/x").equals("https://example.com");
        assert Sign.originOf("https://example.com:8443/x").equals("https://example.com:8443");
    }

    // An address with no host must not widen the allow-list: a name with a space or an underscore, a data: line.
    private static void testEmptyHostIsNeverTrusted() {
        Set<String> hosts = new java.util.HashSet<>();
        for (String line : new String[] {"data:text/plain,x", "https://bad host/x", "https://a_b.example/x", "x y"}) {
            Sign.trust(hosts, line);
        }
        assert hosts.isEmpty() : hosts;
        assert !Sign.cdn(hosts, "https://a_b.attacker.com/x");
        Sign.trust(hosts, "https://cdn.example/seg");
        assert Sign.cdn(hosts, "https://cdn.example/a.ts");
        assert !Sign.cdn(hosts, "https://a_b.example/");
        assert !Sign.cdn(hosts, "http://cdn.example/a.ts");
    }

    // The page memory is bounded by a cap, not by an episode's idle time: a page is still there after any pause.
    private static void testPagesCapKeepsWhatFits() {
        Map<String, String> pages = new java.util.concurrent.ConcurrentHashMap<>();
        for (int i = 0; i < 5; i++) pages.put("k" + i, "page" + i);
        Sign.cap(pages, 5);
        assert pages.size() == 5 : pages;
        Sign.cap(pages, 3);
        assert pages.size() == 3 : pages;
    }

    // ---- The player's reports and analytics, field for field as alloha.mjs sends them (report, postEvents, the tick).
    private static final Sign.Meta META = new Sign.Meta("https://cdn/m.m3u8", 4000000, 23.976, 1920, 1080, 600.5);

    private static void testReportShapeIsNodes() throws Exception {
        JSONObject m = new JSONObject(Sign.report("playing", 125.9, "1080", "1", 1700000000000L));
        assert m.length() == 7 : m;
        assert "playing".equals(m.getString("type")) && m.getLong("current_time") == 125;
        assert "1080".equals(m.get("resolution")) : "a string, as s.q is";
        assert "1".equals(m.get("track_id")) : "a string";
        assert m.getInt("speed") == 1 && m.getInt("subtitle") == -1 && m.getLong("ts") == 1700000000000L;
        assert new JSONObject(Sign.report("playback_start", Double.NaN, "720", "1", 1)).getLong("current_time") == 0;
    }

    // The player's AA(quality, audioId): track_id is the playing track's audioId. A film's CDN refused every voice but
    // the first ~16 s in when "1" went for all of them (stream_token_invalid, The Odyssey, 2026-12-08).
    private static void testTrackIdIsThePlayingTracksAudioId() throws Exception {
        assert "7".equals(new JSONObject(Sign.report("playback_start", 0, "1080", "7", 1)).get("track_id"));
        assert "1".equals(new JSONObject(Sign.report("playback_start", 0, "1080", null, 1)).get("track_id"));
    }

    private static void testReportAndEventsSendSpeedOne() throws Exception {
        assert Sign.report("playing", 5, "1080", "1", 1).contains("\"speed\":1,");
        String e = Sign.events("t", "d", null, "1080", META, 300, 30, 0, 0, 1000, 0, "s", "r", false, 100000);
        assert e.contains("\"playbackRate\":1,");
    }

    private static JSONObject payload(boolean first, long lastFlush) throws Exception {
        return new JSONObject(Sign.events("tok", "https%3A%2F%2Fx.ru%2F", "Dub", "1080", META, 300, 30, 3000, 900,
            1000, lastFlush, "sid", "rid", first, 100000));
    }

    private static void testFirstFlushHasViewStartAndPlaybackReady() throws Exception {
        JSONObject p = payload(true, 0);
        JSONArray e = p.getJSONArray("events");
        assert e.length() == 5 : e;
        assert "view_start".equals(e.getJSONObject(0).getString("event_type"));
        assert "playback_ready".equals(e.getJSONObject(1).getString("event_type"));
        JSONObject start = e.getJSONObject(0);
        assert start.getLong("at") == 100000 && start.getLong("since") == 99000 : "since: the player's init";
        assert start.getInt("resumeFrom") == 300 && start.getInt("startupQuality") == 1080;
        assert "Dub".equals(start.getString("startupAudio")) && start.isNull("fileChangeType");
        assert e.getJSONObject(1).getInt("timeToPlaybackReadyMs") == 1500;
        assert p.getString("token").equals("tok") && p.getString("clientRequestId").equals("rid");
        assert p.getString("clientSessionId").equals("sid") && p.getLong("playerInitAt") == 1000;
        assert p.getString("domain").equals("https%3A%2F%2Fx.ru%2F") && !p.getBoolean("isTrailer");
        assert p.getJSONObject("env").getInt("screenW") == 1920 && p.getInt("dropped") == 0;
    }

    private static void testLaterFlushHasThreeHeartbeatsWithNodesOffsets() throws Exception {
        JSONArray e = payload(false, 70000).getJSONArray("events");
        assert e.length() == 3 : e;
        double[] time = {280, 290, 300};
        for (int k = 0; k < 3; k++) {
            JSONObject h = e.getJSONObject(k);
            assert "heartbeat".equals(h.getString("event_type"));
            assert h.getLong("at") == 100000 - (2 - k) * 10000L : h;
            assert h.getLong("since") == h.getLong("at") - 70000 : "since the last flush";
            assert h.getDouble("currentTime") == time[k] : h;
            assert h.getDouble("playedSecondsDelta") == 10 && h.getLong("bytesLoadedTotal") == 3000;
            assert h.getLong("bytesLoadedDelta") == 300 && h.getLong("currentBitrate") == 4000000;
            assert h.getInt("videoWidth") == 1920 && h.getInt("videoHeight") == 1080;
            assert h.getDouble("currentFrameRate") == 23.976 && h.getDouble("duration") == 600.5;
            assert h.getInt("quality") == 1080 && h.getInt("bufferLength") == 30 && !h.getBoolean("paused");
            assert "https://cdn/m.m3u8".equals(h.getString("manifestUrl")) && h.isNull("url") && h.isNull("subtitle");
        }
    }

    private static void testMissingMetaIsNullAndTimeNeverNegative() throws Exception {
        JSONObject p = new JSONObject(Sign.events("t", "d", null, "1080", Sign.Meta.NONE, Double.NaN, 45, 0, 0,
            1000, 0, "s", "r", false, 100000));
        JSONObject h = p.getJSONArray("events").getJSONObject(0);
        assert h.getDouble("currentTime") == 0 : "pos - 2 * played / 3 is clamped";
        assert h.isNull("currentBitrate") && h.isNull("manifestUrl") && h.isNull("duration") && h.isNull("audioTrack");
    }

    private static void testMetaReadsMasterAndVariant() {
        String master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080,FRAME-RATE=23.976\nv.m3u8\n";
        Sign.Meta m = Sign.meta("u", master, "#EXTM3U\n#EXTINF:6.5,\na.m4s\n#EXTINF:3.5,\nb.m4s\n");
        assert m.bitrate() == 4000000 && m.width() == 1920 && m.height() == 1080 && m.fps() == 23.976;
        assert m.duration() == 10 && "u".equals(m.manifestUrl());
        assert Sign.meta("u", "#EXTM3U\n", "#EXTM3U\n").bitrate() == 0;
    }

    // Records what the tick sent; fails every send when open is false.
    private static Sign.Tick run(double pos, double reported, boolean paused, boolean open, List<String> sent) {
        return Sign.tick(pos, reported, paused, type -> {
            if (open) sent.add(type);
            return open;
        });
    }

    private static void testTickMovedWhilePaused() {
        List<String> sent = new ArrayList<>();
        Sign.Tick t = run(100, 60, true, true, sent);
        assert sent.equals(List.of("resumed", "playing")) : sent;
        assert !t.paused() && t.reportedPos() == 100 && t.flush() && t.played() == 40;
    }

    private static void testTickMovedWhilePlaying() {
        List<String> sent = new ArrayList<>();
        Sign.Tick t = run(500, 60, false, true, sent);
        assert sent.equals(List.of("playing")) : sent;
        assert t.flush() && t.played() == 45 : "a seek is capped";
        sent.clear();
        t = run(5, Double.NaN, false, true, sent); // the first segment after the start
        assert sent.equals(List.of("playing")) && t.flush() && t.played() == 0 && t.reportedPos() == 5;
    }

    private static void testTickStillWhilePlayingPauses() {
        List<String> sent = new ArrayList<>();
        Sign.Tick t = run(60, 60, false, true, sent);
        assert sent.equals(List.of("paused")) && t.paused() && !t.flush() && t.reportedPos() == 60;
    }

    private static void testTickStillWhilePausedOrNeverPlayedSendsNothing() {
        List<String> sent = new ArrayList<>();
        Sign.Tick t = run(60, 60, true, true, sent);
        assert sent.isEmpty() && t.paused() && !t.flush();
        t = run(Double.NaN, Double.NaN, false, true, sent);
        assert sent.isEmpty() && !t.paused() && !t.flush();
    }

    private static void testTickWithoutASocketKeepsItsState() {
        List<String> sent = new ArrayList<>();
        Sign.Tick t = run(100, 60, true, false, sent);
        assert t.paused() && t.reportedPos() == 60 && !t.flush();
        t = run(100, 60, false, false, sent);
        assert !t.paused() && t.reportedPos() == 60 && !t.flush();
        t = run(60, 60, false, false, sent);
        assert !t.paused() : "the pause is retried on the next tick";
    }

    private static Sign.Source src(String label, boolean def, String... qs) {
        Map<String, String> q = new LinkedHashMap<>();
        for (String x : qs) q.put(x, "https://cdn.test/" + label + "/" + x);
        return new Sign.Source(label, null, def, q);
    }

    // Every labelled track, qualities best first, the asked one selected; the own track keeps the plain address.
    private static void testVoiceovers() {
        Sign.Source a = src("Дубляж", false, "480", "1080", "720");
        Sign.Source b = src("Original (English) 10", true, "720");
        Sign.Source none = src(null, false, "720");
        String json = Voices.voiceovers(List.of(a, b, none), a, (s, q) -> (s == a ? "own" : "alt") + "/" + q);
        JSONArray v = new JSONObject(json).getJSONArray("voiceovers");
        assert v.length() == 2 : json;
        JSONObject first = v.getJSONObject(0);
        assert first.getBoolean("selected") && !v.getJSONObject(1).getBoolean("selected") : json;
        assert first.getString("url").equals("own/1080") : json;
        assert first.getJSONArray("qualities").getJSONObject(2).getString("name").equals("480p") : json;
        assert v.getJSONObject(1).getString("id").equals("Original (English)") : json; // survives a renumbering
    }

    // The asked label, the same name without its number, else the default track.
    private static void testChosen() {
        Sign.Source a = src("Original (English) 9", false, "720");
        Sign.Source b = src("Дубляж", true, "720");
        assert Voices.chosen(List.of(a, b), "Original (English) 10") == a;
        assert Voices.chosen(List.of(a, b), "nothing") == b;
        assert Voices.chosen(List.of(a, b), null) == b;
        assert Voices.pick(List.of(a, b), "nothing") == null;
    }

    // bnsi.skipTime "90-180,1300-1400" as DDD's inline segments (seconds); 0-0 and short marks vanish.
    private static void testSegments() {
        String json = Voices.segments(Sign.skipsOf("90-180,1300-1400"));
        JSONArray s = new JSONObject(json).getJSONArray("segments");
        assert s.length() == 2 : json;
        assert s.getJSONObject(0).getString("type").equals("op") && s.getJSONObject(0).getDouble("startTime") == 90
            && s.getJSONObject(0).getDouble("endTime") == 180 : json;
        assert s.getJSONObject(1).getString("type").equals("ed") && s.getJSONObject(1).getDouble("endTime") == 1400 : json;
        assert Voices.segments(Sign.skipsOf("0-0,1345-1441")).contains("\"ed\"");
        assert Voices.segments(Sign.skipsOf("0-0,0-0")).isEmpty();
        assert Voices.segments(Sign.skipsOf("10-12,0-60")).isEmpty(); // under 5 s; an ending from 0
        assert Voices.segments(Sign.skipsOf("")).isEmpty();
    }

    // ---- The mapPlaylist cases of alloha-sign.test.mjs, in the Java rewrite's format: /seg?u=<url>&k=<key>[&t=<second>].
    private static final Pattern SEG = Pattern.compile("/seg\\?u=([^&\"]*)&k=[^&\"]*(?:&t=(\\d+))?");

    // Every proxied URI in order as "file@t" (t absent: "file@-").
    private static List<String> seen(String playlist) {
        List<String> out = new ArrayList<>();
        Matcher m = SEG.matcher(Hls.rewrite(playlist, "key"));
        while (m.find()) {
            String url = URLDecoder.decode(m.group(1), StandardCharsets.UTF_8);
            out.add(url.substring(url.lastIndexOf('/') + 1) + "@" + (m.group(2) == null ? "-" : m.group(2)));
        }
        return out;
    }

    private static void testSegmentsStampedWithStartTimeAndNothingElse() {
        String pl = String.join("\n", "#EXTM3U", "#EXT-X-MAP:URI=\"init.mp4\"", "#EXTINF:6.0,", "seg-1.m4s",
            "#EXTINF:4.0,", "seg-2.m4s", "#EXT-X-DISCONTINUITY", "#EXTINF:6.0,", "seg-3.m4s", "stray.m4s", "#EXT-X-ENDLIST");
        List<String> got = seen(pl);
        assert List.of("init.mp4@-", "seg-1.m4s@0", "seg-2.m4s@6", "seg-3.m4s@10", "stray.m4s@-").equals(got) : got;
    }

    private static void testMasterVariantsGetNoPosition() {
        List<String> got = seen("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nindex-1.m3u8");
        assert List.of("index-1.m3u8@-").equals(got) : got;
    }

    private static void testBytesAreTheTextInUtf8() {
        String pl = "#EXTM3U\n#EXTINF:6.0,\r\nseg 1.ts\n\n#EXTINF:4.0,\nсег-2.ts";
        assert new String(Hls.bytes(pl, "k"), StandardCharsets.UTF_8).equals(Hls.rewrite(pl, "k"));
        assert Hls.rewrite(pl, "k").endsWith("&t=6&n=1\n") : Hls.rewrite(pl, "k");
    }

    private static void testEachLineIsMappedBeforeItIsRewritten() {
        String pl = "#EXTM3U\n#EXTINF:6.0,\r\nseg1.ts\n#EXTINF:4.0,\nseg2.ts";
        String mapped = new String(Hls.bytes(pl, "k", l -> l.startsWith("#") ? l : "https://cdn/v/" + l), StandardCharsets.UTF_8);
        assert mapped.equals(Hls.rewrite(pl.replace("seg", "https://cdn/v/seg"), "k")) : mapped;
    }

    private static void testKeyUriGetsNoPositionAndTagsStay() {
        String out = Hls.rewrite("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"\n#EXTINF:6.006,\ns.ts\n", "a b");
        assert out.contains("URI=\"/seg?u=k.bin&k=a%20b\"") : out;
        assert out.contains("#EXTINF:6.006,\n/seg?u=s.ts&k=a%20b&t=0&n=0\n") : out;
    }

    // ---- alloha-sign.test.mjs (skipsOf), the host rules, the search and the bnsi reading

    private static Map<String, String> q(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    // alloha.test.mjs: the handler's /qualities, /audios, /subs, what the plugin of Lampa reads.
    private static void testOwnServerAnswers() {
        assert Api.qualitiesAnswer("http://127.0.0.1:1", "https://a.b/?x=1&y=2", List.of("360", "1080"))
            .equals("{\"360p\":\"http://127.0.0.1:1/play.m3u8?q=360&url=https%3A%2F%2Fa.b%2F%3Fx%3D1%26y%3D2\","
                + "\"1080p\":\"http://127.0.0.1:1/play.m3u8?q=1080&url=https%3A%2F%2Fa.b%2F%3Fx%3D1%26y%3D2\"}");
        assert Api.real(Map.of("720", "u", "2160", "u")).equals(List.of("720", "2160"));
        assert Api.audiosAnswer(List.of(new Sign.Source("Дубляж 2", "7", true, Map.of())))
            .equals("[{\"label\":\"Дубляж 2\",\"audioId\":\"7\",\"default\":true}]");
        assert Api.subsAnswer(List.of(new Sign.Subtitle("Русские", false, "https://x")))
            .equals("[{\"label\":\"Русские\",\"default\":false}]");
    }

    // {intro: [{start_ms, end_ms}], credits: […]}: the /skips route's answer.
    private static String slots(Map<String, Object> skips) {
        return skips.keySet() + " " + skips.get("intro") + " " + skips.get("credits");
    }

    private static void testSkipsOf() {
        assert slots(Sign.skipsOf("0-0,1345-1441")).equals("[intro, credits] [] [{start_ms=1345000, end_ms=1441000}]") : slots(Sign.skipsOf("0-0,1345-1441"));
        assert slots(Sign.skipsOf("64-153,1338-1377")).equals("[intro, credits] [{start_ms=64000, end_ms=153000}] [{start_ms=1338000, end_ms=1377000}]");
        for (String none : new String[] {null, "", "junk"}) {
            assert slots(Sign.skipsOf(none)).equals("[intro, credits] [] []") : none;
        }
    }

    // The box's log of 2026-12-27: the player's pictures for seeking asked for segments all over the episode.
    private static void testPlaceIsTheViewersAlone() {
        Place p = new Place();
        assert p.served(190, 840) && p.at == 840 : "the first one, wherever he starts";
        assert !p.served(272, 1200) && !p.served(25, 110) && p.at == 840 : p.at;
        assert p.served(191, 844.4) && !p.served(191, 844.4) && !p.served(211, 928) && !p.served(4, 20) && p.at == 844.4 : p.at;
        assert p.served(192, 848.8) && p.at == 848.8;
        assert !p.served(20, 88) && p.at == 848.8 : "a seek: one alone isn't one yet";
        assert !p.served(300, 1320) && p.served(21, 92.4) && p.served(22, 96.8) && p.at == 96.8 : p.at;
    }

    private static void testIframeAndSubtitleHostRules() {
        assert Api.isAllowedIframe("https://lutheran-as.stravers.live/?token=t", "");
        assert Api.isAllowedIframe("https://sansa.standoffyc.com/?token=t", "") && !Api.isAllowedIframe("https://evilstandoffyc.com/", "");
        assert !Api.isAllowedIframe("http://x.stravers.live/", "") && !Api.isAllowedIframe("https://stravers.live.evil.com/", "");
        assert !Api.isAllowedIframe(null, "") && !Api.isAllowedIframe("junk", "");
        assert Api.isSubtitleHost("https://cdn.userplay.live/a.vtt") && Api.isSubtitleHost("https://cdn.next-domain.com/a.vtt");
        for (String bad : new String[] {null, "junk", "http://cdn.userplay.live/a.vtt", "https://cdn.userplay.live:8443/a.vtt",
            "https://u:p@cdn.userplay.live/a.vtt", "https://127.0.0.1/a.vtt", "https://192.168.1.1/a.vtt", "https://localhost/a.vtt"}) {
            assert !Api.isSubtitleHost(bad) : bad;
        }
    }

    // Alloha moved: the host its search names is taken from then on, that very one.
    private static void testHostNamedByTheSearch() {
        String next = "https://Sansa.next-domain.com/?token=t";
        assert !Api.isAllowedIframe(next, "");
        String hosts = Api.named("", next);
        assert hosts.equals("sansa.next-domain.com") && Api.named(hosts, next).equals(hosts) : hosts;
        assert Api.isAllowedIframe(next, hosts) && Api.isAllowedIframe("https://sansa.next-domain.com/?token=t&season=2", hosts);
        assert !Api.isAllowedIframe("http://sansa.next-domain.com/", hosts) && !Api.isAllowedIframe("https://other.next-domain.com/", hosts);
        assert !Api.isAllowedIframe("https://sansa.next-domain.com:8443/", hosts);
        assert Api.named("", "https://a.stravers.live/").isEmpty() : "known already";
        for (String bad : new String[] {null, "", "junk", "http://a.com/", "https://127.0.0.1/", "https://localhost/", "https://a.com:8443/", "https://[::1]/"}) {
            assert Api.named(hosts, bad).equals(hosts) && !Api.isAllowedIframe(bad, hosts) : bad;
        }
        for (int i = 0; i < Api.NAMED; i++) hosts = Api.named(hosts, "https://h" + i + ".com/");
        assert hosts.split("\n").length == Api.NAMED && !Api.isAllowedIframe(next, hosts) && Api.isAllowedIframe("https://h7.com/", hosts) : hosts;
    }

    private static void testBnsiReading() throws Exception {
        List<Sign.Source> s = Api.sources(new JSONArray("[{\"label\":\"Dub\",\"audioId\":2,\"default\":true,\"quality\":{\"360\":\"u1 or u2\",\"720\":\"\"}},"
            + "{\"label\":\"\",\"quality\":{}},{\"quality\":{\"1080\":\"v\"}}]"));
        assert s.size() == 2 && s.get(0).label().equals("Dub") && s.get(0).audioId().equals("2") && s.get(0).isDefault();
        assert s.get(0).qualities().equals(q("360", "u1")) : s.get(0).qualities();
        assert s.get(1).label() == null && s.get(1).audioId() == null && !s.get(1).isDefault();
        // Goliath S3: two tracks named "TVShows" (one English, one Russian) must stay two voices.
        List<Sign.Source> d = Api.sources(new JSONArray("[{\"label\":\"TVShows\",\"default\":true,\"quality\":{\"720\":\"a\"}},"
            + "{\"label\":\"TVShows\",\"quality\":{\"720\":\"b\"}},{\"label\":\"TVShows\",\"quality\":{\"720\":\"c\"}}]"));
        assert d.get(0).label().equals("TVShows") && d.get(1).label().equals("TVShows 2") && d.get(2).label().equals("TVShows 3")
            : d;
        assert Voices.pick(d, "TVShows 2") == d.get(1) && Voices.pick(d, "TVShows") == d.get(0);
        List<Sign.Subtitle> t = Api.subtitles(new JSONArray("[{\"label\":\"Ru\",\"src\":\"https://s\",\"default\":1},{\"label\":\"x\"},null]"));
        assert t.size() == 1 && t.get(0).isDefault() && t.get(0).src().equals("https://s");
    }

    private static void testSearchByIds() {
        assert Api.query(4300, "tt123").equals("kinopoisk=4300") && Api.query(0, "tt123").equals("imdb=tt123");
        assert Api.query(0, "").isEmpty() && Api.query(0, null).isEmpty();
        assert Api.again(4300, "tt123").equals("imdb=tt123");
        assert Api.again(4300, "").isEmpty() && Api.again(0, "tt123").isEmpty() && Api.again(4300, "4300").isEmpty();
        // kinobox's players list (onomovie's shape): the Alloha player's translations
        List<String[]> k = Api.listed("{\"data\":[{\"type\":\"Turbo\",\"iframeUrl\":\"u\",\"translations\":[{\"name\":\"x\",\"iframeUrl\":\"https://t\"}]},"
            + "{\"type\":\"Alloha\",\"iframeUrl\":\"https://a\",\"translations\":[{\"name\":\"Дублированный\",\"quality\":\"WEB-DL\","
            + "\"iframeUrl\":\"https://a.stravers.live/?token_movie=m&translation=66&token=t\"},{\"name\":\"No page\",\"iframeUrl\":\"\"}]}]}");
        assert k.size() == 1 && k.get(0)[0].equals("Дублированный") && k.get(0)[1].equals("WEB-DL") : k;
        assert Api.listed("{\"data\":[{\"type\":\"Alloha\",\"iframeUrl\":null,\"translations\":[]}]}").isEmpty();
        assert Api.listed("Offline").isEmpty() && Api.listed("{}").isEmpty();
        // Alloha's own API with the user's token takes kp= where kinobox takes kinopoisk=
        assert Api.searchUrl(Api.SEARCH, "a b", "kinopoisk=1").equals("https://api.alloha.tv/?token=a+b&kp=1");
        assert Api.searchUrl(Api.SEARCH, "t", "imdb=tt1").equals("https://api.alloha.tv/?token=t&imdb=tt1");
        // the mirror, asked when api.alloha.tv is blocked: the same query
        assert Api.searchUrl(Api.MIRROR, "t", "kinopoisk=1").equals("https://api.apbugall.org/?token=t&kp=1");
        List<String[]> t = Api.translations("{\"status\":\"success\",\"data\":{\"translation_iframe\":{\"66\":{\"name\":\"Дублированный\","
            + "\"quality\":\"WEB-DL\",\"iframe\":\"https://x.stravers.live/?token_movie=m&translation=66&token=t\"},"
            + "\"10\":{\"name\":\"No page\",\"iframe\":\"\"}}}}");
        assert t.size() == 1 && t.get(0)[0].equals("Дублированный") && t.get(0)[1].equals("WEB-DL") && t.get(0)[2].endsWith("&token=t") : t;
        assert Api.translations("{\"status\":\"error\",\"error_info\":\"not movie\"}").isEmpty();
        assert Api.translations("junk").isEmpty() && Api.translations("{}").isEmpty();
    }

    // The player page's fileList as Alloha sent it (TMDB 1845744's page, cut down): season 1 an array indexed by episode,
    // season 2 an object; S2E9 only in AniStar (t158), so Студийная Банда (95) is not offered there.
    private static void testSeasonsAndVoices() throws Exception {
        JSONObject fl = new JSONObject("{\"type\":\"serial\",\"all\":{"
            + "\"1\":[{\"t9\":{}},{\"t10\":{},\"t9\":{}}],"
            + "\"2\":{\"8\":{\"t95\":{},\"t79\":{}},\"9\":{\"t158\":{}},\"x\":{\"t1\":{}}}}}");
        Map<Integer, Map<Integer, Set<Integer>>> s = Api.seasons(fl);
        assert s.keySet().toString().equals("[1, 2]") : s;
        assert s.get(1).toString().equals("{0=[9], 1=[9, 10]}") : s;
        assert s.get(2).toString().equals("{8=[79, 95], 9=[158]}") : s;
        assert Api.seasons(new JSONObject("{\"type\":\"movie\",\"all\":{}}")).isEmpty();
        List<String[]> found = List.of(
            new String[] {"Студийная Банда", "", "https://a.stravers.live/?token_movie=m&translation=95"},
            new String[] {"AniStar", "", "https://a.stravers.live/?token_movie=m&translation=158"},
            new String[] {"?", "", "https://a.stravers.live/?token_movie=m"});
        List<String[]> kept = Api.voicedIn(found, s.get(2).get(9));
        assert kept.size() == 2 && kept.get(0)[0].equals("AniStar") && kept.get(1)[0].equals("?");
    }

    // The account token out of a kinobox Alloha iframe (token, not token_movie); "" when none.
    private static void testToken() {
        String body = "{\"data\":[{\"type\":\"Alloha\",\"iframeUrl\":\"https://sansa.stravers.live/"
            + "?token_movie=0fe003893283a129b2d6bf622aecfe&token=0123456789abcdef0123456789abcd\"}]}";
        assert Api.token(body).equals("0123456789abcdef0123456789abcd");
        assert Api.token("{\"data\":[]}").isEmpty();
    }

    // Season 1 with an episode 0 comes as an array (Harry Potter, TMDB 224377: its 4K voices read FHD, 2026-12-28), season 2 as an object.
    private static void testUhdMarks() throws Exception {
        String page = "https://a.stravers.live/?token_movie=m&translation=93&token=t", film = "https://a.stravers.live/?token_movie=f&token=t";
        Map<String, Boolean> s = Api.uhdMarks(new JSONObject("{\"type\":\"serial\",\"all\":{"
            + "\"1\":[{\"t93\":{\"id_translation\":93,\"uhd\":0}},{\"t66\":{\"id_translation\":66,\"uhd\":1},\"t85\":{\"id_translation\":85,\"uhd\":0}}],"
            + "\"2\":{\"8\":{\"t66\":{\"id_translation\":66,\"uhd\":1}}}}}"), page);
        String at = "https://a.stravers.live/?token_movie=m&token=t&translation=";
        assert s.size() == 4 : s;
        assert !s.get(Sign.episodeKey(at + "93&season=1&episode=0")) : s;
        assert s.get(Sign.episodeKey(at + "66&season=1&episode=1")) : s;
        assert !s.get(Sign.episodeKey(at + "85&season=1&episode=1")) : s;
        assert s.get(Sign.episodeKey(at + "66&season=2&episode=8")) : s;
        Map<String, Boolean> f = Api.uhdMarks(new JSONObject("{\"type\":\"movie\",\"all\":{\"theatrical\":{"
            + "\"t66\":{\"BDRip\":{\"id_translation\":66,\"uhd\":\"1\"}},\"t68\":{\"BDRip\":{\"id_translation\":68,\"uhd\":\"0\"}}}}}"), film);
        assert f.size() == 2 && f.get(Sign.episodeKey(film + "&translation=66")) && !f.get(Sign.episodeKey(film + "&translation=68")) : f;
    }

    // A segment's directory says which voice and quality the player plays; only the last eight playlists are kept.
    private static void testGivenPlaylists() {
        Given g = new Given();
        g.put("https://cdn/ru/", "2160", "(Russian) Russian");
        g.put("https://cdn/en/", "2160", null);
        assert g.of("https://cdn/ru/").equals(new Given.Playlist("2160", "(Russian) Russian"));
        assert g.of("https://cdn/en/").audio().isEmpty() && g.of("https://cdn/uk/") == null;
        for (int i = 0; i < 6; i++) g.put("https://cdn/" + i + "/", "360", "");
        g.put("https://cdn/ru/", "360", "ru"); // given again: the newest
        g.put("https://cdn/6/", "360", "");
        assert g.of("https://cdn/en/") == null && g.of("https://cdn/ru/").label().equals("360") && g.of("https://cdn/0/") != null;
    }

    private static void testListQualityFromTheUhdMark() {
        // online_mod.js alloha filtred(): a voice the list marks uhd reads «360p ~ 2160p», so its badge is 4K before it plays
        assert Api.listQuality("WEB-DLRip", true).equals("360p ~ 2160p / WEB-DLRip");
        assert Api.listQuality("", true).equals("360p ~ 2160p");
        assert Api.listQuality("WEB-DLRip", false).equals("WEB-DLRip");
    }

    // ---- what the plugin has of its own

    // The app's local server has another plugin's paths under /p/<id>: the segments' path is the one it gave.
    private static void testSegmentsAtThePathGiven() {
        String out = new String(Hls.bytes("#EXTM3U\n#EXT-X-MAP:URI=\"i.mp4\"\n#EXTINF:6,\ns.ts\n", "k", "/p/alloha/seg", l -> l), StandardCharsets.UTF_8);
        assert out.equals("#EXTM3U\n#EXT-X-MAP:URI=\"/p/alloha/seg?u=i.mp4&k=k\"\n#EXTINF:6,\n/p/alloha/seg?u=s.ts&k=k&t=0&n=0\n") : out;
    }

    // Ten minutes and eight titles, as the app's own sources keep theirs; a title put again is the newest.
    private static void testKeepIsTheAppsOwn() {
        Keep<String> k = new Keep<>();
        for (int i = 0; i < 8; i++) k.put("t" + i, "v" + i, 1000);
        k.put("t1", "again", 2000);
        k.put("t8", "v8", 2000);
        assert k.get("t0", 2000) == null : "the oldest put goes first";
        assert "v2".equals(k.get("t2", 2000)) && "again".equals(k.get("t1", 2000)) && "v8".equals(k.get("t8", 2000));
        assert "v2".equals(k.get("t2", 1000 + Keep.LIFE - 1)) && k.get("t2", 1000 + Keep.LIFE) == null : "ten minutes";
        k.forget("t8");
        assert k.get("t8", 2000) == null;
    }

    // new URL() as the routes lean on it: the host in lower case, a default port dropped, another scheme refused.
    private static void testUrlParse() {
        Web.Url u = Web.parse(" HTTPS://Cdn.Userplay.Live:443/a b.vtt?x=1 2#h ");
        assert u.host().equals("cdn.userplay.live") && u.port().isEmpty() && u.href().equals("https://cdn.userplay.live/a%20b.vtt?x=1%202#h") : u.href();
        assert Web.parse("ftp://x/") == null && Web.parse("https://a b/") == null && Web.parse("https://x:99999/") == null;
        assert Web.encode("a b+c/д").equals("a%20b%2Bc%2F%D0%B4") && Web.dec("a+b%2F").equals("a b/");
        assert Web.number(" 12.5 ") == 12.5 && Web.number("") == 0 && Double.isNaN(Web.number("1x"));
    }

    // The player held its playlist over a long pause: the CDN takes its addresses no more (token_decrypt), whatever signs them.
    private static void testALongPause() throws Exception {
        local.lampanative.FakeAlloha cdn = new local.lampanative.FakeAlloha();
        String page = "https://x.stravers.live/?token_movie=a&token=t&season=1&episode=";
        for (int i = 1; i <= 3; i++) {
            Alloha a = new Alloha();
            Map<String, String> list = Map.of("url", page + i, "q", "720");
            Map<String, String> segment = query(text(a.serve("GET", "/play.m3u8", list, Map.of()), 200));
            assert text(a.serve("GET", "/seg", segment, Map.of()), 200).equals("video");
            cdn.expire();
            if (i == 1) a.sweep(System.currentTimeMillis() + 31 * 60_000); // the episode is forgotten too
            if (i == 2) segment = query(text(a.serve("GET", "/play.m3u8", list, Map.of()), 200)); // the player asks for it all again
            int pages = cdn.pages;
            for (int n = 0; n < 2; n++) assert text(a.serve("GET", "/seg", segment, Map.of()), 200).equals("video") : i;
            assert cdn.pages == (i == 2 ? pages : pages + 1) : "asked for the page " + (cdn.pages - pages) + " times";
            a.close();
        }
        // the network isn't back yet after sleep: the next try asks again
        Alloha a = new Alloha();
        Map<String, String> segment = query(text(a.serve("GET", "/play.m3u8", Map.of("url", page + 4, "q", "720"), Map.of()), 200));
        cdn.expire();
        a.sweep(System.currentTimeMillis() + 31 * 60_000);
        cdn.pageDown = true;
        text(a.serve("GET", "/seg", segment, Map.of()), 502);
        cdn.pageDown = false;
        a.failures.clear(); // its two seconds
        assert text(a.serve("GET", "/seg", segment, Map.of()), 200).equals("video");
        a.close();
        // the site refuses: the player's tries do not ask it each time; and a network lost halfway is no recovery
        a = new Alloha();
        segment = query(text(a.serve("GET", "/play.m3u8", Map.of("url", page + 5, "q", "720"), Map.of()), 200));
        cdn.expire();
        a.sweep(System.currentTimeMillis() + 31 * 60_000);
        cdn.pageCode = 429;
        int asked = cdn.asked;
        for (int n = 0; n < 3; n++) text(a.serve("GET", "/seg", segment, Map.of()), 502);
        assert cdn.asked == asked + 1 : cdn.asked - asked;
        assert a.failures.values().iterator().next() > System.currentTimeMillis() + 20_000 : "a refusal waits long";
        cdn.pageCode = 200;
        a.failures.clear();
        cdn.pathDown = true;
        text(a.serve("GET", "/seg", segment, Map.of()), 502);
        cdn.pathDown = false;
        assert text(a.serve("GET", "/seg", segment, Map.of()), 200).equals("video");
        a.close();
    }

    private static String text(local.lampanative.Plugin.Answer a, int code) throws Exception {
        String body = new String(a.body().readAllBytes(), StandardCharsets.UTF_8);
        assert a.code() == code : a.code() + " " + body;
        return body;
    }

    // The parameters of a playlist's first segment.
    private static Map<String, String> query(String playlist) {
        Map<String, String> q = new LinkedHashMap<>();
        for (String line : playlist.split("\n")) {
            if (line.startsWith("#") || !q.isEmpty()) continue;
            for (String x : line.substring(line.indexOf('?') + 1).split("&")) {
                q.put(x.substring(0, x.indexOf('=')), URLDecoder.decode(x.substring(x.indexOf('=') + 1), StandardCharsets.UTF_8));
            }
        }
        return q;
    }

    public static void main(String[] args) throws Exception {
        testBorthMatchesThePlayerByteForByte();
        testSignatureIsAPermutationAtAnyLength();
        testEpisodeKey();
        testWithEpisode();
        testOriginIsLowerCase();
        testEmptyHostIsNeverTrusted();
        testPagesCapKeepsWhatFits();
        testReportShapeIsNodes();
        testTrackIdIsThePlayingTracksAudioId();
        testReportAndEventsSendSpeedOne();
        testFirstFlushHasViewStartAndPlaybackReady();
        testLaterFlushHasThreeHeartbeatsWithNodesOffsets();
        testMissingMetaIsNullAndTimeNeverNegative();
        testMetaReadsMasterAndVariant();
        testTickMovedWhilePaused();
        testTickMovedWhilePlaying();
        testTickStillWhilePlayingPauses();
        testTickStillWhilePausedOrNeverPlayedSendsNothing();
        testTickWithoutASocketKeepsItsState();
        testVoiceovers();
        testChosen();
        testSegments();
        testSegmentsStampedWithStartTimeAndNothingElse();
        testMasterVariantsGetNoPosition();
        testBytesAreTheTextInUtf8();
        testEachLineIsMappedBeforeItIsRewritten();
        testKeyUriGetsNoPositionAndTagsStay();
        testOwnServerAnswers();
        testSkipsOf();
        testIframeAndSubtitleHostRules();
        testHostNamedByTheSearch();
        testPlaceIsTheViewersAlone();
        testBnsiReading();
        testSearchByIds();
        testSeasonsAndVoices();
        testToken();
        testUhdMarks();
        testGivenPlaylists();
        testListQualityFromTheUhdMark();
        testSegmentsAtThePathGiven();
        testKeepIsTheAppsOwn();
        testUrlParse();
        testALongPause();
        System.out.println("AllohaTest passed: " + 39 + " tests");
    }
}
