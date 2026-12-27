package lampax.kodik;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONObject;

/** The parsing of Kodik and its franchise merge, moved here with the plugin from the app. */
public final class KodikTest {
    private KodikTest() {}

    // Shapes of kodik-api.com's /search answers (with_episodes=true), trimmed to the fields the code reads; made-up ids.
    private static final String SERIES = """
        [{"id":"serial-1-aa","title":"Тест","title_orig":"Test","year":2020,"imdb_id":"tt0000001","kinopoisk_id":"111","shikimori_id":"900",
          "quality":"WEB-DL 720p","translation":{"id":610,"title":"AniLibria"},"link":"//kodik.info/serial/1/aa/720p",
          "seasons":{"1":{"link":"//kodik.info/season/1","episodes":{"1":"//kodik.info/seria/11/a/720p","2":"//kodik.info/seria/12/a/720p"}}}},
         {"id":"serial-1-bb","title":"Тест","title_orig":"Test","year":2020,"imdb_id":"tt0000001","kinopoisk_id":"111","shikimori_id":"900",
          "quality":"BDRip 720p","translation":{"id":609,"title":"AniDub"},"link":"//kodik.info/serial/1/bb/720p",
          "seasons":{"1":{"episodes":{"1":"//kodik.info/seria/21/b/720p"}},"2":{"episodes":{"1":"//kodik.info/seria/22/b/720p"}}}},
         {"id":"serial-1-cc","title":"Тест","title_orig":"Test","year":2020,"imdb_id":"tt0000001","kinopoisk_id":"111","shikimori_id":"900",
          "quality":"WEB-DL 720p","translation":{"id":610,"title":"AniLibria"},"link":"//kodik.info/serial/1/cc/480p",
          "seasons":{"1":{"episodes":{"1":"//kodik.info/seria/31/c/480p"}}}},
         {"id":"serial-2-dd","title":"Другое","title_orig":"Other","year":2011,"imdb_id":"tt0000002","shikimori_id":"901",
          "translation":{"id":610,"title":"AniLibria"},"link":"//kodik.info/serial/2/dd/720p","seasons":{"1":{"episodes":{"1":"//kodik.info/seria/41/d/720p"}}}}]""";
    private static final String MOVIES = """
        [{"id":"movie-3-ee","title":"Фильм","title_orig":"Film","year":2015,"imdb_id":"tt0000003","kinopoisk_id":"333","quality":"BDRip 1080p",
          "translation":{"id":1,"title":"Дубляж"},"link":"//kodik.info/video/3/e/720p"},
         {"id":"movie-3-ff","title":"Фильм","title_orig":"Film","year":2015,"imdb_id":"tt0000003","kinopoisk_id":"333",
          "translation":{"id":2,"title":"Original"},"link":"//kodik.info/video/3/f/720p"}]""";
    private static final String PAGE = "<html><script>\nvar urlParams = '{\"d\":\"x.example\",\"d_sign\":\"s1\",\"pd\":\"kodik.info\",\"pd_sign\":\"s2\",\"ref\":\"\",\"ref_sign\":\"s3\"}';\n"
        + "videoInfo.type = 'seria';\nvideoInfo.hash = 'abc123';\nvideoInfo.id = '777';\n</script>\n"
        + "<script type=\"text/javascript\" src=\"/assets/js/app.player_single.0123abcd.js\"></script></html>";

    // The inverse of decode, written apart from it: base64, then every letter moves 18 back.
    private static String encode(String plain) {
        String b = java.util.Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.ISO_8859_1));
        StringBuilder out = new StringBuilder();
        for (char x : b.toCharArray()) {
            if (x >= 'a' && x <= 'z') out.append((char) ('a' + (x - 'a' + 8) % 26));
            else if (x >= 'A' && x <= 'Z') out.append((char) ('A' + (x - 'A' + 8) % 26));
            else out.append(x);
        }
        return out.toString();
    }

    private static void testRequests() {
        assert Rows.byIdUrl("T", 0, "tt1").equals("https://kodik-api.com/search?token=T&limit=100&imdb_id=tt1");
        assert Rows.byIdUrl("T", 5, "tt1").equals("https://kodik-api.com/search?token=T&limit=100&kinopoisk_id=5");
        assert Rows.byIdUrl("T", 0, "").isEmpty();
        assert Rows.byShikimoriUrl("T", "40031").equals("https://kodik-api.com/search?token=T&limit=100&shikimori_id=40031");
        assert Rows.byShikimoriUrl("T", "").isEmpty() && Rows.byShikimoriUrl("T", "x1").isEmpty();
        assert Rows.byTitleUrl("T", "Тест 1").equals("https://kodik-api.com/search?token=T&limit=100&translation_type=voice&title=%D0%A2%D0%B5%D1%81%D1%82%201");
        JSONObject media = new JSONArray(SERIES).optJSONObject(0);
        assert Rows.detailUrl("T", media).equals("https://kodik-api.com/search?token=T&limit=100&with_episodes=true&shikimori_id=900");
        assert Rows.detailUrl("T", new JSONArray(MOVIES).optJSONObject(0)).endsWith("&kinopoisk_id=333");
    }

    private static void testLongestWord() {
        assert Rows.longestWord("Атака титанов: Финал").equals("титанов");
        assert Rows.longestWord("Тест").isEmpty();
    }

    private static void testPickByIdAndTitle() {
        JSONArray all = new JSONArray(SERIES);
        Rows.Pick p = Rows.pick(all, "tt0000001", 0, List.of(), "x", 2020);
        assert p.media() != null && p.media().optString("id").equals("serial-1-aa");
        p = Rows.pick(all, "", 0, List.of("Test"), "Тест", 2021);
        assert p.media() != null && p.media().optString("title").equals("Тест");
        p = Rows.pick(all, "", 0, List.of("Test"), "Тест", 2023);
        assert p.media() == null && p.similars();
        p = Rows.pick(all, "", 0, List.of(), "т", 0);
        assert p.media() == null && p.similars();
        p = Rows.pick(all, "tt9", 0, List.of("Nope"), "Нет", 2020);
        assert p.media() == null && !p.similars();
        Rows.Pick any = Rows.orAll(p, all);
        assert any.media() == null && any.left().size() == 2 : any.left().size();
        assert Rows.orAll(Rows.pick(all, "tt0000001", 0, List.of(), "x", 2020), all).media() != null;
        assert !Rows.orAll(p, new JSONArray()).similars();
        assert Rows.pick(new JSONArray(), "tt1", 0, List.of(), "a", 0).media() == null;
    }

    private static void testCandidatesKeepKeysAndHandle() {
        JSONArray all = new JSONArray(SERIES);
        Rows.Pick got = Rows.pick(all, "", 0, List.of("Test"), "Тест", 2023);
        Map<String, JSONObject> media = new java.util.HashMap<>();
        List<Plugin.Choice> c = Rows.candidates(got.left(), media);
        assert c.size() == 1 : c;
        // id is the Kinopoisk id, else the IMDb id, else "" (the saved key then falls back to title/year as built in)
        assert c.get(0).id().equals("111") && c.get(0).title().equals("Тест") && c.get(0).original().equals("Test");
        assert c.get(0).year().equals("2020") && c.get(0).key() == null && c.get(0).episodes() == 0 : c.get(0);
        assert c.get(0).data() != null && media.get(c.get(0).data()) != null : c.get(0).data();
    }

    private static void testEpisodeZero() {
        JSONObject c = new JSONObject("{\"translation\":{\"id\":1,\"title\":\"AniDub\"},\"quality\":\"WEB-DL 720p\","
            + "\"seasons\":{\"1\":{\"episodes\":{\"0\":\"//kodik.info/seria/0\",\"1\":\"//kodik.info/seria/1\"}}}}");
        List<Plugin.Item> rows = Rows.zero(List.of(c), 1, "Тест");
        assert rows.size() == 1 && rows.get(0).url().equals("//kodik.info/seria/0") : rows;
        List<JSONObject> items = Rows.ofTitle(new JSONArray(SERIES), new JSONObject().put("title", "Тест"));
        assert Rows.zero(items, 1, "Тест").isEmpty();
    }

    private static void testSeriesRowsAVoiceEach() {
        List<JSONObject> items = Rows.ofTitle(new JSONArray(SERIES), new JSONObject().put("title", "Тест"));
        assert items.size() == 3;
        assert Rows.seasonIds(items).equals(List.of("1", "2"));
        List<Plugin.Item> rows = Rows.rows(items, 1, 1, "Тест");
        assert rows.size() == 2;
        assert rows.get(0).voice().equals("AniLibria") && rows.get(0).quality().equals("WEB-DL 720p");
        assert rows.get(0).url().equals("//kodik.info/seria/11/a/720p") && rows.get(0).title().equals("Тест");
        assert rows.get(1).voice().equals("AniDub") && rows.get(1).url().equals("//kodik.info/seria/21/b/720p");
        rows = Rows.rows(items, 1, 2, "Тест");
        assert rows.size() == 1 && rows.get(0).voice().equals("AniLibria");
        assert Rows.rows(items, 2, 1, "Тест").size() == 1;
        assert Rows.rows(items, 3, 1, "Тест").isEmpty();
        List<JSONObject> one = Rows.ofTitle(new JSONArray(SERIES), new JSONObject().put("title", "Другое"));
        assert Rows.rows(one, 1, 1, "Другое").size() == 1;
        assert Rows.rows(one, 5, 1, "Другое").isEmpty();
        assert Rows.rows(items, 0, 0, "Тест").size() == 2;
        // skip ids: the row's shikimori id from the item its link belongs to
        assert Rows.shikimoriOf(items, "//kodik.info/seria/21/b/720p").equals("900");
    }

    private static void testFilmRowsEveryVoice() {
        List<JSONObject> items = Rows.ofTitle(new JSONArray(MOVIES), new JSONObject().put("title", "Фильм"));
        List<Plugin.Item> rows = Rows.rows(items, 0, 0, "Фильм");
        assert rows.size() == 2;
        assert rows.get(0).voice().equals("Дубляж") && rows.get(0).quality().equals("BDRip 1080p");
        assert rows.get(1).quality().equals("360p ~ 1080p");
    }

    private static void testPlayerPage() {
        Rows.Page p = Rows.page(PAGE);
        assert p != null && p.playerPath().equals("/assets/js/app.player_single.0123abcd.js");
        assert p.post().equals("d=x.example&d_sign=s1&pd=kodik.info&pd_sign=s2&ref=&ref_sign=s3&bad_user=true&cdn_is_working=true"
            + "&type=seria&hash=abc123&id=777&info=%7B%7D");
        assert Rows.page("<html>no player</html>") == null;
        assert Rows.page(PAGE.replace("{\"d\"", "{{")) == null;
        String js = "$.ajax({type: \"POST\", url: atob(\"" + java.util.Base64.getEncoder().encodeToString("/ftor".getBytes()) + "\"), cache: !1";
        assert "/ftor".equals(Rows.linksPath(js));
        assert Rows.linksPath(js.replace("L2Z0b3I=", "aHR0cDovL3g=")) == null;
        assert Rows.linksPath("nothing") == null;
    }

    private static void testOriginAndProtocol() {
        assert Rows.https("//kodik.info/seria/1/a/720p").equals("https://kodik.info/seria/1/a/720p");
        assert Rows.origin("//kodik.info/seria/1/a/720p").equals("https://kodik.info");
        assert Rows.origin("https://kodikplayer.com/video/1").equals("https://kodikplayer.com");
        assert Rows.origin("nonsense").equals("https://kodikplayer.com");
    }

    private static void testDecodeIsThePlugins() {
        String url = "//cdn.example/path/720.mp4:hls:manifest.m3u8";
        assert Rows.decode(encode(url)).equals(url);
        assert Rows.decode("https://x/y.m3u8").equals("https://x/y.m3u8");
        assert Rows.decode("//x/y").equals("//x/y");
        assert Rows.decode("!!!").isEmpty();
    }

    // Our base64 matches java.util.Base64 on what Kodik sends (standard alphabet, padding or not) and refuses bad input.
    private static void testBase64MatchesJava() {
        for (String s : new String[] {"", "ab", "abc", "abcd", "aGVsbG8=", "aGVsbG8", "L2Z0b3I="}) {
            byte[] want = java.util.Base64.getDecoder().decode(s);
            assert java.util.Arrays.equals(Rows.base64(s), want) : s;
        }
        for (String bad : new String[] {"a", "!!!", "a=bc", "===="}) {
            boolean threw = false;
            try {
                Rows.base64(bad);
            } catch (IllegalArgumentException e) {
                threw = true;
            }
            assert threw : bad;
        }
    }

    private static void testRealHunterXHunterShape() {
        JSONArray r = new JSONArray("""
            [{"id":"serial-10486","type":"anime-serial","link":"//kodikplayer.com/serial/10486/98882b0efd93af68c3a683a935abe87/720p",
              "title":"Охотник х Охотник [ТВ-2]","title_orig":"Hunter x Hunter","other_title":"Охотник х Охотник / Охотник х Охотник (2011) / Hunter x Hunter (2011)",
              "translation":{"id":608,"title":"Ancord","type":"voice"},"year":2011,"kinopoisk_id":"647602","imdb_id":"tt2098220","shikimori_id":"11061",
              "quality":"HDTVRip 720p","seasons":{"2":{"link":"//kodikplayer.com/season/37380/c2f","episodes":{"1":"//kodikplayer.com/seria/283239/582f93970b237b069b1d78ce3e10ea32/720p"}}}}]""");
        Rows.Pick p = Rows.pick(r, "tt2098220", 647602, List.of("Hunter x Hunter"), "Hunter x Hunter", 2011);
        assert p.media() != null;
        List<Plugin.Item> rows = Rows.rows(Rows.ofTitle(r, p.media()), 1, 1, "Hunter x Hunter");
        assert rows.size() == 1 && rows.get(0).voice().equals("Ancord") && rows.get(0).quality().equals("HDTVRip 720p");
        assert Rows.pick(r, "", 0, List.of("Hunter x Hunter"), "Hunter x Hunter", 2011).media() != null;
    }

    private static void testQualitiesBestFirst() {
        JSONObject links = new JSONObject()
            .put("360", new JSONArray().put(new JSONObject().put("src", encode("//cdn.example/360.mp4:hls:manifest.m3u8"))))
            .put("720", new JSONArray().put(new JSONObject().put("src", encode("//cdn.example/720.mp4:hls:manifest.m3u8"))))
            .put("480", new JSONArray().put(new JSONObject().put("src", "https://cdn.example/480.m3u8")))
            .put("x", new JSONArray().put(new JSONObject().put("src", "")));
        List<Plugin.Track> qs = Rows.qualities(links);
        assert qs.size() == 3;
        assert qs.get(0).label().equals("720p") && qs.get(0).url().equals("https://cdn.example/720.mp4:hls:manifest.m3u8");
        assert qs.get(1).label().equals("480p") && qs.get(2).label().equals("360p");
        assert Rows.qualities(null).isEmpty();
        assert Rows.hls("https://c/a/manifest.m3u8").equals("https://c/a/manifest.m3u8?");
        assert Rows.hls("https://c/a/manifest.m3u8?x=1").equals("https://c/a/manifest.m3u8?x=1");
    }

    private static void testOnlyHttpsKodikHostsAndHttpLinks() {
        assert Rows.trusted("https://kodik.info/seria/1/x/720p") && Rows.trusted("https://kodikplayer.com/a");
        assert !Rows.trusted("http://kodik.info/a") && !Rows.trusted("https://evil.com/a");
        assert !Rows.trusted("https://kodik.info@evil.com/a") && !Rows.trusted("https://kodik.info:99/a");
        JSONObject links = new JSONObject().put("720", new JSONArray().put(new JSONObject().put("src", "file:///data/x")))
            .put("480", new JSONArray().put(new JSONObject().put("src", "content://x/y")));
        assert Rows.qualities(links).isEmpty();
    }

    private static void testPickByAnAlternativeTitle() {
        JSONArray all = new JSONArray("[{\"id\":\"movie-9-x\",\"kinopoisk_id\":\"9\",\"title\":\"Вымысел\",\"title_orig\":\"Made Up\",\"other_title\":\"\",\"year\":2010}]");
        assert Rows.pick(all, "", 0, List.of("Nope"), "Нет", 2010).media() == null;
        assert Rows.pick(all, "", 0, List.of("Nope", "Made Up"), "Нет", 2010).media() != null;
    }

    private static void testMissedIdListsCandidatesInsteadOfAutoPicking() {
        JSONArray all = new JSONArray("""
            [{"id":"serial-1","title":"Подмена","title_orig":"Switched","year":2018,"kinopoisk_id":"1179565","imdb_id":"tt8747882"},
             {"id":"serial-2","title":"Подмена","title_orig":"Daerisuneung","year":2026,"kinopoisk_id":"9825647","imdb_id":"tt50164002"}]""");
        Rows.Pick byKp = Rows.pick(all, "tt21952924", 14655108, List.of("Самозванка", "Phony"), "Подмена", 2026);
        assert byKp.media() == null && byKp.similars() && byKp.left().size() == 2 : byKp;
    }

    // ---- Parts: mergeParts and the franchise helpers (KodikPartsTest) ----

    private static JSONObject eps(int n, String base) {
        JSONObject o = new JSONObject();
        for (int i = 1; i <= n; i++) o.put(String.valueOf(i), "L" + base + "_" + i);
        return o;
    }

    private static JSONObject seasons(Object... kv) {
        JSONObject r = new JSONObject();
        for (int i = 0; i < kv.length; i += 2) r.put(String.valueOf(kv[i]), new JSONObject().put("episodes", (JSONObject) kv[i + 1]));
        return r;
    }

    private static JSONObject row(long id, String title, int tr, JSONObject seasons, String link) {
        JSONObject o = new JSONObject().put("id", "r" + id + tr).put("title", title).put("shikimori_id", id)
            .put("translation", new JSONObject().put("id", tr).put("title", "V" + tr));
        if (link == null) o.put("link", "//k/" + id + "/" + tr);
        else if (!link.isEmpty()) o.put("link", link);
        if (seasons != null) o.put("seasons", seasons);
        return o;
    }

    private static Parts.Fetched part(long id, JSONObject... rows) {
        return new Parts.Fetched(id, List.of(rows));
    }

    private static String titles(Parts.Merged m) {
        StringBuilder b = new StringBuilder();
        for (Parts.Season s : m.seasons()) {
            b.append(s.id()).append('=').append(s.title()).append(s.single() ? "!single" : "").append(s.kodikKey() == null ? "" : "[" + s.kodikKey() + "]").append(';');
        }
        return b.toString();
    }

    private static String items(Parts.Merged m) {
        StringBuilder b = new StringBuilder();
        for (JSONObject i : m.items()) {
            b.append(i.getLong("shikimori_id")).append('/').append(i.getJSONObject("translation").getInt("id")).append(':');
            JSONObject s = i.getJSONObject("seasons");
            Map<Integer, String> sorted = new java.util.TreeMap<>();
            for (String k : s.keySet()) {
                JSONObject e = s.getJSONObject(k).getJSONObject("episodes");
                Map<Integer, String> links = new java.util.TreeMap<>();
                for (String ek : e.keySet()) links.put(Integer.parseInt(ek), e.getString(ek));
                sorted.put(Integer.parseInt(k), k + links.values());
            }
            b.append(sorted.values()).append(' ');
        }
        return b.toString().trim();
    }

    private static void testMergeFranchise() throws Exception {
        Parts.Merged m = Parts.merge(List.of(
            part(100, row(100, "A", 1, seasons(1, eps(3, "a1")), null), row(100, "A", 2, seasons(1, eps(2, "a2")), null)),
            part(200, row(200, "B", 1, seasons(1, eps(2, "b1"), 2, eps(2, "b2")), null)),
            part(300, row(300, "C", 1, null, null))), 1, 200, "SEL");
        assert titles(m).equals("1=A;2=B / 1[1];3=B / 2[2];4=C!single;") : titles(m);
        assert items(m).equals("100/1:[1[La1_1, La1_2, La1_3]] 100/2:[1[La2_1, La2_2]] 200/1:[2[Lb1_1, Lb1_2], 3[Lb2_1, Lb2_2]] 300/1:[4[//k/300/1]]") : items(m);
        assert m.choice() == 2;
    }

    private static void testMergeAbsentPart() throws Exception {
        Parts.Merged m = Parts.merge(List.of(
            part(100, row(100, "A", 1, seasons(1, eps(3, "a")), null)),
            new Parts.Fetched(200, List.of()),
            part(300, row(300, "C", 1, seasons(0, eps(1, "c0"), 1, eps(2, "c")), null))), 1, 200, "SEL");
        assert titles(m).equals("1=A;2=C / 0[0];3=C / 1[1];") : titles(m);
        assert items(m).equals("100/1:[1[La_1, La_2, La_3]] 300/1:[2[Lc0_1], 3[Lc_1, Lc_2]]") : items(m);
        assert m.choice() == 1;
        Parts.Merged last = Parts.merge(List.of(
            part(100, row(100, "A", 1, seasons(1, eps(3, "a")), null)),
            part(200, row(200, "B", 1, seasons(1, eps(3, "b")), null)),
            new Parts.Fetched(300, List.of())), 2, 300, "SEL");
        assert titles(last).equals("1=A;2=B;") && last.choice() == 1;
    }

    private static void testMergeSkipsAndSingles() throws Exception {
        Parts.Merged m = Parts.merge(List.of(
            part(100, row(100, "A", 1, seasons(1, eps(3, "a")), ""), row(100, "A", 2, seasons(1, eps(1, "a2")), null)),
            part(100, row(100, "A", 3, seasons(1, eps(3, "again")), null)),
            part(0, row(0, "Z", 1, seasons(1, eps(1, "z")), null)),
            part(400, row(400, "", 1, seasons(1, new JSONObject()), null))), -1, 0, "SEL");
        assert titles(m).equals("1=A;2=SEL!single;") : titles(m);
        assert items(m).equals("100/2:[1[La2_1]] 400/1:[2[//k/400/1]]") : items(m);
        assert m.choice() == 0;
        assert titles(Parts.merge(List.of(part(100, row(100, "A", 1, seasons(0, eps(2, "z")), null))), 0, 100, "SEL")).equals("1=A;");
        Parts.Merged u = Parts.merge(List.of(part(100, row(100, "A", 1, null, null), row(100, "A", 2, seasons(2, eps(2, "x"), 10, eps(1, "y")), null))), 0, 100, "SEL");
        assert titles(u).equals("1=A / 2[2];2=A / 10[10];") && items(u).equals("100/2:[1[Lx_1, Lx_2], 2[Ly_1]]") && u.choice() == 1 : titles(u) + items(u);
        assert Parts.merge(List.of(new Parts.Fetched(100, List.of()), part(200, row(200, "B", 1, null, ""))), 0, 100, "SEL") == null;
    }

    private static void testModesAndVoices() throws Exception {
        assert Parts.mode(false, true, 1, 200) == Parts.Mode.SINGLE;
        assert Parts.mode(false, true, -1, 0) == Parts.Mode.MERGED && Parts.mode(false, true, 0, 0) == Parts.Mode.MERGED;
        assert Parts.mode(true, true, 1, 200) == Parts.Mode.USUAL && Parts.mode(false, false, 1, 200) == Parts.Mode.SINGLE;
        assert Parts.mode(false, false, -1, 0) == Parts.Mode.USUAL;
        assert Parts.preselectId(200, 7) == 200 && Parts.preselectId(0, 7) == 7 && Parts.preselectId(0, 0) == 0;
        List<Parts.Fetched> all = List.of(part(100, row(100, "A", 1, null, null)), new Parts.Fetched(200, List.of()), part(300, row(300, "C", 1, null, null)));
        assert Parts.neighbour(all, 1, 3) == 2;
        assert Parts.neighbour(all, 2, 3) == 2;
        assert Parts.neighbour(List.of(all.get(0), all.get(1), new Parts.Fetched(300, List.of())), 1, 3) == 0;
        assert Parts.neighbour(List.of(new Parts.Fetched(100, List.of()), new Parts.Fetched(200, List.of())), 1, 2) == -1;
        assert Parts.neighbour(all, 1, 2) == 0;
        Parts.Merged m = Parts.merge(List.of(
            part(100, row(100, "A", 1, seasons(1, eps(12, "a")), null)),
            part(200, row(200, "B", 1, seasons(1, eps(12, "b1")), null), row(200, "B", 2, seasons(1, eps(10, "b2")), null)),
            part(300, row(300, "C", 1, null, null))), 1, 200, "SEL");
        assert Parts.voices(m, 2).size() == 2 && Parts.filtred(m, 2, "2").size() == 10 && Parts.filtred(m, 2, "2").get(0).src().equals("shiki:200");
        assert Parts.list(new JSONArray("[{\"a\":1},5,{\"b\":2}]")).size() == 2;
    }

    public static void main(String[] args) throws Exception {
        testRequests();
        testLongestWord();
        testPickByIdAndTitle();
        testCandidatesKeepKeysAndHandle();
        testEpisodeZero();
        testSeriesRowsAVoiceEach();
        testFilmRowsEveryVoice();
        testPlayerPage();
        testOriginAndProtocol();
        testDecodeIsThePlugins();
        testBase64MatchesJava();
        testRealHunterXHunterShape();
        testQualitiesBestFirst();
        testOnlyHttpsKodikHostsAndHttpLinks();
        testPickByAnAlternativeTitle();
        testMissedIdListsCandidatesInsteadOfAutoPicking();
        testMergeFranchise();
        testMergeAbsentPart();
        testMergeSkipsAndSingles();
        testModesAndVoices();
        System.out.println("KodikTest passed");
    }
}
