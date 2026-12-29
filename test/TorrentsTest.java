package lampax.torrents;

import java.util.List;
import java.util.Map;
import local.lampanative.Releases;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * What the plugin reads of Torrentio, Comet and the parsers, and of a release's name: the app's TorBoxRowsTest, ParserRowsTest,
 * ReleaseTagsTest and the facts of its SourceFilterTest, moved here with the code. The streams and results are made up.
 */
public final class TorrentsTest {
    private TorrentsTest() {}

    static final String A = "9c1cf8aa4f0a00fda70d149238e7d0fe0b352a00", B = "1111111111111111111111111111111111111111";

    // Made-up streams, shaped as Torrentio sends them with a TorBox key (infoHash and fileIdx stripped).
    static JSONArray streams() throws Exception {
        return new JSONArray("""
            [{"name": "Torrentio\\n4k", "title": "Dune.Part.Two.2160p.REMUX.HDR.Atmos.mkv\\n\\uD83D\\uDC64 359 \\uD83D\\uDCBE 69.35 GB \\u2699\\uFE0F Rutracker\\n\\uD83C\\uDDF7\\uD83C\\uDDFA",
              "url": "https://torrentio.strem.fun/resolve/torbox/KEY123/9C1CF8AA4F0A00FDA70D149238E7D0FE0B352A00/null/undefined/Dune.mkv"},
             {"name": "Torrentio\\n1080p", "title": "Dune.1080p.WEB\\n\\uD83D\\uDC64 12 \\uD83D\\uDCBE 4.2 GB \\u2699\\uFE0F YTS",
              "behaviorHints": {"bingeGroup": "torrentio|1111111111111111111111111111111111111111", "filename": "Dune.1080p.mp4"}},
             {"name": "no hash", "title": "x", "url": "https://cdn.example.com/plain.mp4"},
             {"name": "dup", "infoHash": "9c1cf8aa4f0a00fda70d149238e7d0fe0b352a00", "fileIdx": 4, "title": "dup",
              "behaviorHints": {"filename": "Other.mkv"}, "url": "https://x.example/d.mkv"}]""");
    }

    // a release that says it has no such episode is not listed (the plugin's cases)
    void testLacksEpisode() {
        for (String t : new String[] {"Тяжёлый люкс (1 сезон) [+6 серия] [Оригинал] [1080p]", "Люкс / 1 сезон / Серии: 1-6 из 8", "Люкс (1-6 из 8) WEBRip",
            "Luxury.S01E01-06.1080p", "Luxury.S01E05.1080p", "Luxury S01E01 - E06"}) assert Rows.lacksEpisode(t, 7) : t;
        for (String t : new String[] {"Тяжелый люкс 1 сезон (1-7 из 8) (2026) WEBRip", "Luxury.S01.1080p", "Luxury S01E07 1080p", "Luxury.S01E01-E08",
            "Люкс 1-3 из 3 сезонов", "Luxury 2026 1-2160p", "Аниме [13-24 из 24]", "S01E01-S02E06", "S01E06.E07", "S01E06+E07", "S01E06+07", "S01E06 & 07",
            "S01E07 - 3 Days Later", "S01E07 - 5.1", "Сезоны: 1-3 из 5", "Seasons 1-3 of 5", "DVD 1-4 из 4", "Disc 1-3 of 3", "Все серии 1-3 сезон",
            "8 серий + 2 серии бонус", "все серии + 1 серия спешл", "S01E08 [1-8 из 10]"}) assert !Rows.lacksEpisode(t, 7) : t;
    }

    void testHashFromResolveAndBinge() throws Exception {
        JSONArray s = streams();
        assert Rows.hashOf(s.getJSONObject(0)).equals(A) : "the resolve URL's, lower-cased";
        assert Rows.hashOf(s.getJSONObject(1)).equals(B) : "the bingeGroup's";
        assert Rows.hashOf(s.getJSONObject(2)).isEmpty();
        assert Rows.hashOf(s.getJSONObject(3)).equals(A) : "infoHash first";
    }

    // Made-up streams, shaped as Comet sends them with a TorBox key: no seeders, the hash in the bingeGroup.
    void testComet() throws Exception {
        List<Rows.Entry> e = Rows.cometEntries(new JSONArray("""
            [{"name": "[TB\u26A1] Comet 2160p", "description": "\uD83D\uDCC4 Dune.2160p.REMUX.HDR.mkv\\n\uD83D\uDCF9 hevc \u2022 HDR\\n\uD83D\uDCBE 62.9 GB \uD83D\uDD0E Comet|TorBox|toloka\\n\uD83C\uDF0E/\uD83C\uDDEC\uD83C\uDDE7/\uD83C\uDDF7\uD83C\uDDFA",
              "behaviorHints": {"bingeGroup": "comet|torbox|9c1cf8aa4f0a00fda70d149238e7d0fe0b352a00", "filename": "Dune.2160p.REMUX.HDR.mkv"},
              "url": "https://comet.example/CFG/playback/9c1cf8aa4f0a00fda70d149238e7d0fe0b352a00/0/0/n/n"},
             {"name": "[TB\u2B07\uFE0F] Comet 480p", "description": "\uD83D\uDCC4 Dune.480p.mp4\\n\uD83D\uDCBE 250.0 MB \uD83D\uDD0E Comet|StremThru",
              "behaviorHints": {"bingeGroup": "comet|torbox|1111111111111111111111111111111111111111", "filename": "Dune.480p.mp4"},
              "url": "https://comet.example/CFG/playback/1111111111111111111111111111111111111111/0/0/n/n"}]"""));
        assert e.size() == 2 : e.size();
        Rows.Entry first = e.get(0);
        assert first.hash().equals(A) && first.size().equals("62.9 GB") && first.tracker().equals("Comet|TorBox|toloka") : first;
        assert first.languages().equals(List.of("EN", "RU")) && first.badges().contains("4K") && first.badges().contains("HDR") : first;
        assert first.direct().contains("/playback/") : "a cached release plays by Comet's link";
        assert e.get(1).direct().isEmpty() && e.get(1).languages().equals(List.of("EN")) : "an uncached one goes through TorBox, as a parser's";
        String cfg = new String(java.util.Base64.getDecoder().decode(Rows.cometConfig("torbox", "K-1")), java.nio.charset.StandardCharsets.UTF_8);
        JSONObject c = new JSONObject(cfg);
        assert c.getJSONArray("debridServices").getJSONObject(0).getString("apiKey").equals("K-1") : cfg;
        assert c.getInt("maxResultsPerResolution") > 0 : "unbounded, a film is 1500 releases (2 MB)";
        assert !c.getBoolean("enableTorrent") : "with a key: TorBox's links";
        JSONObject none = new JSONObject(new String(java.util.Base64.getDecoder().decode(Rows.cometConfig("torbox", "")), java.nio.charset.StandardCharsets.UTF_8));
        assert none.getBoolean("enableTorrent") && none.getJSONArray("debridServices").length() == 0 : "no key: plain torrents";
    }

    // Comet without a key, as it answered for tt52720249:1:2 (2026-12-16): "filename" is the release's title, not the file's.
    void testCometTitleIsNoFileName() throws Exception {
        String title = "Lux [01x01-05 of 08] (2026) WEBRip 1080p", file = "Lux.S01.E02.2026.WEB-DL.1080p.mkv";
        List<Rows.Entry> comet = Rows.cometEntries(new JSONArray("[{\"name\": \"Comet 1080p\", \"description\": \"\uD83D\uDCC4 "
            + title + "\\n\uD83D\uDCBE 1.0 GB \uD83D\uDD0E Comet|Rutor\", \"behaviorHints\": {\"filename\": \"" + title
            + "\"}, \"infoHash\": \"" + A + "\", \"fileIdx\": 4}]"));
        assert comet.get(0).filename().isEmpty() && comet.get(0).title().equals(title) && comet.get(0).fileIdx() == 4 : comet;
        Rows.Entry tio = new Rows.Entry(A, 4, title, List.of(), "1.03 GB", 9, "Rutor", List.of("RU"), 1.03e9, false, file, "", "", "");
        assert Rows.merge(List.of(tio), comet).get(0).filename().equals(file)
            : "Torrentio's file name stays: DDD starts a pack at torrent://<hash>/<index>/<that name>, else at its first file";
    }

    void testDedupe() {
        Rows.Entry a = new Rows.Entry(A, 0, "Dune", List.of(), "62.93 GB", 9, "x", List.of("EN"), 62.93e9, false, "Dune.mkv", "", "", "");
        Rows.Entry b = new Rows.Entry(B, 0, "Dune", List.of(), "62.9 GB", 0, "y", List.of("EN"), 62.9e9, false, "dune.MKV", "https://x/p", "", "");
        Rows.Entry other = new Rows.Entry("2".repeat(40), 0, "Dune", List.of(), "4 GB", 0, "y", List.of("EN"), 4e9, false, "Dune.mkv", "", "", "");
        List<Rows.Entry> d = Rows.dedupe(List.of(a, b, other));
        assert d.size() == 2 && d.get(0) == b && d.get(1) == other : "the same file and size once, the playable copy kept: " + d;
    }

    void testEntriesAndMerge() throws Exception {
        List<Rows.Entry> e = Rows.entries(streams());
        assert e.size() == 2 : "a stream with no hash is dropped, a duplicate hash is one row: " + e.size();
        Rows.Entry first = e.get(0);
        assert first.hash().equals(A) && first.size().equals("69.35 GB") && first.seeders() == 359 && first.tracker().equals("Rutracker");
        assert first.badges().equals(List.of("4K", "HDR", "REMUX", "Atmos")) : first.badges();
        assert first.languages().equals(List.of("RU")) : first.languages();
        assert first.fileIdx() == 4 && first.filename().equals("Other.mkv") : "the later stream fills what the first lacks";
        assert first.direct().contains("/resolve/") : "the first's own link stays";
        assert e.get(1).languages().equals(List.of("EN")) && e.get(1).filename().equals("Dune.1080p.mp4");
    }

    static Rows.Entry ep(String hash, String title, String tracker, int seeders) {
        return new Rows.Entry(hash, 0, title, List.of(), "", seeders, tracker, List.of(), 0, false, "", "", "", "");
    }

    void testSameRelease() {
        String e9 = "[Cytox] The Apothecary Diaries S03E09 1080p CR WEBRip Dual-Audio DDP 2.0 x265 | Kusuriya no Hitorigoto 3rd Season";
        assert Rows.release(e9).equals(Rows.release(e9.replace("S03E09", "S03E10")));
        assert !Rows.release(e9).equals(Rows.release(e9.replace("S03E09", "S04E10"))) : "another season";
        assert !Rows.release(e9).equals(Rows.release(e9.replace("Cytox", "AnoZu"))) : "another group";
        assert !Rows.release(e9).equals(Rows.release(e9.replace("x265", "H.264"))) : "another encode";
        assert Rows.release("Show S01 1080p").isEmpty() : "no episode named: nothing to follow";
        String t = "The.Apothecary.Diaries.S03E09.Problems.Accumulate.1080p.CR.WEB-DL.JPN.AAC2.0.H.264.MSubs-ToonsHub";
        assert Rows.release(t).equals(Rows.release("The.Apothecary.Diaries.S03E10.A.New.Name.1080p.CR.WEB-DL.JPN.AAC2.0.H.264.MSubs-ToonsHub"))
            : "an episode's own title between the number and the resolution is not the release";
    }

    void testNextOfRelease() {
        String e9 = "[Cytox] The Apothecary Diaries S03E09 1080p x265";
        List<Rows.Entry> e10 = List.of(
            ep(B, "[AnoZu] The Apothecary Diaries S03E10 1080p x265", "NyaaSi", 900),
            ep(A, "[Cytox] The Apothecary Diaries S03E10 1080p x265", "NyaaSi", 300),
            ep("2222222222222222222222222222222222222222", "[Cytox] The Apothecary Diaries S03E10 1080p x265", "NyaaSi", 50),
            ep("3333333333333333333333333333333333333333", "[Cytox] The Apothecary Diaries S03E10 1080p x265", "nekoBT", 999));
        assert Rows.sameRelease(e10, e9).hash().startsWith("3333") : "same release, the most seeded, on any tracker";
        assert Rows.sameRelease(e10.subList(0, 1), e9) == null;
        assert Rows.sameRelease(e10, "Show S01 1080p") == null;
    }

    static JSONArray results() throws Exception {
        return new JSONObject("""
            {"Results": [
              {"Title": "Some Show S01E02 1080p WEB-DL | Dub (Rus) + Sub (Eng)", "Tracker": "rutracker, kinozal", "Size": 1500000000,
               "Seeders": 12, "Peers": 4, "PublishDate": "2024-05-01T12:00:00Z",
               "MagnetUri": "magnet:?xt=urn:btih:9C1CF8AA4F0A00FDA70D149238E7D0FE0B352A00&dn=x",
               "info": {"quality": "1080", "videotype": "HDR", "voices": ["LostFilm", "HDRezka"]},
               "ffprobe": [{"codec_type": "video", "codec_name": "h264", "width": 1920, "height": 1080, "bitrate": 5},
                           {"codec_type": "audio", "codec_name": "ac3", "channels": 6, "tags": {"language": "rus"}},
                           {"codec_type": "audio", "codec_name": "eac3", "channels": 6, "tags": {"language": "eng"}}]},
              {"Title": "Same hash again", "InfoHash": "9c1cf8aa4f0a00fda70d149238e7d0fe0b352a00", "Size": 1},
              {"Title": "By field", "InfoHash": "1111111111111111111111111111111111111111", "Size": 2147483648, "Seeders": 3, "Leechers": 9},
              {"Title": "No hash at all", "Size": 5}]}""").getJSONArray("Results");
    }

    void testNormalize() throws Exception {
        List<Rows.Entry> e = Rows.parserEntries(results());
        assert e.size() == 2 : "a row with no hash is dropped, a hash is kept once (the first): " + e.size();
        assert e.get(0).hash().equals(A) && e.get(0).title().startsWith("Some Show") && e.get(0).seeders() == 12;
        assert e.get(0).size().equals("1.40 GB") : "the plugin's formatBytes: " + e.get(0).size();
        assert e.get(1).hash().equals(B) && new JSONObject(e.get(1).extra()).getInt("peers") == 9 : "Peers || Leechers";
        assert Rows.btih(new JSONObject("{\"InfoHash\": \"MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U\"}")).length() == 40 : "base32";
        assert Rows.btih(new JSONObject("{\"MagnetUri\": \"magnet:?dn=x&xt=urn:btih:" + A + "\"}")).equals(A);
        assert Rows.btih(new JSONObject("{}")).isEmpty();
    }

    void testMerge() throws Exception {
        List<Rows.Entry> parsed = Rows.parserEntries(results());
        Rows.Entry tio = new Rows.Entry(A, 4, "Torrentio's name", List.of(), "1 GB", 99, "x", List.of("EN"), 1, false, "Ep.mkv",
            "https://torrentio.example/resolve/x", "raw", "");
        Rows.Entry only = new Rows.Entry("2".repeat(40), -1, "Only Torrentio", List.of(), "1 GB", 1, "x", List.of("EN"), 1, false, "", "", "raw", "");
        List<Rows.Entry> m = Rows.merge(parsed, List.of(tio, only));
        assert m.size() == 3 && m.get(0).hash().equals(A) && m.get(2).hash().equals(only.hash()) : "the parser's rows first, Torrentio's new ones after";
        Rows.Entry both = m.get(0);
        assert both.title().startsWith("Some Show") && both.seeders() == 12 : "the parser's row stays";
        assert both.direct().equals(tio.direct()) && both.fileIdx() == 4 && both.filename().equals("Ep.mkv") : "with Torrentio's link";
        assert !both.extra().isEmpty() && only.extra().isEmpty();
    }

    void testOnlyThisTitleAndSeason() throws Exception {
        List<String> names = List.of("New Girl");
        JSONObject ours = new JSONObject("{\"Title\":\"Новенькая / New Girl / Сезон: 1 / Серии: 1-24\",\"info\":{\"originalname\":\"New Girl\",\"seasons\":[1]}}");
        JSONObject later = new JSONObject("{\"Title\":\"Новенькая / New Girl / Сезон: 7\",\"info\":{\"seasons\":[7]}}");
        JSONObject other = new JSONObject("{\"Title\":\"Новенькая 1 сезон (1-20 из 20) / Новенька (2019) WEB-DL\",\"info\":{\"originalname\":\"Новенькая\",\"seasons\":[1]}}");
        JSONObject plain = new JSONObject("{\"Title\":\"New.Girl.S01.1080p\"}");
        assert Rows.ofThis(ours, names, 1) && Rows.ofThis(plain, names, 1);
        assert !Rows.ofThis(later, names, 1) : "another season";
        assert !Rows.ofThis(other, names, 1) : "another series of that Russian name";
        assert !Rows.ofThis(new JSONObject("{\"Title\":\"New Girlfriend 2014\"}"), names, 0) : "whole words";
        assert Rows.ofThis(other, List.of(), 1) : "no names known: kept";
    }

    void testRutrackerTitle() {
        ReleaseTags.Tags r = ReleaseTags.parse("Дюна: Часть вторая / Dune: Part Two (2024) WEB-DL 2160p HDR10+ | Dub + Original (Eng) + Sub (Rus, Eng) | DD+ 5.1");
        assert r.audio().equals(List.of("EN", "RU")) : r.audio();
        assert r.subs().equals(List.of("RU", "EN")) : r.subs();
        assert r.voice().equals(List.of("Dubbed", "Original")) : r.voice();
        assert r.res().equals("4K") && r.hdr().equals(List.of("HDR10+")) && r.source().equals("WEB-DL");
        assert r.sound().equals(List.of("DD+", "5.1")) : r.sound();
    }

    void testTorrentioFlags() {
        ReleaseTags.Tags r = ReleaseTags.parse("Dune.Part.Two.2024.2160p.UHD.BluRay.REMUX.DV.HDR.HEVC.TrueHD.Atmos.7.1-FGT\n👤 120 💾 70.2 GB ⚙️ TorrentGalaxy\nMulti Audio / 🇬🇧 / 🇷🇺 / 🇺🇦");
        assert r.audio().equals(List.of("EN", "RU", "UK", "MULTI")) : r.audio();
        assert r.hdr().equals(List.of("DV", "HDR")) && r.codec().equals("HEVC") && r.source().equals("Remux");
        assert r.sound().equals(List.of("Atmos", "TrueHD", "7.1")) : r.sound();
        assert r.subs().isEmpty();
    }

    void testMvoMeansRussian() {
        ReleaseTags.Tags r = ReleaseTags.parse("Сёгун / Shogun [S01] (2024) WEBRip 1080p x265 10bit | MVO (LostFilm)");
        assert r.audio().equals(List.of("RU")) && r.voice().equals(List.of("MVO")) : r;
        assert r.res().equals("1080p") && r.codec().equals("HEVC") && r.bit10() && r.source().equals("WEBRip");
    }

    void testPlainWordsAreNotTags() {
        ReleaseTags.Tags r = ReleaseTags.parse("Trust.No.One.2019.720p");
        assert r.audio().isEmpty() && r.source().isEmpty() && r.sound().isEmpty() : r;
        assert ReleaseTags.parse("Film 1080p 👤 5 💾 5.1 GB").sound().isEmpty() : "a size is not 5.1 sound";
        assert ReleaseTags.parse(null).res().isEmpty();
    }

    void testItemLines() {
        assert ReleaseTags.quality("X.2160p").equals("4K") && ReleaseTags.quality("X.1080p").equals("FHD");
        assert ReleaseTags.quality("X.720p").equals("HD") && ReleaseTags.quality("X").equals("SD");
        assert ReleaseTags.isPack("Show S01 1080p") && !ReleaseTags.isPack("Show S01E02 1080p");
        // a show's own name that says "Season" is no pack when the release names its episode
        assert !ReleaseTags.isPack("[Cytox] The Apothecary Diaries S03E09 1080p x265 | Kusuriya no Hitorigoto 3rd Season");
        assert ReleaseTags.isPack("Kusuriya no Hitorigoto 3rd Season 1080p");
    }

    // The plugin's "ffprobe wins and fills what the title lacks" case.
    void testFfprobe() throws Exception {
        org.json.JSONArray probe = new org.json.JSONArray("""
            [{"codec_type": "video", "codec_name": "h264", "width": 1920, "height": 1080},
             {"codec_type": "audio", "codec_name": "ac3", "channels": 6, "tags": {"language": "rus"}},
             {"codec_type": "audio", "codec_name": "eac3", "channels": 6, "tags": {"language": "eng"}},
             {"codec_type": "subtitle", "tags": {"language": "rus"}},
             {"codec_type": "subtitle", "tags": {"language": "und"}}]""");
        ReleaseTags.Tags r = ReleaseTags.parse("Some Movie 2020", probe, "", List.of("HDRezka", "LostFilm"));
        assert r.audio().equals(List.of("RU", "EN")) && r.subs().equals(List.of("RU")) : r;
        assert r.sound().equals(List.of("DD", "DD+", "5.1")) && r.res().equals("1080p") && r.codec().equals("AVC") : r;
        assert r.studios().equals(List.of("HDRezka", "LostFilm"));
    }

    void testCometNamesTheService() throws Exception {
        String cfg = Rows.cometConfig("realdebrid", "K-1");
        assert new JSONObject(new String(java.util.Base64.getDecoder().decode(cfg), java.nio.charset.StandardCharsets.UTF_8))
            .getJSONArray("debridServices").getJSONObject(0).getString("service").equals("realdebrid") : "the user's service, as the addon names it";
        for (String s : new String[] {"", "a", "ab", "abc", "Дюна: часть вторая"}) {
            byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            assert Rows.base64(b).equals(java.util.Base64.getEncoder().encodeToString(b)) : s;
        }
    }

    void testRedact() {
        assert Rows.redact("GET /torbox=SECRET/stream/movie/tt1.json", "SECRET").equals("GET /torbox=***/stream/movie/tt1.json");
        assert Rows.redact("GET /torbox=OTHER/stream/movie/tt1.json", "").equals("GET /torbox=***/stream/movie/tt1.json") : "a key in a path, whoever's";
        assert !Rows.redact("java.io.IOException: SECRET in a page", "SECRET").contains("SECRET");
    }

    // A title TMDB knows no IMDb id of (Одесса, 2026): the parsers are asked by its name and year, as the plugin's searchParsers does.
    void testParserQuery() {
        assert Rows.parserQuery("tt1826940", "", "").equals("tt1826940");
        assert Rows.parserQuery("", "Одесса", "2026").equals("Одесса 2026");
        assert Rows.parserQuery("", "Одесса", "").equals("Одесса");
        assert Rows.parserQuery("", "", "").isEmpty();
    }

    static Rows.Entry k(int n) {
        return ep(String.format("%040x", n + 100), "Show S03E0" + n, "x", 1);
    }

    void testSideEndsAtFirstMissingOrChosen() {
        // E5 is the chosen one: before it E4, E3 have the release, E2 has not; after it E6 has, E7 is its own torrent again
        Rows.At at = n -> n == 2 || n == 8 ? null : n == 7 ? ep(A.toUpperCase(), "x", "x", 1) : k(n);
        assert List.copyOf(Rows.side(Rows.before(5), at, A).keySet()).equals(List.of(4, 3));
        assert List.copyOf(Rows.side(Rows.after(5, 9), at, A).keySet()).equals(List.of(6)) : "the chosen hash ends the side";
        assert Rows.after(9, 9).isEmpty() : "nothing aired after the last";
        assert Rows.before(1).isEmpty();
    }

    void testMemoryAsksOnlyWhatIsNotFound() {
        String title = "[Cytox] The Apothecary Diaries S03E09 1080p x265";
        String key = Rows.memoryKey("tt26743760", 3, title);
        assert key.equals(Rows.memoryKey("tt26743760", 3, title.replace("S03E09", "S03E04"))) : "one key for the release";
        assert !key.equals(Rows.memoryKey("tt26743760", 3, title.replace("Cytox", "AnoZu")));
        Map<Integer, Rows.Entry> kept = Map.of(4, k(4), 6, k(6));
        assert Rows.unknown(List.of(8, 7, 6, 5, 4, 3), kept).equals(List.of(8, 7, 5, 3));
        assert Rows.unknown(List.of(1, 2), null).equals(List.of(1, 2));
    }

    // What the app's list is given of a Torrentio row: the tags of its whole title, no exact bytes (its "70 GB" is read by the app)
    void testShownTorrentioRow() throws Exception {
        Releases.Release r = Rows.shown(Rows.entries(streams()).get(0), 0);
        assert r.hash().equals(A) && r.file() == 4 && r.name().equals("Other.mkv") && r.title().equals("Dune.Part.Two.2160p.REMUX.HDR.Atmos.mkv") : r;
        assert r.size().equals("69.35 GB") && r.bytes() == 0 && r.seeders() == 359 && r.peers() == 0 && r.date().isEmpty() && r.tracker().equals("Rutracker") : r;
        assert r.languages().equals(List.of("RU")) && r.badges().equals(List.of("4K", "HDR", "REMUX", "Atmos")) && r.cached() : r;
        Releases.Tags t = r.tags();
        assert t.quality().equals("4K") && t.res().equals("4K") && t.hdr().equals(List.of("HDR")) && t.source().equals("Remux") && t.type().isEmpty() : t;
        assert t.audio().equals(List.of("RU")) && t.sound().equals(List.of("Atmos")) && t.videoCodec().isEmpty() && t.audioCodecs().isEmpty() && !t.pack() : t;
        Releases.Tags hevc = Rows.shown(ep(B, "Dune.2160p.REMUX.HEVC", "RuTor", 1), 0).tags();
        assert hevc.codec().equals("HEVC") && hevc.videoCodec().equals("HEVC") : "no ffprobe: the Video codec filter has the name's";
        assert Rows.shown(ep(B, "Show S01 1080p", "x", 1), 2).tags().pack();
        assert Rows.shown(ep(B, "Show.S01E05.1080p", "x", 1), 7).lacks() && !Rows.shown(ep(B, "Show.S01E05.1080p", "x", 1), 5).lacks();
        assert !Rows.shown(ep(B, "Show.S01E05.1080p", "x", 1), 0).lacks() : "a film asks for no episode";
    }

    // A parser's row: its own fields win (info.quality, ffprobe), as the plugin's toViewItem reads them
    void testShownParserRow() throws Exception {
        Releases.Release r = Rows.shown(Rows.parserEntries(results()).get(0), 2);
        assert r.bytes() == 1.5e9 && r.size().equals("1.40 GB") && r.peers() == 4 && r.date().equals("2024-05-01T12:00:00Z") : r;
        assert r.tracker().equals("rutracker, kinozal") && r.languages().isEmpty() && r.file() == -1 && r.name().isEmpty() && !r.lacks() : r;
        Releases.Tags t = r.tags();
        assert t.quality().equals("1080P") : "info.quality wins, as the plugin writes it: " + t.quality();
        assert t.type().equals("hdr") && t.studios().equals(List.of("LostFilm", "HDRezka")) : t;
        assert t.audioCodecs().equals(List.of("AC3", "EAC3")) && t.videoCodec().equals("h264") && t.codec().equals("AVC") : t;
        assert t.audio().equals(List.of("RU", "EN")) : "the title's, then ffprobe's: " + t.audio();
        assert t.res().equals("1080p") && t.hdr().equals(List.of("HDR")) : t;
    }

    // The app's side, which it keeps to its own package: reached by reflection. answers: a parser's by its query, null: HTTP 500.
    // Jacred and Torrentio are always down.
    private static Object app(String type, java.lang.reflect.InvocationHandler h) throws Exception {
        Class<?> c = Class.forName("local.lampanative." + type);
        return java.lang.reflect.Proxy.newProxyInstance(c.getClassLoader(), new Class<?>[] {c}, h);
    }

    private static void set(Object on, String field, Object value) throws Exception {
        java.lang.reflect.Field f = local.lampanative.Plugin.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(on, value);
    }

    private static List<Releases.Release> found(java.util.function.UnaryOperator<String> answers, List<String> asked, String first, String parsers, int kitsu) throws Exception {
        set(null, "app", app("Plugin$App", (o, m, a) -> {
            if (((String) a[1]).contains("torrentio")) return new local.lampanative.Plugin.Answer(500, Map.of(), new java.io.ByteArrayInputStream(new byte[0]));
            String url = java.net.URLDecoder.decode((String) a[1], "UTF-8"), query = url.substring(url.indexOf("Query=") + 6);
            boolean jacred = url.contains("jacred");
            if (!jacred) asked.add(query);
            String body = jacred ? null : answers.apply(query);
            return new local.lampanative.Plugin.Answer(body == null ? 500 : 200, Map.of(),
                new java.io.ByteArrayInputStream((body == null ? "" : body).getBytes("UTF-8")));
        }));
        Torrents t = new Torrents();
        set(t, "kept", app("Plugin$Options", (o, m, a) -> parsers));
        java.lang.reflect.Constructor<?> c = Releases.Query.class.getDeclaredConstructors()[0];
        c.setAccessible(true);
        return t.find((Releases.Query) c.newInstance("", kitsu, 1, 1, "Odesa", "2026", "", first, "", "", app("Releases$Names", (o, m, a) -> List.of("Одесса"))));
    }

    // no IMDb id: the Kinopoisk id, the original name, the card's; none found is an empty list, no parser answering is a failure
    void testNoImdb() throws Exception {
        String none = "{\"Results\": []}", one = "{\"Results\": [{\"Title\": \"Одесса / Сезон: 1 [2026]\", \"MagnetUri\": \"magnet:?xt=urn:btih:" + A + "\"}]}";
        List<String> asked = new java.util.ArrayList<>();
        assert found(q -> none, asked, "kp5", "1", 0).isEmpty() && asked.equals(List.of("kp5", "Одесса 2026", "Odesa 2026")) : asked;
        asked.clear();
        assert found(q -> q.equals("Одесса 2026") ? one : none, asked, "", "1", 0).size() == 1 && asked.equals(List.of("Одесса 2026")) : asked;
        asked.clear();
        assert found(q -> one, asked, "kp5", "1", 0).size() == 1 && asked.equals(List.of("kp5")) : asked;
        asked.clear();
        assert found(q -> one, asked, "", "", 0).isEmpty() && asked.isEmpty() : "the parsers are off: none, and no failure";
        try {
            found(q -> none, asked, "", "", 42426);
            assert false : "an anime's Kitsu list failed";
        } catch (java.io.IOException e) {
            assert e.getMessage().contains("no IMDb id") : e;
        }
        try {
            found(q -> null, asked, "kp5", "1", 0);
            assert false : "no parser answered";
        } catch (java.io.IOException e) {
            assert e.getMessage().contains("no IMDb id") : e;
        }
    }

    public static void main(String[] args) throws Exception {
        TorrentsTest t = new TorrentsTest();
        int run = 0;
        for (java.lang.reflect.Method m : TorrentsTest.class.getDeclaredMethods()) {
            if (!m.getName().startsWith("test")) continue;
            m.invoke(t);
            run++;
        }
        System.out.println("TorrentsTest passed (" + run + ")");
    }
}
