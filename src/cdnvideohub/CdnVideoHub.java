package lampax.cdnvideohub;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import local.lampanative.Plugin;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * CDNVideoHub, the balancer of Lampa's online_mod.js on the public player API (no key): a playlist by the title's Kinopoisk id
 * names the voices (and a series' episodes), a video by its id gives VK's mp4 links. An item is a voice, its url the request of
 * its video; a video's links are signed and never kept.
 */
public final class CdnVideoHub extends Plugin {
    private final Kept<JSONObject> playlists = new Kept<>();
    private final Kept<Boolean> failed = new Kept<>(); // a failure is told again for its five seconds, not asked again

    public CdnVideoHub() {}

    @Override
    public void forget(Title title) {
        playlists.drop(title);
        failed.drop(title);
    }

    @Override
    public List<Item> find(Title title) throws IOException, JSONException {
        JSONObject playlist = playlists.get(title);
        if (playlist == null) {
            if (failed.get(title) != null) throw new IOException("failed a moment ago");
            int kp = title.kinopoisk();
            try {
                Reply a = kp <= 0 ? null : fetch(Rows.playlistUrl(kp), Rows.ASK); // no sure Kinopoisk id: it is asked by nothing else
                playlist = a == null ? new JSONObject() : Rows.playlist(a.code(), a.body());
            } catch (IOException | JSONException e) {
                failed.put(title, true, false);
                throw e;
            }
            playlists.put(title, playlist, playlist.optJSONArray("items") != null && playlist.optJSONArray("items").length() > 0);
        }
        List<Item> out = new ArrayList<>();
        for (Item i : Rows.items(playlist, title.season, title.episode)) {
            out.add(i.voice().isEmpty() && title.season == 0 ? new Item(title.name(), i.quality(), i.url(), i.headers()) : i);
        }
        return out;
    }

    // getStream(): the video's links, the best first.
    @Override
    public Stream open(Item item) throws IOException, JSONException {
        List<Track> q = Rows.qualities(video(item), http());
        return q.isEmpty() ? null : new Stream(q.get(0).url(), Rows.PLAY, q, List.of());
    }

    @Override
    public boolean bests() {
        return true;
    }

    @Override
    public int best(Item item) throws IOException, JSONException {
        return Rows.best(video(item), http());
    }

    private static JSONObject video(Item item) throws IOException, JSONException {
        Reply a = fetch(item.url(), Rows.ASK);
        if (a.code() >= 400) throw new IOException("HTTP " + a.code());
        return new JSONObject(a.body());
    }
}
