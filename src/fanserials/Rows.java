package lampax.fanserials;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The pure part of FanSerials (online_mod.js fanserials, lines 10789-11327): the page and the video request, the playerData's
 * seasons, episodes and voices as items, the XOR-coded stream link, subtitles, and the HLS master's qualities.
 */
final class Rows {
    private Rows() {}

    // Utils.baseUserAgent (line 2340)
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36";
    private static final String QUALITY = "360p ~ 1080p"; // line 11251
    // online_mod.js's fixed strings (lines 10797-10800, 10883): the key of the page's own host, and of the link.
    private static final int[] HOST = {95, 57, 28, 42, 55, 125, 28, 124, 25, 93, 66, 41, 7, 46, 48, 49, 92, 33, 25, 64, 26, 33, 7, 40, 32, 33, 90, 63, 23, 27, 69, 56};
    private static final String HOST_KEY = b64("RnVja0Zhbg==");
    private static final String LINK_KEY = b64("eHUwdktUTDR3SkJ1VTJqNw==");
    private static final Pattern DATA = Pattern.compile("window\\.playerData\\s*=\\s*(\\{.*?\\});");
    private static final Pattern REGION = Pattern.compile(">(Контент недоступен в вашем регионе[^<]*)<");
    // lines 10798-10802
    static final Map<String, String> HEADERS = Map.of("Origin", host(), "Referer", host() + "/", "User-Agent", UA);

    private static String b64(String s) {
        return new String(base64(s), StandardCharsets.UTF_8);
    }

    // java.util.Base64 came with Android 8, android.util's isn't on the computer the tests run on. Both alphabets, padding or not;
    // null: not base64.
    private static byte[] base64(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int bits = 0, n = 0;
        for (char c : s.toCharArray()) {
            if (c == '=') break;
            int v = c >= 'A' && c <= 'Z' ? c - 'A' : c >= 'a' && c <= 'z' ? c - 'a' + 26 : c >= '0' && c <= '9' ? c - '0' + 52 : c == '+' || c == '-' ? 62 : c == '/' || c == '_' ? 63 : -1;
            if (v < 0) return null;
            bits = bits << 6 | v;
            n += 6;
            if (n >= 8) out.write(bits >> (n -= 8) & 0xff);
        }
        return out.toByteArray();
    }

    // line 10803: the scheme follows prefer_http
    static String embed(boolean http) {
        return (http ? "http:" : "https:") + b64("Ly9tYWxzZWQuc2l0ZQ==") + "/";
    }

    // search() line 10826: a 404 with no body or with the site's "series not found" text is "nothing found", any other 404 is an
    // error. fetch() gives "{}" for an error without a body.
    static boolean notFound(int code, String body) {
        return code == 404 && (body.trim().isEmpty() || body.trim().equals("{}") || body.contains("Сериал не найден :("));
    }

    static String pageUrl(int kp, boolean http) {
        return embed(http) + b64("bWV0Lw==") + kp;
    }

    static String videoUrl(String id, boolean http) {
        return embed(http) + b64("dmlkZW9zLnBocA==") + "?id=" + id;
    }

    // Utils.salt (line 2219): the password's JS 32-bit hash, spelled in ten letters.
    static String salt(String in) {
        int hash = 0;
        for (int i = 0; i < in.length(); i++) hash = (hash << 5) - hash + in.charAt(i);
        StringBuilder r = new StringBuilder();
        for (int i = 0, j = 29; j >= 0; i += 3, j -= 3) {
            int x = (((hash >>> i) & 7) << 3) + ((hash >>> j) & 7);
            r.append((char) (x < 26 ? 97 + x : x < 52 ? 39 + x : x - 4));
        }
        return r.toString();
    }

    // Utils.decodeSecret (line 2239): the page's own host, which the requests name as Origin and Referer (Android only).
    static String host() {
        StringBuilder h = new StringBuilder(salt("123456789" + HOST_KEY));
        while (h.length() < HOST.length) h.append(h);
        StringBuilder r = new StringBuilder();
        for (int i = 0; i < HOST.length; i++) r.append((char) (HOST[i] ^ h.charAt(i)));
        return r.toString();
    }

    // decode(), line 10897: url-safe base64, XOR with the key; only an http(s) link counts.
    static String decode(String h) {
        byte[] b = base64(h);
        if (b == null) return null;
        StringBuilder r = new StringBuilder();
        for (int i = 0; i < b.length; i++) r.append((char) ((b[i] & 0xff) ^ LINK_KEY.charAt(i % LINK_KEY.length())));
        return r.toString().matches("(?s)https?://.*") ? r.toString() : null;
    }

    // parse(), line 11079: the page's playerData object; null when it has none.
    static JSONObject playerData(String page) {
        Matcher m = DATA.matcher(page.replace("\n", ""));
        try {
            return m.find() ? new JSONObject(m.group(1)) : null;
        } catch (JSONException e) {
            return null;
        }
    }

    // LampaX has these words in the user's language (online_mod_blockedlink).
    static final String BLOCKED = "Sorry, this video is not available in your region";

    // The page's notice when the title is blocked in the user's region, else null. Since December 2026 the whole site is closed
    // to some countries: any title is a "404 Not Found" page whose script says REASON = "geo".
    static String region(String page) {
        Matcher m = REGION.matcher(page.replace("\n", ""));
        return m.find() ? m.group(1) : page.contains("REASON = \"geo\"") ? BLOCKED : null;
    }

    // extractData(), line 11102: season -> episode -> the voices that have it, in the page's order.
    record Voice(String videoId, String voiceId, String name) {}

    static Map<String, Map<String, List<Voice>>> extract(JSONObject json) {
        JSONObject serial = json == null || json.optJSONObject("playlist") == null ? null : json.optJSONObject("playlist").optJSONObject("serial");
        JSONArray list = serial == null ? null : serial.optJSONArray("list");
        if (list == null || list.length() == 0) return null;
        JSONObject voices = json.optJSONObject("voices") == null ? new JSONObject() : json.optJSONObject("voices");
        JSONObject current = json.optJSONObject("playlist").optJSONObject("current");
        int sIndex = current != null && current.optInt("startSeason") > 0 ? current.optInt("startSeason") : 1;
        Map<String, Map<String, List<Voice>>> data = new LinkedHashMap<>();
        for (int s = 0; s < list.length(); s++) {
            String sNum = String.valueOf(sIndex++);
            JSONArray episodes = list.optJSONArray(s);
            int e = 1, spe = 1;
            for (int i = 0; episodes != null && i < episodes.length(); i++) {
                JSONObject ep = episodes.optJSONObject(i);
                boolean spec = ep != null && ep.optInt("spec_ep") != 0;
                String eNum = spec ? "sp" + spe++ : String.valueOf(e++);
                JSONArray vs = ep == null ? null : ep.optJSONArray("voices");
                if (vs == null) continue;
                if (!ep.isNull("num")) eNum = (spec ? "sp" : "") + ep.optString("num");
                for (int k = 0; k < vs.length(); k++) {
                    JSONObject v = vs.optJSONObject(k);
                    if (v == null) continue;
                    String vid = v.isNull("voice_id") ? "" : v.optString("voice_id");
                    String name = vid.isEmpty() ? "" : voices.optString(vid, "").isEmpty() ? "voice " + vid : voices.optString(vid);
                    Map<String, List<Voice>> eps = data.get(sNum);
                    if (eps == null) data.put(sNum, eps = new LinkedHashMap<>());
                    List<Voice> all = eps.get(eNum);
                    if (all == null) eps.put(eNum, all = new ArrayList<>());
                    all.add(new Voice(v.isNull("video_id") ? "" : v.optString("video_id"), vid, name));
                }
            }
        }
        return data;
    }

    // filtred(): the asked episode of the asked season, an item a voice (season 0 / episode 0: the first ones, as for a
    // film asked of a series). The url is the request of its video.
    static List<Plugin.Item> items(JSONObject json, int season, int episode, boolean http) {
        List<Plugin.Item> rows = new ArrayList<>();
        Map<String, Map<String, List<Voice>>> data = extract(json);
        if (data == null || data.isEmpty()) return rows;
        List<String> seasons = new ArrayList<>(data.keySet());
        Collections.sort(seasons, (a, b) -> Integer.parseInt(a) - Integer.parseInt(b));
        String s = season > 0 ? String.valueOf(season) : seasons.get(0);
        Map<String, List<Voice>> eps = data.get(s);
        if (eps == null || eps.isEmpty()) return rows;
        String e = episode > 0 ? String.valueOf(episode) : firstKey(eps.keySet());
        List<Voice> vs = eps.get(e);
        List<String> seen = new ArrayList<>();
        for (Voice v : vs == null ? List.<Voice>of() : vs) {
            if (v.videoId().isEmpty() || seen.contains(v.voiceId())) continue;
            seen.add(v.voiceId());
            rows.add(new Plugin.Item(v.name(), QUALITY, videoUrl(v.videoId(), http), Map.of()));
        }
        return rows;
    }

    // `for (e_num in episodes)` walks the integer-like keys ascending, then the others (sp1...) as they came.
    static String firstKey(Collection<String> keys) {
        String best = null;
        for (String k : keys) if (k.matches("\\d{1,9}") && (best == null || Integer.parseInt(k) < Integer.parseInt(best))) best = k;
        return best != null ? best : keys.iterator().next();
    }

    // parseStream(): the "cc" subtitles, label -> file, a relative one against the videos.php url.
    static List<Plugin.Track> subtitles(JSONObject video, String base) {
        List<Plugin.Track> out = new ArrayList<>();
        JSONObject cc = video.optJSONObject("cc");
        for (Iterator<String> it = cc == null ? List.<String>of().iterator() : cc.keys(); it.hasNext(); ) {
            String label = it.next();
            String link = cc.isNull(label) ? "" : cc.optString(label);
            if (!link.isEmpty()) out.add(new Plugin.Track(label, fix(link, base)));
        }
        return out;
    }

    // Utils.fixLink (line 2509): a link with a scheme stays, else it hangs off the referrer.
    static String fix(String link, String referrer) {
        if (link.isEmpty() || link.contains("://")) return link;
        URI u = URI.create(referrer);
        String origin = u.getScheme() + "://" + u.getRawAuthority();
        if (link.startsWith("//")) return u.getScheme() + ":" + link;
        if (link.startsWith("/")) return origin + link;
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        if (link.startsWith("?")) return origin + path + link;
        return origin + path.substring(0, path.lastIndexOf('/') + 1) + link;
    }

    // JS `b.bandwidth > a.bandwidth` on what parseM3U left: the matched text, or the number 0 when the line had none. Two texts
    // compare as text ("900000" > "1200000"), a text and 0 as numbers.
    static int bandwidth(String a, String b) {
        if (a != null && b != null) return a.compareTo(b);
        return Double.compare(a == null ? 0 : Double.parseDouble(a), b == null ? 0 : Double.parseDouble(b));
    }

    // extractQuality(), line 11202: an HLS master's variants, best first (height, then bandwidth, then label), one a label.
    static List<Plugin.Track> variants(String master, String url) {
        record V(int quality, String bandwidth, String label, String file) {} // bandwidth: null when the line has none
        List<V> all = new ArrayList<>();
        boolean stream = false;
        String bw = null;
        int height = 0;
        for (String raw : master.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#")) {
                if (line.startsWith("#EXT-X-STREAM-INF")) {
                    stream = true;
                    Matcher b = Pattern.compile("\\bBANDWIDTH=(\\d+)\\b").matcher(line);
                    if (b.find()) bw = b.group(1);
                    Matcher r = Pattern.compile("\\bRESOLUTION=(\\d+)x(\\d+)\\b").matcher(line);
                    if (r.find()) height = Integer.parseInt(r.group(2));
                }
            } else if (!line.isEmpty()) {
                if (stream) {
                    int q = height > 1440 && height <= 2160 ? 2160 : height > 1080 && height <= 1440 ? 1440
                        : height > 720 && height <= 1080 ? 1080 : height > 480 && height <= 720 ? 720
                        : height > 360 && height <= 480 ? 480 : height > 240 && height <= 360 ? 360 : height;
                    if (q > 0) all.add(new V(q, bw, q + "p", fix(line, url)));
                }
                stream = false;
                bw = null;
                height = 0;
            }
        }
        Collections.sort(all, (a, b) -> a.quality != b.quality ? b.quality - a.quality : bandwidth(b.bandwidth, a.bandwidth)); // the label is the quality
        List<Plugin.Track> out = new ArrayList<>();
        for (V v : all) if (out.isEmpty() || !out.get(out.size() - 1).label().equals(v.label)) out.add(new Plugin.Track(v.label, v.file));
        return out;
    }
}
