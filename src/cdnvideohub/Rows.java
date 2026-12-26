package lampax.cdnvideohub;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The pure part of CDNVideoHub (online_mod.js cdnvideohub, lines 13109-13545): the two requests, the playlist's voices, seasons and
 * episodes as items, and a video's mp4 links best first.
 */
final class Rows {
    private Rows() {}

    // Utils.baseUserAgent (line 2340)
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36";
    private static final String BASE = "https://plapi.cdnvideohub.com/api/v1/player/sv/"; // line 13122
    private static final String QUALITY = "360p ~ 1080p"; // line 13255: what an item says before its video is asked
    // nb557 online_mod.js cdnvideohub(), headers (the owner's call, 2026-12-10, in place of our online_mod.js's empty ones): the API
    // answers 403 to a video asked with no Origin or with its own site's, and the player's site, as nb557 names it.
    private static final String ORIGIN = "https://b1.loftfilm3.link";
    static final Map<String, String> ASK = Map.of("User-Agent", UA, "Origin", ORIGIN, "Referer", ORIGIN + "/");
    // The CDN signs each link for the user agent that asked (srcAg=CHROME) and answers 400 to another, so the player sends ours.
    static final Map<String, String> PLAY = Map.of("User-Agent", UA);

    // search() line 13152: an empty answer (the API's 204 for an id it does not know) or a 500 with no body is "nothing found", not a
    // failure; any other error status is. fetch() gives "{}" for an error without a body.
    static JSONObject playlist(int code, String body) throws IOException, JSONException {
        boolean bare = body.trim().isEmpty() || body.trim().equals("{}");
        if (code == 500 && bare) return new JSONObject();
        if (code >= 400) throw new IOException("HTTP " + code);
        return bare ? new JSONObject() : new JSONObject(body);
    }

    // nb557 online_mod.js cdnvideohub() this.search: pub=2058, aggr=kp, inct=true.
    static String playlistUrl(int kp) {
        return BASE + "playlist?pub=2058&aggr=kp&id=" + kp + "&inct=true";
    }

    // nb557 online_mod.js cdnvideohub() getStream(): the playlist's vt, when it gave one.
    static String videoUrl(String vkId, String vt) {
        String u = BASE + "video/" + vkId;
        return vt.trim().isEmpty() ? u : u + "?vt=" + vt.trim();
    }

    // line 13232: the studio, else the kind of voice-over.
    private static String voice(JSONObject item) {
        String s = text(item, "voiceStudio");
        return s.isEmpty() ? text(item, "voiceType") : s;
    }

    private static String text(JSONObject o, String k) {
        return o.isNull(k) ? "" : o.optString(k, "");
    }

    // parse(): the items by season, episode, voice, then vk id.
    private static List<JSONObject> sorted(JSONObject playlist) {
        JSONArray a = playlist.optJSONArray("items");
        List<JSONObject> items = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) items.add(a.optJSONObject(i));
        Collections.sort(items, (x, y) -> {
            int c = Integer.compare(x.optInt("season"), y.optInt("season"));
            if (c == 0) c = Integer.compare(x.optInt("episode"), y.optInt("episode"));
            if (c == 0) c = voice(x).compareTo(voice(y));
            return c != 0 ? c : Long.compare(x.optLong("vkId"), y.optLong("vkId"));
        });
        return items;
    }

    // filtred(): a series (items with a season) gives the asked episode of the asked season, an item a voice; a film gives an item
    // each. season/episode 0: the first season, its first episode (a film asked of a series). A film's item without a voice is
    // called by the title (json.titleName || json.title_name, else "": the caller has the shown title).
    static List<Plugin.Item> items(JSONObject playlist, int season, int episode) {
        List<JSONObject> items = sorted(playlist);
        List<Plugin.Item> out = new ArrayList<>();
        String vt = text(playlist, "vt");
        int sid = season, first = -1;
        for (JSONObject x : items) if (first < 0 && !x.isNull("season")) first = x.optInt("season"); // the lowest: they are sorted by it
        if (first < 0) {
            String name = text(playlist, "titleName");
            if (name.isEmpty()) name = text(playlist, "title_name");
            for (JSONObject x : items) add(out, x, voice(x).isEmpty() ? name : voice(x), vt);
            return out;
        }
        if (sid <= 0) sid = first;
        int ep = episode;
        if (ep <= 0) {
            ep = Integer.MAX_VALUE;
            for (JSONObject x : items) if (!x.isNull("season") && x.optInt("season") == sid) ep = Math.min(ep, x.optInt("episode"));
        }
        List<String> seen = new ArrayList<>();
        for (JSONObject x : items) {
            if (x.isNull("season") || x.optInt("season") != sid || x.optInt("episode") != ep || seen.contains(voice(x))) continue;
            seen.add(voice(x));
            add(out, x, voice(x), vt);
        }
        return out;
    }

    // An item without a video id has nothing to ask for: online_mod.js says "no link" on it, here it is left out.
    private static void add(List<Plugin.Item> out, JSONObject x, String voice, String vt) {
        String id = text(x, "vkId");
        if (id.matches("\\d+")) out.add(new Plugin.Item(voice, QUALITY, videoUrl(id, vt), Map.of()));
    }

    private static final String[][] KEYS = { // extractItems, line 13296: online_mod.js's labels (its 4K and 2K keys are swapped)
        {"mpeg2kUrl", "4K"}, {"mpeg4kUrl", "2K"}, {"mpegQhdUrl", "1440p"}, {"mpegFullHdUrl", "1080p"},
        {"mpegHighUrl", "720p"}, {"mpegMediumUrl", "480p"}, {"mpegLowUrl", "360p"}, {"mpegLowestUrl", "240p"}, {"mpegTinyUrl", "144p"}};

    // A video's links best first; the HLS one only when there is no mp4.
    static List<Plugin.Track> qualities(JSONObject video, boolean http) {
        List<Plugin.Track> out = new ArrayList<>();
        JSONObject s = video.optJSONObject("sources");
        if (s == null) return out;
        for (String[] k : KEYS) {
            String u = link(text(s, k[0]), http);
            if (!u.isEmpty()) out.add(new Plugin.Track(k[1], u));
        }
        String hls = link(text(s, "hlsUrl"), http);
        if (out.isEmpty() && !hls.isEmpty()) out.add(new Plugin.Track("HLS", hls));
        return out;
    }

    // The voice's best height; 0: the HLS link doesn't say.
    static int best(JSONObject video, boolean http) {
        List<Plugin.Track> q = qualities(video, http);
        String l = q.isEmpty() ? "" : q.get(0).label();
        return l.equals("4K") ? 2160 : l.equals("2K") ? 1440 : l.endsWith("p") ? Integer.parseInt(l.substring(0, l.length() - 1)) : 0;
    }

    // Utils.fixLinkProtocol(link, prefer_http, true) (line 2527); https only, unless the user prefers http.
    private static String link(String u, boolean http) {
        String f = u.startsWith("//") ? (http ? "http:" : "https:") + u : http ? u.replaceFirst("https://", "http://") : u;
        return f.startsWith("https://") || http && f.startsWith("http://") ? f : "";
    }
}
