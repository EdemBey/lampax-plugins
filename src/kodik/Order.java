package lampax.kodik;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The Shikimori ids of a card's YummyAnime viewing order for Kodik (yummyani.js shikimoriIds, l.620-663), moved here with the
 * plugin; YummyAnime is read through the app's mirror (Plugin.yummy).
 */
final class Order {
    private Order() {}

    interface Fetch {
        String get(String url) throws IOException;
    }

    private static JSONObject record(Fetch f, String animeUrl) {
        try {
            return new JSONObject(f.get("/anime/" + animeUrl + "?need_videos=false")).optJSONObject("response");
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    /** The ids by position in the order (0: unknown), the parts' records read 4 at a time for at most waitMs; no urls: the page's own ids. */
    static long[] shikimoriIds(List<String> urls, List<String> own, Fetch f, long waitMs) {
        if (urls.isEmpty()) {
            List<Long> out = new ArrayList<>();
            for (String s : own == null ? List.<String>of() : own) {
                long id = s.matches("\\d+") ? Long.parseLong(s) : 0;
                if (id != 0 && !out.contains(id)) out.add(id);
            }
            long[] a = new long[out.size()];
            for (int i = 0; i < a.length; i++) a[i] = out.get(i);
            return a;
        }
        long[] ids = new long[urls.size()];
        ExecutorService pool = Executors.newFixedThreadPool(4);
        for (int i = 0; i < urls.size(); i++) {
            int at = i;
            pool.execute(() -> {
                JSONObject r = record(f, urls.get(at));
                JSONObject remote = r == null ? null : r.optJSONObject("remote_ids");
                if (remote != null) ids[at] = remote.optLong("shikimori_id");
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ids.clone(); // what is known at the deadline; the rest of the reads end on their own
    }
}
