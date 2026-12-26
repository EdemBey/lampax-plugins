package lampax.anilibriatop;

import java.util.List;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONObject;

/** The parsing of AniLibria.top, moved here with it from the app. */
public final class AniLibriaTopTest {
    private AniLibriaTopTest() {}

    // Real answers of api.anilibria.app, trimmed to the fields the code reads.
    private static final String SEARCH_KIMI = """
        [{"id":6826,"type":{"value":"MOVIE"},"year":2016,"name":{"main":"Твоё имя","english":"Kimi no Na wa","alternative":null}},
         {"id":8292,"type":{"value":"MOVIE"},"year":2018,"name":{"main":"Я хочу съесть твою поджелудочную","english":"Kimi no Suizou wo Tabetai","alternative":null}},
         {"id":8362,"type":{"value":"TV"},"year":2013,"name":{"main":"Город, в котором ты живёшь","english":"Kimi no Iru Machi ","alternative":null}}]""";
    private static final String SEARCH_TODOKE = """
        [{"id":8697,"year":2009,"name":{"main":"Достучаться до тебя","english":"Kimi ni Todoke","alternative":null}},
         {"id":9650,"year":2011,"name":{"main":"Достучаться до тебя 2","english":"Kimi ni Todoke 2nd Season","alternative":"дотянуться"}}]""";
    private static final String BEBOP = """
        {"id":8443,"type":{"value":"TV"},"year":1998,"is_blocked_by_geo":false,"is_blocked_by_copyrights":false,"episodes":[
         {"name":"Блюз малых планет","ordinal":1,"hls_480":"https://cache.libria.fun/videos/media/ts/8443/1/480/a.m3u8?x=1","hls_720":"https://cache.libria.fun/videos/media/ts/8443/1/720/b.m3u8?x=1","hls_1080":"https://cache.libria.fun/videos/media/ts/8443/1/1080/c.m3u8?x=1"},
         {"name":"Звёздный путь","ordinal":2,"hls_480":"https://cache.libria.fun/videos/media/ts/8443/2/480/d.m3u8","hls_720":"https://cache.libria.fun/videos/media/ts/8443/2/720/e.m3u8","hls_1080":null}]}""";
    private static final String KIMI_MOVIE = """
        {"id":6826,"type":{"value":"MOVIE"},"year":2016,"is_blocked_by_geo":false,"is_blocked_by_copyrights":false,"episodes":[
         {"name":null,"ordinal":1,"hls_480":"https://cache.libria.fun/videos/media/ts/6826/1/480/f.m3u8","hls_720":"https://cache.libria.fun/videos/media/ts/6826/1/720/g.m3u8","hls_1080":null}]}""";

    private static void testRequests() {
        assert Rows.searchUrl("Твоё имя").equals("https://api.anilibria.app/api/v1/app/search/releases?query=%D0%A2%D0%B2%D0%BE%D1%91%20%D0%B8%D0%BC%D1%8F");
        assert Rows.releaseUrl(8443).equals("https://api.anilibria.app/api/v1/anime/releases/8443");
    }

    private static void testNormalizeIsThePlugins() {
        assert Rows.norm("  Ёлка: Kimi-no  Na wa! ").equals("елка kimi-no na wa");
        assert Rows.norm("a–b").equals("a-b");
    }

    private static void testPickByOriginalAndShownTitle() {
        JSONArray kimi = new JSONArray(SEARCH_KIMI);
        assert Rows.pick(kimi, List.of("Kimi no Na wa"), "Твоё имя", 2016).optInt("id") == 6826;
        // the shown title alone, year a year off
        assert Rows.pick(kimi, List.of(), "Твоё имя", 2017).optInt("id") == 6826;
        // nothing of the answer names the card: no guess
        assert Rows.pick(kimi, List.of("Attack on Titan"), "Атака титанов", 2013) == null;
        // "Kimi ni Todoke" is contained in the 2nd season's name too: the equal name and the year decide
        JSONArray todoke = new JSONArray(SEARCH_TODOKE);
        assert Rows.pick(todoke, List.of("Kimi ni Todoke"), "Достучаться до тебя", 2009).optInt("id") == 8697;
        assert Rows.pick(todoke, List.of("Kimi ni Todoke 2nd Season"), "Достучаться до тебя 2", 2011).optInt("id") == 9650;
        // two releases left with equal names and the same year: the plugin lists them, the app gives none
        JSONArray twins = new JSONArray("[{\"id\":1,\"year\":2020,\"name\":{\"main\":\"Тест\"}},{\"id\":2,\"year\":2020,\"name\":{\"main\":\"Тест\"}}]");
        assert Rows.pick(twins, List.of(), "Тест", 2020) == null;
        // a year far off: not the same anime
        assert Rows.pick(todoke, List.of("Kimi ni Todoke"), "Достучаться до тебя", 2022) == null;
    }

    private static void testQualitiesBestFirst() {
        JSONObject bebop = new JSONObject(BEBOP);
        JSONObject one = Rows.episode(bebop, 1, 1);
        List<Plugin.Track> q = Rows.qualities(one);
        assert q.size() == 3 && q.get(0).label().equals("1080p") && q.get(2).label().equals("480p") : q;
        // 1080 is null on the second one: two qualities
        assert Rows.qualities(Rows.episode(bebop, 1, 2)).size() == 2;
    }

    private static void testEpisodeByOrdinalAndFilms() {
        JSONObject bebop = new JSONObject(BEBOP);
        assert Rows.episode(bebop, 1, 2).optString("name").startsWith("Звёзд");
        assert Rows.episode(bebop, 1, 9) == null;
        // a film of the app against a series release: its first episode
        assert Rows.episode(bebop, 0, 0).optInt("ordinal") == 1;
        // a one-episode series release is not episode 5
        assert Rows.episode(new JSONObject("{\"type\":{\"value\":\"TV\"},\"episodes\":[{\"ordinal\":1}]}"), 1, 5) == null;
        // a movie release: its one episode whatever the numbers
        assert Rows.episode(new JSONObject(KIMI_MOVIE), 1, 5).optInt("ordinal") == 1;
    }

    private static void testALaterSeasonOnlyFromItsOwnRelease() {
        // AniLibria numbers each season's release from 1: season 2 episode 10 is not the first release's 10th (the owner's
        // report, 2026-12-09, «О моём перерождении в меч» S2E10 played S1E10)
        String eps = ",\"type\":{\"value\":\"TV\"},\"episodes\":[{\"ordinal\":10}]}";
        JSONObject first = new JSONObject("{\"name\":{\"main\":\"О моём перерождении в меч\",\"english\":\"Tensei shitara Ken deshita\",\"alternative\":null}" + eps);
        JSONObject second = new JSONObject("{\"name\":{\"main\":\"О моём перерождении в меч 2\",\"english\":\"Tensei shitara Ken deshita 2nd Season\",\"alternative\":null}" + eps);
        JSONObject roman = new JSONObject("{\"name\":{\"main\":\"Сага II\",\"english\":null,\"alternative\":null}" + eps);
        assert Rows.episode(first, 1, 10) != null && Rows.episode(first, 2, 10) == null;
        assert Rows.episode(second, 2, 10) != null && Rows.episode(second, 3, 10) == null;
        assert Rows.episode(roman, 2, 10) != null;
        // a release with no names at all says nothing of its season
        assert Rows.episode(new JSONObject(BEBOP), 2, 1) == null;
    }

    private static void testItemsAQualityOneVoice() {
        List<Plugin.Item> rows = Rows.items(Rows.episode(new JSONObject(BEBOP), 1, 1));
        assert rows.size() == 3 && rows.get(0).quality().equals("1080p") && rows.get(0).voice().equals("AniLibria");
        assert rows.get(1).url().contains("/720/");
        assert Rows.items(null).isEmpty();
    }

    // The candidates keep the built-in's keys (the release id), so a title chosen before is found again.
    private static void testChoices() {
        List<Plugin.Choice> c = Rows.choices(new JSONArray(SEARCH_KIMI));
        assert c.size() == 3 && c.get(0).id().equals("6826") && c.get(0).title().equals("Твоё имя") && c.get(0).original().equals("Kimi no Na wa");
        assert c.get(0).year().equals("2016") && c.get(0).seasons() == 0;
        assert c.get(0).episodes() == 0 : "a movie shows no episode count";
        assert c.get(2).id().equals("8362");
        assert Rows.choices(new JSONArray("[{\"id\":5,\"type\":{\"value\":\"TV\"},\"episodes_total\":12,\"name\":{\"main\":\"Т\"}}]")).get(0).episodes() == 12;
    }

    private static void testBlocked() {
        assert Rows.blocked(new JSONObject("{\"is_blocked_by_geo\":true}")) == Rows.BLOCKED_GEO;
        assert Rows.blocked(new JSONObject("{\"is_blocked_by_copyrights\":true}")) == Rows.BLOCKED_COPYRIGHT;
        assert Rows.blocked(new JSONObject(BEBOP)) == null;
    }

    // A release whose english name is an alternative title of the card, not its single original, is the release.
    private static void testPickByAnAlternativeTitle() {
        JSONArray items = new JSONArray("[{\"id\":7,\"year\":2020,\"name\":{\"main\":\"Вымысел\",\"english\":\"Made Up\",\"alternative\":null}}]");
        assert Rows.pick(items, List.of("Nope"), "Нет", 2020) == null;
        assert Rows.pick(items, List.of("Nope", "Made Up"), "Нет", 2020).optInt("id") == 7;
    }

    public static void main(String[] args) {
        testRequests();
        testNormalizeIsThePlugins();
        testPickByOriginalAndShownTitle();
        testQualitiesBestFirst();
        testEpisodeByOrdinalAndFilms();
        testALaterSeasonOnlyFromItsOwnRelease();
        testItemsAQualityOneVoice();
        testChoices();
        testBlocked();
        testPickByAnAlternativeTitle();
        System.out.println("AniLibriaTopTest passed");
    }
}
