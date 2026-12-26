package lampax.torbox;

import java.util.List;
import local.lampanative.Debrid;
import org.json.JSONArray;
import org.json.JSONObject;

/** What the plugin reads of TorBox's answers. The answers are made up, shaped as TorBox sends them. */
public final class TorBoxTest {
    private TorBoxTest() {}

    static final String A = "9c1cf8aa4f0a00fda70d149238e7d0fe0b352a00";

    private static void testMagnet() {
        assert Rows.magnet(A).equals("magnet:?xt=urn:btih:" + A + "&tr=http%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce")
            : "as the app's createtorrent sent it: no file, no name";
    }

    private static void testFiles() throws Exception {
        List<Debrid.File> f = Rows.files(new JSONArray("""
            [{"id": 3, "name": "Show/Show.S01E02.mkv", "short_name": "Show.S01E02.mkv", "size": 800},
             {"name": "Show/readme.txt", "short_name": null, "size": 9}]"""));
        assert f.size() == 2 && f.get(0).id() == 3 && f.get(0).path().equals("Show/Show.S01E02.mkv") && f.get(0).name().equals("Show.S01E02.mkv") && f.get(0).size() == 800 : f;
        assert f.get(1).id() == -1 && f.get(1).name().isEmpty() : "no id, a null name: " + f.get(1);
        assert Rows.files(null).isEmpty();
    }

    private static void testTorrent() throws Exception {
        Debrid.Torrent half = Rows.torrent(7, new JSONObject("{\"download_present\": false, \"progress\": 0.374, \"files\": [{\"id\": 0, \"name\": \"a.mkv\"}]}"));
        assert half.id() == 7 && !half.ready() && half.progress() == 37 && half.files().isEmpty() : half;
        Debrid.Torrent whole = Rows.torrent(7, new JSONObject("{\"download_present\": true, \"progress\": 1, \"files\": [{\"id\": 0, \"name\": \"a.mkv\", \"size\": 5}]}"));
        assert whole.ready() && whole.files().size() == 1 : whole;
        assert !Rows.torrent(7, new JSONObject("{}")).ready() : "nothing said: not ready";
    }

    private static void testPlan() throws Exception {
        assert Rows.plan(new JSONObject("{\"plan\": 2}")).equals("Pro") && Rows.plan(new JSONObject("{\"plan\": 0}")).equals("Free");
        assert Rows.plan(new JSONObject("{\"plan\": 9}")).equals("9") : "one TorBox adds later: its number";
        assert Rows.plan(new JSONObject("{}")).equals("-1");
    }

    private static void testRedact() {
        assert Rows.redact("requestdl?token=SE+CRET&torrent_id=1", "SE+CRET").equals("requestdl?token=***&torrent_id=1");
        assert Rows.redact("requestdl?token=SE%2BCRET&torrent_id=1", "SE+CRET").equals("requestdl?token=***&torrent_id=1") : "as it stands in the address";
        assert Rows.redact("plain", "").equals("plain");
    }

    public static void main(String[] args) throws Exception {
        testMagnet();
        testFiles();
        testTorrent();
        testPlan();
        testRedact();
        System.out.println("TorBoxTest passed");
    }
}
