package lampax.cdnvideohub;

import java.util.List;
import local.lampanative.Plugin;
import org.json.JSONObject;

/** The parsing of CDNVideoHub, moved here with it from the app. */
public final class CdnVideoHubTest {
    private CdnVideoHubTest() {}

    // Real playlist answers (plapi.cdnvideohub.com), trimmed to the fields the code reads.
    private static final String FILM = """
        {"titleName":"Железный человек","isSerial":false,"items":[
         {"vkId":"19095060830942","voiceType":"Дубляж"},
         {"vkId":"19000043199026","voiceStudio":"Кравец-Рекордз","voiceType":"Многоголосый"},
         {"vkId":"19000043264562","voiceStudio":"Андрей Гаврилов","voiceType":"Авторская"}]}""";
    private static final String SERIES = """
        {"titleName":"Очень странные дела","isSerial":true,"items":[
         {"vkId":"10039270464078","voiceStudio":"Пифагор","voiceType":"Дубляж","season":1,"episode":2},
         {"vkId":"10040100608590","voiceStudio":"LostFilm","voiceType":"Многоголосый","season":1,"episode":1},
         {"vkId":"10039228324430","voiceStudio":"Пифагор","voiceType":"Дубляж","season":1,"episode":1},
         {"vkId":"10040100674126","voiceStudio":"LostFilm","voiceType":"Многоголосый","season":1,"episode":2},
         {"vkId":"10111431236174","voiceStudio":"Леонид Володарский","voiceType":"Одноголосый","season":2,"episode":1}]}""";
    // A real video answer, the signatures cut short.
    private static final String VIDEO = """
        {"unitedVideoId":19095060830942,"sources":{"hlsUrl":"https://vd742.okcdn.ru/video.m3u8?id=1","dashUrl":"https://vd742.okcdn.ru/?id=2",
         "mpegQhdUrl":"","mpeg2kUrl":"","mpeg4kUrl":"","mpegHighUrl":"https://vd742.okcdn.ru/?type=3","mpegFullHdUrl":"https://vd742.okcdn.ru/?type=5",
         "mpegMediumUrl":"https://vd742.okcdn.ru/?type=2","mpegLowUrl":"https://vd742.okcdn.ru/?type=1","mpegLowestUrl":"https://vd742.okcdn.ru/?type=0",
         "mpegTinyUrl":"https://vd742.okcdn.ru/?type=4"}}""";

    private static void testUrls() {
        assert Rows.playlistUrl(61237).equals("https://plapi.cdnvideohub.com/api/v1/player/sv/playlist?pub=2058&aggr=kp&id=61237&inct=true");
        assert Rows.videoUrl("19095060830942", "").equals("https://plapi.cdnvideohub.com/api/v1/player/sv/video/19095060830942");
    }

    // nb557 getStream(): the playlist's vt goes with the video id.
    private static void testVideoUrlWithVt() {
        String vt = "tpu24b.8M-8WFABLhMQ-HK0njob1w";
        assert Rows.videoUrl("19267664960222", vt).equals(
            "https://plapi.cdnvideohub.com/api/v1/player/sv/video/19267664960222?vt=" + vt);
        List<Plugin.Item> rows = Rows.items(new JSONObject(FILM).put("vt", vt), 0, 0);
        assert rows.get(0).url().endsWith("?vt=" + vt) : rows;
    }

    private static void testFilmRowsAVoiceEach() {
        List<Plugin.Item> rows = Rows.items(new JSONObject(FILM), 0, 0);
        assert rows.size() == 3 : rows;
        // the plugin sorts by voice; a voice without a studio is its type
        assert rows.get(0).voice().equals("Андрей Гаврилов") && rows.get(2).voice().equals("Кравец-Рекордз") : rows;
        assert rows.get(1).voice().equals("Дубляж") && rows.get(1).url().endsWith("/19095060830942");
        assert rows.get(0).quality().equals("360p ~ 1080p");
    }

    private static void testSeriesEpisodeAndSeason() {
        JSONObject s = new JSONObject(SERIES);
        List<Plugin.Item> e2 = Rows.items(s, 1, 2);
        assert e2.size() == 2 && e2.get(0).voice().equals("LostFilm") && e2.get(1).url().endsWith("/10039270464078") : e2;
        // season 2 has only the one voice
        List<Plugin.Item> s2 = Rows.items(s, 2, 1);
        assert s2.size() == 1 && s2.get(0).voice().equals("Леонид Володарский");
        // asked of a film card: the first season, its first episode
        assert Rows.items(s, 0, 0).get(0).url().endsWith("/10040100608590");
        assert Rows.items(s, 1, 9).isEmpty() && Rows.items(s, 3, 1).isEmpty();
    }

    private static void testNothing() {
        assert Rows.items(new JSONObject("{\"items\":[]}"), 0, 0).isEmpty();
        // an item without a video id has nothing to ask for
        assert Rows.items(new JSONObject("{\"items\":[{\"voiceType\":\"Дубляж\"}]}"), 0, 0).isEmpty();
    }

    private static void testQualitiesBestFirstAndHls() {
        List<Plugin.Track> q = Rows.qualities(new JSONObject(VIDEO), false);
        assert q.size() == 6 && q.get(0).label().equals("1080p") && q.get(1).label().equals("720p") && q.get(5).label().equals("144p") : q;
        assert q.get(0).url().endsWith("type=5");
        // no mp4 at all: the HLS link
        List<Plugin.Track> h = Rows.qualities(new JSONObject("{\"sources\":{\"hlsUrl\":\"https://a/b.m3u8\",\"mpegHighUrl\":\"\"}}"), false);
        assert h.size() == 1 && h.get(0).label().equals("HLS");
        assert Rows.qualities(new JSONObject("{}"), false).isEmpty();
    }

    private static void testPlaylistAnswers() throws Exception {
        // the API's 204 (an id it does not know) and a bodiless 500 are "nothing found", an error status otherwise a failure
        assert Rows.items(Rows.playlist(204, ""), 0, 0).isEmpty();
        assert Rows.items(Rows.playlist(500, "{}"), 0, 0).isEmpty();
        boolean failed = false;
        try {
            Rows.playlist(500, "oops");
        } catch (java.io.IOException e) {
            failed = true;
        }
        assert failed;
        assert Rows.items(Rows.playlist(200, "{\"title_name\":\"T\",\"items\":[{\"vkId\":\"5\"}]}"), 0, 0)
            .get(0).voice().equals("T") : "title_name when titleName is absent";
    }

    // The voice's best height for "Where to watch" (the owner's call, 2026-12-10): the plugin's 4K key is 2160 here.
    private static void testBestHeight() throws Exception {
        assert Rows.best(new org.json.JSONObject("{\"sources\":{\"mpeg2kUrl\":\"https://v/4k\",\"mpegFullHdUrl\":\"https://v/fhd\"}}"), false) == 2160;
        assert Rows.best(new org.json.JSONObject("{\"sources\":{\"mpegFullHdUrl\":\"https://v/fhd\",\"mpegHighUrl\":\"https://v/hd\"}}"), false) == 1080;
        assert Rows.best(new org.json.JSONObject("{\"sources\":{\"hlsUrl\":\"https://v/x.m3u8\"}}"), false) == 0;
    }

    public static void main(String[] args) throws Exception {
        testUrls();
        testVideoUrlWithVt();
        testFilmRowsAVoiceEach();
        testSeriesEpisodeAndSeason();
        testNothing();
        testQualitiesBestFirstAndHls();
        testPlaylistAnswers();
        testBestHeight();
        System.out.println("CdnVideoHubTest passed");
    }
}
