package lampax.collaps;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The pure part of Collaps (online_mod.js collaps, lines 7033-7400): the embed requests' urls and headers, the makePlayer({...})
 * object of the answer, and its episodes (or the film) as items with their stream and subtitle links. Collaps (DASH) is the same
 * balancer with prefer_dash (line 19300). Deviating from online_mod.js on purpose: each audio name is a voice of its own.
 */
final class Rows {
    private Rows() {}

    // Utils.baseUserAgent (line 2341)
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36";
    private static final String HOST = "https://api.nextembed.ws"; // line 7042
    private static final String EMBED = "//api.nextembed.ws/embed/"; // line 7045; the scheme follows prefer_http
    private static final String EMBED2 = "//api.kinogram.best/embed/"; // line 7046
    private static final Pattern PLAYER = Pattern.compile("makePlayer\\((\\{.*?\\})\\);");

    // play_headers (line 7062): the page's requests and the player's
    static final Map<String, String> HEADERS = Map.of("User-Agent", UA, "Origin", HOST, "Referer", HOST + "/");

    static String url(String api, boolean second, boolean http) {
        return (http ? "http:" : "https:") + (second ? EMBED2 : EMBED) + api;
    }

    // collaps_api_search's error test: a 404 with no body or one saying the video is unavailable.
    static boolean unavailable(int code, String body) {
        return code == 404 && (body.trim().isEmpty() || body.trim().equals("{}") || body.contains("видео недоступно"));
    }

    // The live page's p2p block holds a JS function and `300 * 1000`, which org.json cannot read and nothing here uses.
    // shortcut: brace counting ignores braces inside strings; upgrade if the site puts one in p2p.
    static String noP2p(String js) {
        Matcher m = Pattern.compile(",?\\s*p2p\\s*:\\s*\\{").matcher(js);
        if (!m.find()) return js;
        int depth = 1, i = m.end();
        while (i < js.length() && depth > 0) {
            char c = js.charAt(i++);
            if (c == '{') depth++;
            else if (c == '}') depth--;
        }
        return js.substring(0, m.start()) + js.substring(i);
    }

    // parse(): the makePlayer({...}) object, its seasons sorted by number; null when there is none. online_mod.js evals it as a JS
    // literal; org.json reads the JSON-like rest (unquoted keys, single quotes) once p2p is cut.
    static JSONObject player(String text) {
        Matcher m = PLAYER.matcher(text.replace("\n", ""));
        if (!m.find()) return null;
        try {
            JSONObject json = new JSONObject(noP2p(m.group(1)));
            JSONObject pl = json.optJSONObject("playlist");
            JSONArray seasons = pl == null ? null : pl.optJSONArray("seasons");
            if (seasons != null) {
                List<JSONObject> list = new ArrayList<>();
                for (int i = 0; i < seasons.length(); i++) if (seasons.optJSONObject(i) != null) list.add(seasons.optJSONObject(i));
                Collections.sort(list, (a, b) -> Double.compare(a.optDouble("season", 0), b.optDouble("season", 0)));
                pl.put("seasons", new JSONArray(list));
            }
            return json;
        } catch (JSONException e) {
            return null;
        }
    }

    // fixUrl(url, add): "&vp" (atob('JnZw')) on a link, then fixLinkProtocol(url, prefer_http, true) (line 2527).
    private static String fixUrl(String url, boolean add, boolean http) {
        if (url.isEmpty()) return url;
        String u = add ? url + "&vp" : url;
        if (u.startsWith("//")) return (http ? "http:" : "https:") + u;
        return http ? u.replaceFirst("https://", "http://") : u;
    }

    private static String text(JSONObject o, String k) {
        return o == null || o.isNull(k) ? "" : o.optString(k, "");
    }

    // fixUrl(prefer_dash && (dasha || dash) || hls || '', true)
    private static String file(JSONObject o, boolean dash, boolean http) {
        String f = dash ? text(o, "dasha").isEmpty() ? text(o, "dash") : text(o, "dasha") : "";
        if (f.isEmpty()) f = text(o, "hls");
        return fixUrl(f, true, http);
    }

    // The "cc" subtitles of the episode (or the film) whose stream link this is; `cc ? map : false`.
    static List<Plugin.Track> subtitles(JSONObject json, String link, boolean dash, boolean http) {
        List<JSONObject> all = new ArrayList<>();
        JSONObject pl = json == null ? null : json.optJSONObject("playlist");
        JSONArray seasons = pl == null ? null : pl.optJSONArray("seasons");
        for (int i = 0; seasons != null && i < seasons.length(); i++) {
            JSONObject s = seasons.optJSONObject(i);
            JSONArray eps = s == null ? null : s.optJSONArray("episodes");
            for (int k = 0; eps != null && k < eps.length(); k++) all.add(eps.optJSONObject(k));
        }
        if (json != null && json.optJSONObject("source") != null) all.add(json.optJSONObject("source"));
        List<Plugin.Track> out = new ArrayList<>();
        for (JSONObject o : all) {
            JSONArray cc = o == null || !file(o, dash, http).equals(link) ? null : o.optJSONArray("cc");
            for (int i = 0; cc != null && i < cc.length(); i++) {
                JSONObject c = cc.optJSONObject(i);
                if (c != null) out.add(new Plugin.Track(text(c, "name"), fixUrl(text(c, "url"), false, http)));
            }
            if (cc != null) break;
        }
        return out;
    }

    // filtred(): a playlist gives the asked episode of the asked season (season / episode 0: the first, as for a film asked of a
    // series), a source gives the film. One without a link is left out.
    static List<Plugin.Item> items(JSONObject json, int season, int episode, boolean dash, boolean http) {
        List<Plugin.Item> out = new ArrayList<>();
        if (json == null) return out;
        JSONObject pl = json.optJSONObject("playlist");
        if (pl != null) {
            JSONArray seasons = pl.optJSONArray("seasons");
            for (int i = 0; seasons != null && i < seasons.length(); i++) {
                JSONObject s = seasons.optJSONObject(i);
                if (s == null || (season > 0 ? s.optInt("season") != season : i != 0)) continue;
                JSONArray eps = s.optJSONArray("episodes");
                int first = Integer.MAX_VALUE;
                for (int k = 0; eps != null && k < eps.length(); k++) first = Math.min(first, number(eps.optJSONObject(k)));
                for (int k = 0; eps != null && k < eps.length(); k++) {
                    JSONObject e = eps.optJSONObject(k);
                    if (e != null && number(e) == (episode > 0 ? episode : first)) add(out, e, text(e, "title"), range(dash), dash, http);
                }
            }
            return out;
        }
        JSONObject source = json.optJSONObject("source");
        if (source == null) return out;
        int max = 0;
        JSONObject by = json.optJSONObject("qualityByWidth");
        for (Iterator<String> it = by == null ? Collections.<String>emptyIterator() : by.keys(); it.hasNext(); ) {
            int q = by.optInt(it.next(), 0);
            if (dash || q <= 720) max = Math.max(max, q);
        }
        add(out, source, text(json, "title"), max > 0 ? max + "p" : range(dash), dash, http);
        return out;
    }

    private static String range(boolean dash) {
        return "360p ~ " + (dash ? "1080p" : "720p");
    }

    // parseInt(episode.episode)
    private static int number(JSONObject e) {
        try {
            return Integer.parseInt(text(e, "episode").trim());
        } catch (NumberFormatException x) {
            return 0;
        }
    }

    private static void add(List<Plugin.Item> out, JSONObject o, String title, String quality, boolean dash, boolean http) {
        String file = file(o, dash, http);
        if (file.isEmpty()) return;
        List<String> names = audio(o), seen = new ArrayList<>(), tracks = new ArrayList<>();
        if (names.isEmpty()) {
            out.add(new Plugin.Item("", quality, file, HEADERS, title, null));
            return;
        }
        JSONArray raw = o.optJSONObject("audio").optJSONArray("names"); // audio() found it
        for (int i = 0; i < raw.length(); i++) tracks.add(raw.isNull(i) ? "" : raw.optString(i, ""));
        for (String n : names) {
            if (seen.contains(n)) continue; // a name twice: the first track
            seen.add(n);
            out.add(new Plugin.Item(n, quality, file, HEADERS, title, new Plugin.Audio(tracks, tracks.indexOf(n))));
        }
    }

    // audio_infos (lines 7273-7287): audio.names sorted by audio.order (a name without one: 1000), "delete" and empty dropped.
    // online_mod.js reads audio.names unguarded; an answer without it gives no names here.
    static List<String> audio(JSONObject o) {
        JSONObject a = o.optJSONObject("audio");
        JSONArray names = a == null ? null : a.optJSONArray("names");
        JSONArray order = a == null ? null : a.optJSONArray("order");
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; names != null && i < names.length(); i++) idx.add(i);
        Collections.sort(idx, (x, y) -> Double.compare(at(order, x), at(order, y)));
        List<String> out = new ArrayList<>();
        for (int i : idx) {
            String n = names.isNull(i) ? "" : names.optString(i, "");
            if (!n.isEmpty() && !n.equals("delete")) out.add(n);
        }
        return out;
    }

    private static double at(JSONArray order, int i) {
        return order != null && i < order.length() && !order.isNull(i) ? order.optDouble(i, 1000) : 1000;
    }
}
