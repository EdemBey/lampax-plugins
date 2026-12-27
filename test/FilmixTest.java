package lampax.filmix;

import java.util.List;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONObject;

/** The parsing of Filmix, moved here with it from the app. */
public final class FilmixTest {
    private FilmixTest() {}

    // Real answers of filmixapp.cyou (free tier), trimmed; the mirror's /s/ path is a stand-in.
    private static final String SEARCH_BB = """
        [{"id":55672,"title":"Во все тяжкие","original_title":"La calda vita","year":1964,"alt_name":"vo-vse-tyazhkie-1963"},
         {"id":117201,"title":"Во все тяжкие","original_title":"Breaking Bad: The Movie","year":2017,"alt_name":"vo-vse-tyazhkie-gs-2017"},
         {"id":7880,"title":"Во все тяжкие","original_title":"Breaking Bad","year":2008,"alt_name":"vo-vse-tyazhkie-2013"}]""";
    private static final String SEARCH_INTERSTELLAR = """
        [{"id":81482,"title":"Интерстеллар","original_title":"Interstellar","year":2014,"alt_name":"intersctellar-2014"},
         {"id":140499,"title":"Интерстеллар: блуждающие земляне","original_title":"Xingji Liulang","year":2019,"alt_name":"interstellar-bluzhdauschie-zemliane-2019"},
         {"id":97838,"title":"Наука «Интерстеллар»","original_title":"The Science of Interstellar","year":2014,"alt_name":"nauka-interstellar-the-science-of-interstellar-2014"}]""";
    // The site's suggestions name the original as original_name and may omit the year's field.
    private static final String SUGGEST = """
        [{"id":81482,"title":"Интерстеллар","original_name":"Interstellar","alt_name":"intersctellar-2014"}]""";
    private static final String FILM = """
        {"player_links":{"movie":[
         {"link":"https://chache08.werkecdn.me/s/HASH/uhd_018/Interstellar.2014.BDRip.2160p.SDR.dub.rus_[2160,1440,1080,720,480,].mp4","translation":"Дубляж [Rus, 4K, SDR]","wd":null},
         {"link":"https://nl221.werkecdn.me/s/HASH/hd_ukr/Interstellar.2014.IMAX.1080p.dub.ukr.postmodern_[,1440,1080,720,480,].mp4","translation":"Дубляж [1080+, Ukr, Postmodern]","wd":null},
         {"link":"https://nl104.cdnsqu.com/s/HASH/hdr_018/Interstellar.2014.BDRip.2160p.HDR.ukr.ru_[2160,,,,,].mp4","translation":"Дубляж [HDR10+, 4K, +UA]","wd":null}],
         "playlist":[],"trailer":[]}}""";
    private static final String SERIES = """
        {"player_links":{"movie":[],"playlist":{"1":{
          "Дубляж [1080, Rus]":{"1":{"link":"https://nl104.cdnsqu.com/s/HASH/breaking.bad.2008.dub.rus-nf20/s01e01_%s.mp4?vs4-origin","qualities":[1080,480,720]},
                                "2":{"link":"https://nl104.cdnsqu.com/s/HASH/breaking.bad.2008.dub.rus-nf20/s01e02_%s.mp4?vs4-origin","qualities":[1080,480,720]}},
          "LostFilm":{"1":{"link":"https://nl215.werkecdn.me/s/HASH/breaking.bad.2008.lostfilm/s01e01_%s.mp4","qualities":[1080,1440,480,720]},
                      "2":{"link":"https://nl215.werkecdn.me/s/HASH/breaking.bad.2008.lostfilm/s01e02_%s.mp4","qualities":[1080,1440,480,720]}}},
         "2":{"LostFilm":{"1":{"link":"https://nl215.werkecdn.me/s/HASH/bb/s02e01_%s.mp4","qualities":[1080,480,720]}}}}}}""";
    // Ids that are no numbers: the number is in the file's name (s02e05_), else the order.
    private static final String ODD = """
        {"player_links":{"playlist":{"x":{"Voice":{"y":{"link":"//cdn.example/s/HASH/a/s02e05_%s.mp4","qualities":[720]}}}}}}""";
    private static final String PROFILE = """
        {"user_data":{"login":"someone","is_pro":true,"is_pro_plus":false,"pro_date":"01.01.2030"}}""";

    private static void testRequests() {
        assert Rows.query("a", "t o|k").contains("&user_dev_token=t%20o%7Ck&");
        assert Rows.query("ab12", "tok").equals("?user_dev_id=ab12&user_dev_name=Xiaomi&user_dev_token=tok&user_dev_vendor=Xiaomi&user_dev_os=14&user_dev_apk=2.2.0&app_lang=ru-rRU");
        assert Rows.searchUrl("ab", "", "Во все").equals("http://filmixapp.cyou/api/v2/search?user_dev_id=ab&user_dev_name=Xiaomi&user_dev_token=aaaabbbbccccddddeeeeffffaaaabbbb&user_dev_vendor=Xiaomi&user_dev_os=14&user_dev_apk=2.2.0&app_lang=ru-rRU&story=%D0%92%D0%BE%20%D0%B2%D1%81%D0%B5");
        assert Rows.postUrl("ab", "tok", 7880).startsWith("http://filmixapp.cyou/api/v2/post/7880?user_dev_id=ab&");
        assert Rows.postUrl("ab", "tok", 7880).contains("user_dev_token=tok&");
        assert Rows.tokenRequestUrl("ab").contains("user_dev_token=&");
        assert Rows.siteSearchUrl("a b").equals("https://filmix.gg/api/v2/suggestions?search_word=a%20b");
    }

    private static void testVoiceWithoutQuality() {
        for (String v : new String[] {"LostFilm, 4K", "LostFilm (4K)", "LostFilm [4k]", "LostFilm,4K ", "LostFilm, UHD", "LostFilm (2160p)"})
            assert Rows.voice(v).equals("LostFilm") : v;
        assert Rows.voice("Дубляж [1080, Rus]").equals("Дубляж [1080, Rus]"); // the rest is Where.voiceKeys' to read
        assert Rows.voice("4K").equals("4K") && Rows.voice("Studio 4K").equals("Studio 4K");
    }

    private static void testCleanTitle() {
        assert Rows.cleanTitle(" Фильм: 2012! ", 0).equals("Фильм +2012");
        assert Rows.cleanTitle("Фильм 2012", 2012).equals("Фильм 2012"); // the card's own year stays plain
        assert Rows.cleanTitle("Мир 1999 года", 2012).equals("Мир +1999 года");
    }

    private static void testPickFilmAndSeries() {
        // two 2014 posts hold the title (the film and "The Science of Interstellar"): not exactly one left, the plugin lists them
        assert Rows.pick(new JSONArray(SEARCH_INTERSTELLAR), List.of("Interstellar"), "Интерстеллар", 2014) == 0;
        // the list is the whole answer in its order: id as the key, original title, year, the post to open
        List<Plugin.Choice> list = Rows.choices(new JSONArray(SEARCH_INTERSTELLAR));
        assert list.size() == 3 && list.get(0).id().equals("81482") && list.get(0).original().equals("Interstellar")
            && list.get(0).year().equals("2014") && list.get(2).id().equals("97838") : list;
        // the episode count line: the last episode of a series' card
        Plugin.Choice last = Rows.choices(new JSONArray("[{\"id\":9,\"title\":\"С\",\"last_episode\":{\"season\":3,\"episode\":12}}]")).get(0);
        assert last.seasons() == 3 && last.episodes() == 12 && last.year().isEmpty() : last;
        // two posts contain the title: the equal name and the year decide
        assert Rows.pick(new JSONArray(SEARCH_BB), List.of("Breaking Bad"), "Во все тяжкие", 2008) == 7880;
        // the shown title alone matches three posts; the year picks the series, not the old film
        assert Rows.pick(new JSONArray(SEARCH_BB), List.of(), "Во все тяжкие", 2008) == 7880;
        // nothing is the card: no guess; a year far off: not the same film
        assert Rows.pick(new JSONArray(SEARCH_INTERSTELLAR), List.of("Dune"), "Дюна", 2021) == 0;
        assert Rows.pick(new JSONArray(SEARCH_INTERSTELLAR), List.of("Interstellar"), "Интерстеллар", 2030) == 0;
        // the site's suggestions: original_name and the year from alt_name
        assert Rows.pick(new JSONArray(SUGGEST), List.of("Interstellar"), "Интерстеллар", 2014) == 81482;
    }

    private static void testPickNeedsOneCard() {
        // two equal names, years 2025 and 2027 both within one of 2026: the plugin lists similars
        String two = "[{\"id\":1,\"title\":\"Фильм\",\"original_title\":\"Film\",\"year\":2025},{\"id\":2,\"title\":\"Фильм\",\"original_title\":\"Film\",\"year\":2027}]";
        assert Rows.pick(new JSONArray(two), List.of("Film"), "Фильм", 2026) == 0;
        assert Rows.pick(new JSONArray(two), List.of("Film"), "Фильм", 2027) == 2; // the exact year narrows it to one
        // c.orig_title, when the answer has it, is the original name
        String o = "[{\"id\":3,\"title\":\"Фильм\",\"orig_title\":\"Film\",\"year\":2026}]";
        assert Rows.pick(new JSONArray(o), List.of("Film"), "Другое", 2026) == 3;
        // one card left but its name only contains the title: not sure, the plugin lists it instead of taking it
        String part = "[{\"id\":4,\"title\":\"Фильм про войну\",\"original_title\":\"A Film\",\"year\":2026}]";
        assert Rows.pick(new JSONArray(part), List.of("Film"), "Фильм", 2026) == 0;
        // a card with no year is not refused by it; one two years off is
        String noYear = "[{\"id\":5,\"title\":\"Фильм\",\"original_title\":\"Film\"}]";
        assert Rows.pick(new JSONArray(noYear), List.of("Film"), "Фильм", 2026) == 5;
    }

    private static void testFilmItemsByTier() {
        JSONObject post = new JSONObject(FILM);
        // free tier (480): the 4K-only dub is dropped, as the plugin drops it; the others play at 480
        List<Plugin.Item> free = Rows.items(post, 480, 0, 0, "Интерстеллар", false);
        assert free.size() == 2 : free.size();
        assert free.get(0).quality().equals("480p") && free.get(0).voice().startsWith("Дубляж [Rus");
        assert Rows.link(free.get(0).url()).endsWith("rus_480.mp4");
        // Pro (1080): the best at or under it, every quality for the menu
        List<Plugin.Item> pro = Rows.items(post, 1080, 0, 0, "x", false);
        assert pro.get(0).quality().equals("1080p");
        List<Plugin.Track> menu = Rows.qualities(pro.get(0).url());
        assert menu.size() == 3 && menu.get(0).label().equals("1080p") && menu.get(2).label().equals("480p");
        assert menu.get(1).url().equals("https://chache08.werkecdn.me/s/HASH/uhd_018/Interstellar.2014.BDRip.2160p.SDR.dub.rus_720.mp4");
        // Pro+ (2160): all three; the item's url holds the link with its slot, then the qualities
        List<Plugin.Item> plus = Rows.items(post, 2160, 0, 0, "x", false);
        assert plus.size() == 3 && plus.get(0).quality().equals("2160p") && plus.get(0).url().endsWith("_%s.mp4\n2160,1440,1080,720,480") : plus.get(0).url();
        assert Rows.linkOf(plus.get(0).url()).endsWith("_%s.mp4");
        // the user prefers http: the links are http (the plugin's fixLinkProtocol)
        assert Rows.items(post, 480, 0, 0, "x", true).get(0).url().startsWith("http://");
        assert Rows.https("//h/a", false).equals("https://h/a") && Rows.https("//h/a", true).equals("http://h/a") && Rows.https("https://h/a", false).equals("https://h/a");
    }

    private static void testSeriesItemsAreTheEpisodesVoices() {
        JSONObject post = new JSONObject(SERIES);
        List<Plugin.Item> e2 = Rows.items(post, 1080, 1, 2, "Во все тяжкие", false);
        assert e2.size() == 2;
        boolean lost = false;
        for (Plugin.Item r : e2) {
            assert r.quality().equals("1080p");
            assert Rows.link(r.url()).contains("s01e02_1080.mp4");
            lost |= r.voice().equals("LostFilm");
        }
        assert lost;
        // season 2 has one voice with one episode; an episode a season does not have: nothing
        assert Rows.items(post, 1080, 2, 1, "x", false).size() == 1;
        assert Rows.items(post, 1080, 2, 2, "x", false).isEmpty();
        // free tier: 480
        assert Rows.items(post, 480, 1, 1, "x", false).get(0).quality().equals("480p");
        // a film asked of a series: its first season's first episode
        assert Rows.items(post, 480, 0, 0, "x", false).size() == 2;
        // the episode's own list, best first, only what the tier allows
        assert Rows.qualities(Rows.items(post, 720, 1, 1, "x", false).get(0).url()).size() == 2;
        // no qualities named: the link as it is
        assert Rows.qualities("https://h/a_%s.mp4").isEmpty() && Rows.link("https://h/a.mp4").equals("https://h/a.mp4");
    }

    private static void testIdsThatAreNoNumbers() {
        List<Plugin.Item> r = Rows.items(new JSONObject(ODD), 1080, 2, 5, "x", false);
        assert r.size() == 1 && r.get(0).url().startsWith("https://cdn.example/") && r.get(0).quality().equals("720p");
        assert Rows.items(new JSONObject(ODD), 1080, 1, 1, "x", false).isEmpty();
        assert Rows.items(new JSONObject("{\"player_links\":{\"movie\":[],\"playlist\":[]}}"), 1080, 0, 0, "x", false).isEmpty();
    }

    private static void testAccount() {
        assert Rows.cap(new JSONObject(PROFILE)) == 1080;
        assert Rows.cap(new JSONObject("{\"user_data\":{\"login\":\"a\",\"is_pro_plus\":true}}")) == 2160;
        assert Rows.cap(new JSONObject("{\"user_data\":{\"login\":\"a\"}}")) == 720;
        assert Rows.cap(new JSONObject("{}")) == 480;
        Rows.Device d = Rows.device("{\"status\":\"ok\",\"code\":\"tokentoken\",\"user_code\":\"AB12\"}");
        assert d != null && d.token().equals("tokentoken") && d.userCode().equals("AB12");
        assert Rows.device("{\"status\":\"error\"}") == null && Rows.device("not json") == null;
        assert Rows.userData("{\"status\":\"ok\"}") == null && Rows.userData(PROFILE) != null;
        assert Rows.status(Rows.userData(PROFILE), "to", "Device not authorized").equals("someone - PRO to - 01.01.2030");
        assert Rows.status(Rows.userData(PROFILE), "до", "x").equals("someone - PRO до - 01.01.2030");
        assert Rows.status(null, "to", "Device not authorized").equals("Device not authorized");
        assert Rows.status(new JSONObject("{\"login\":\"b\"}"), "to", "x").equals("b - NO PRO");
    }

    // The owner's call (2026-12-13): Filmix's copyright-block placeholder (checkAbuse's marker) is dropped from rows and
    // reported as blocked, never offered as a playable voice.
    private static void testBlockedTitleIsDroppedAndReported() {
        JSONObject post = new JSONObject("{\"player_links\":{\"movie\":[{\"link\":\"https://x.example/s/HASH/abuse_[,,,,480,].mp4\",\"translation\":\"Заблокировано правообладателем!\"}],\"playlist\":[]}}");
        assert Rows.blocked(post);
        assert Rows.items(post, 720, 1, 1, "Phony", false).isEmpty();
        assert !Rows.blocked(new JSONObject(FILM));
        assert !Rows.blocked(new JSONObject(SERIES));
        // a real voice alongside a stub stays playable and the post is not marked blocked
        JSONObject mixed = new JSONObject("{\"player_links\":{\"movie\":[{\"link\":\"https://x.example/s/HASH/abuse_[480].mp4\",\"translation\":\"Заблокировано правообладателем!\"},"
            + "{\"link\":\"https://x.example/s/HASH/ok_[720,480].mp4\",\"translation\":\"LostFilm\"}]}}");
        assert !Rows.blocked(mixed);
        List<Plugin.Item> rows = Rows.items(mixed, 720, 0, 0, "x", false);
        assert rows.size() == 1 && rows.get(0).voice().equals("LostFilm");
    }

    // The plugin matches every alternative title: a name equal to one of them, not to the single original, is the card.
    private static void testPickByAnAlternativeTitle() {
        JSONArray found = new JSONArray("[{\"id\":501,\"title\":\"Вымышленный фильм\",\"original_title\":\"Made Up Film\",\"year\":2010}]");
        assert Rows.pick(found, List.of("Other Name"), "Не он", 2010) == 0;
        assert Rows.pick(found, List.of("Other Name", "Made Up Film"), "Не он", 2010) == 501;
    }

    public static void main(String[] args) {
        testRequests();
        testVoiceWithoutQuality();
        testCleanTitle();
        testPickFilmAndSeries();
        testPickNeedsOneCard();
        testFilmItemsByTier();
        testSeriesItemsAreTheEpisodesVoices();
        testIdsThatAreNoNumbers();
        testAccount();
        testBlockedTitleIsDroppedAndReported();
        testPickByAnAlternativeTitle();
        System.out.println("FilmixTest passed");
    }
}
