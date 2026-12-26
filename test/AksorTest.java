package lampax.aksor;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONObject;

/** The Aksor plugin's season placing and its check for deleted files, with no outside network. Run: test/run.sh */
public final class AksorTest {
    private static final Map<Integer, Aksor.Part> PARTS = Map.of(1, new Aksor.Part(101, 11), 2, new Aksor.Part(102, 12), 3, new Aksor.Part(103, 24), 4, new Aksor.Part(104, 0));

    private static String entry(int mal, String media, String season) {
        return "{\"myanimelist\":" + mal + ",\"media\":\"" + media + "\",\"imdb\":\"tt1\",\"themoviedb-season\":" + season + "}";
    }

    private static Aksor.Place at(String type, int season, int episode, String... entries) throws Exception {
        return Aksor.place(Aksor.own(new JSONArray("[" + String.join(",", entries) + "]"), type, "tt1"), season, episode, PARTS::get);
    }

    private static void same(Object got, Object want) {
        if (!String.valueOf(got).equals(String.valueOf(want))) throw new AssertionError(got + ", not " + want);
    }

    public static void main(String[] args) throws Exception {
        String a = entry(1, "TV", "1"), b = entry(2, "TV", "1"), c = entry(3, "TV", "2");
        same(at("tv", 1, 11, c, b, a), new Aksor.Place(101, 11, 0)); // any order in the answer
        same(at("tv", 1, 12, a, b, c), new Aksor.Place(102, 1, 11)); // the season's second part
        same(at("tv", 1, 24, a, b, c), null); // past the season
        same(at("tv", 2, 5, a, b, c), new Aksor.Place(103, 5, 0));
        same(at("tv", 3, 1, a, b, c), null);
        same(at("tv", 1, 12, a, entry(2, "TV", "2"), entry(3, "TV", "1")), null); // 1, 2, 1: Jujutsu Kaisen
        same(at("tv", 1, 12, a, entry(4, "TV", "1")), new Aksor.Place(104, 1, 11)); // an airing part of unknown length
        same(at("tv", 1, 2, entry(3, "TV", "null"), entry(2, "MOVIE", "0")), new Aksor.Place(103, 2, 0)); // Hunter x Hunter
        same(at("tv", 2, 2, entry(3, "TV", "null")), null);
        same(at("tv", 1, 2, entry(1, "OVA", "1"), entry(3, "TV", "1")), new Aksor.Place(103, 2, 0));
        same(at("movie", 0, 0, entry(1, "MOVIE", "null")), new Aksor.Place(101, 1, 0));
        same(at("movie", 0, 0, entry(1, "MOVIE", "0"), a), null); // a series with the film's number, and its film
        same(Aksor.own(new JSONArray("[" + entry(1, "MOVIE", "null") + "]"), "movie", "tt2").size(), 0);

        JSONArray items = new JSONArray("[{\"episode\":\"12\",\"id\":\"x\"},{\"episode\":\"13\",\"id\":\"y\"}]");
        same(Aksor.episodes(items, new Aksor.Place(1, 2, 11)).get(0).optString("id"), "y"); // numbered on from the part before
        same(Aksor.episodes(items, new Aksor.Place(1, 2, 0)).size(), 0);

        same(Aksor.voice(new JSONObject("{\"studio_name\":\"subtitles\",\"is_subtitle\":true}")), "Субтитры");
        same(Aksor.voice(new JSONObject("{\"studio_name\":\"JAM\",\"is_subtitle\":false}")), "JAM");
        same(Aksor.qualities(new JSONObject("{\"q720\":\"https://x/a b/720.mpd\",\"q1080\":\"https://x/1080.mpd\",\"q360\":null}")),
            List.of(new Plugin.Track("1080p", "https://x/1080.mpd"), new Plugin.Track("720p", "https://x/a%20b/720.mpd")));
        same(Aksor.fnv("magiya-muskuli-2") % 512, 431L); // the mirror's file of it, a/431.json

        // a file is shown only when its server says it is there: not on 404, nor when it hangs; one lost answer is asked again
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger lost = new AtomicInteger();
        server.createContext("/", x -> {
            String path = x.getRequestURI().getPath();
            if (path.equals("/lost") && lost.getAndIncrement() == 0 || path.equals("/hangs")) {
                try {
                    Thread.sleep(3500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            x.sendResponseHeaders(path.equals("/deleted") ? 404 : 200, -1);
            x.close();
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        same(Aksor.there(base + "/file"), true);
        same(Aksor.there(base + "/deleted"), false);
        same(Aksor.there(base + "/lost"), true);
        same(Aksor.there(base + "/hangs"), false);
        System.out.println("AksorTest: ok");
        System.exit(0); // the server's threads
    }
}
