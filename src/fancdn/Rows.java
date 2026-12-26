package lampax.fancdn;

import java.io.ByteArrayOutputStream;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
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
 * The pure part of FanCDN (online_mod.js fancdn, lines 9325-9989), moved here with it from the app: the search form and the player
 * requests, the choice of the site's card for the title, the player JSON's seasons, voices and episodes as items, and a file's
 * qualities and subtitles.
 */
final class Rows {
    private Rows() {}

    static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36"; // Utils.baseUserAgent
    static final String QUALITY = "360p ~ 1080p"; // filtred(), lines 9871 and 9880
    static final String AUTH = "Authorization required FanSerials"; // online_mod_authorization_required + ' FanSerials'
    static final String DOWN = "FanCDN doesn't answer";
    static final String NO_LINK = "Failed to fetch link"; // online_mod_nolink
    static final String NO_COOKIE = "The site gave no cookie";

    // java.util.Base64 came with Android 8, android.util's isn't on the computer the tests run on. null: not base64.
    private static String b64(String s) {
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
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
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

    // Utils.fanserialsHost (line 2217): the same site as FanSerials' own page, its own byte array.
    private static final int[] HOST = {95, 57, 28, 42, 55, 125, 28, 124, 75, 83, 86, 35, 27, 63, 54, 46, 82, 63, 9, 27, 88, 63, 15};
    private static final String HOST_KEY = b64("RnVja0Zhbg==");

    static String host() {
        StringBuilder h = new StringBuilder(salt("123456789" + HOST_KEY));
        while (h.length() < HOST.length) h.append(h);
        StringBuilder r = new StringBuilder();
        for (int i = 0; i < HOST.length; i++) r.append((char) (HOST[i] ^ h.charAt(i)));
        return r.toString();
    }

    // The site's own address and the Referer of every request but the player's: host + "/".
    static String ref() {
        return host() + "/";
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e); // UTF-8 is always there
        }
    }

    // search(), line 9473: the search form's address and its body.
    static String searchUrl() {
        return ref() + "index.php?do=search";
    }

    static String searchBody(String title) {
        return "do=search&subaction=search&search_start=0&full_search=1&result_from=1&story=" + enc(title).replace("+", "%20")
            + "&titleonly=3&searchuser=&replyless=0&replylimit=0&searchdate=0&beforeafter=after&sortby=title&resorder=asc&showposts=0&catlist%5B%5D=10";
    }

    // Line 9348: the saved cookie gets a PHPSESSID in front when it has none; no saved cookie: the site wants a sign-in.
    static String cookie(String saved, String randomHex) {
        String c = saved == null ? "" : saved;
        return c.contains("PHPSESSID=") ? c : "PHPSESSID=" + randomHex + (c.isEmpty() ? "" : "; " + c);
    }

    // The headers of every request: the site's own, and the cookie when there is one.
    static Map<String, String> headers(String referer, String cookie) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Origin", host());
        h.put("Referer", referer);
        h.put("User-Agent", UA);
        if (cookie != null) h.put("Cookie", cookie);
        return h;
    }

    // fancdnFillCookie (line 9993): the login form, the site's own error block, and the Set-Cookie lines kept as name -> value.
    static String loginForm(String login, String password) {
        return "login_name=" + enc(login) + "&login_password=" + enc(password) + "&login=submit";
    }

    private static final Pattern FORM_ERROR = Pattern.compile("<div class=\"berrors-inner\">[^<]*<b class=\"berrors-title\">[^<]*</b>[^<]*</div>");

    // The site's error block as text (the plugin shows its html), null when the page has none.
    static String formError(String body) {
        Matcher m = FORM_ERROR.matcher(body == null ? "" : body.replace("\n", ""));
        return m.find() ? m.group().replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim() : null;
    }

    // "name=value; Path=/": the first part's name and the text up to its next "=" (as the plugin's split does); "deleted" drops it.
    static void keepCookies(Map<String, String> values, List<String> setCookies) {
        for (String line : setCookies) {
            String[] parts = line.split(";", -1)[0].split("=", -1);
            if (parts[0].isEmpty()) continue;
            if (parts.length > 1 && parts[1].equals("deleted")) values.remove(parts[0]);
            else values.put(parts[0], parts.length > 1 ? parts[1] : "");
        }
    }

    // The jar as one Cookie text, without the session id; plain: also without the names that start with "__".
    static String cookieText(Map<String, String> values, boolean plain) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> e : values.entrySet()) {
            if (e.getKey().equals("PHPSESSID") || plain && e.getKey().startsWith("__")) continue;
            out.append(out.length() == 0 ? "" : "; ").append(e.getKey()).append('=').append(e.getValue());
        }
        return out.toString();
    }

    // One card of the site's search answer: year 0 when it names none.
    record Card(int year, String title, String orig, String link) {}

    private static final Pattern ITEM = Pattern.compile(
        "<div class=\"item-search-header\">\\s*<h2>\\s*<a ([^>]*)>([^<]*)</a>\\s*</h2>\\s*<div class=\"name-origin-search\">([^<]*)</div>");
    private static final Pattern HREF = Pattern.compile("href\\s*=\\s*([\"'])(.*?)\\1");
    private static final Pattern YEAR = Pattern.compile("^(.*)\\((\\d{4}\\s*)\\)$");

    private static String text(String html) { // jQuery .text(): the entities decoded
        return html.replace("&amp;", "&").replace("&quot;", "\"").replaceAll("&#0?39;", "'").replace("&lt;", "<").replace("&gt;", ">").trim();
    }

    // search() success + display() first map: the cards of the answer, in its order; empty: the answer had no card.
    static List<Card> cards(String page) {
        List<Card> out = new ArrayList<>();
        Matcher m = ITEM.matcher((page == null ? "" : page).replace("\n", ""));
        while (m.find()) {
            Matcher h = HREF.matcher(m.group(1));
            String orig = text(m.group(3));
            int year = 0;
            Matcher y = YEAR.matcher(orig);
            if (y.find()) {
                year = Integer.parseInt(y.group(2).trim());
                orig = y.group(1).trim();
            }
            out.add(new Card(year, text(m.group(2)), orig, h.find() ? h.group(2) : ""));
        }
        return out;
    }

    // component.normalizeTitle: lower case, one dash, "е" for "ё", the punctuation a space.
    private static final Pattern JUNK = Pattern.compile("[\\s.,:;’'`!?]+");
    private static final Pattern DASHES = Pattern.compile("[\\-‐-―⸺⸻﹘﹣－]+");

    static String norm(String s) {
        String t = DASHES.matcher(s.toLowerCase(java.util.Locale.ROOT)).replaceAll("-").replace('ё', 'е');
        return JUNK.matcher(t).replaceAll(" ").trim();
    }

    private static boolean any(List<String> strings, List<String> titles, boolean exact) {
        for (String t : titles) {
            if (t == null || t.isEmpty()) continue;
            for (String s : strings) {
                if (s == null || s.isEmpty()) continue;
                String a = norm(s), b = norm(t);
                if (exact ? a.equals(b) : a.contains(b)) return true;
            }
        }
        return false;
    }

    private static List<String> list(String a, String b) {
        List<String> out = new ArrayList<>();
        out.add(a);
        out.add(b);
        return out;
    }

    // display(): the card that is the title, or null (then every card is the list to choose from). year 0: unknown.
    static Card pick(List<Card> items, List<String> originals, String title, int year) {
        List<Card> cards = items;
        boolean sure = false;
        if (!cards.isEmpty()) {
            if (!originals.isEmpty()) {
                List<Card> tmp = new ArrayList<>();
                for (Card c : cards) if (any(list(c.orig(), c.title()), originals, false)) tmp.add(c);
                if (!tmp.isEmpty()) {
                    cards = tmp;
                    sure = true;
                }
            }
            if (!title.isEmpty()) {
                List<Card> tmp = new ArrayList<>();
                for (Card c : cards) if (any(list(c.title(), c.orig()), Collections.singletonList(title), false)) tmp.add(c);
                if (!tmp.isEmpty()) {
                    cards = tmp;
                    sure = true;
                }
            }
            if (cards.size() > 1 && year > 0) {
                List<Card> tmp = new ArrayList<>();
                for (Card c : cards) if (c.year() == year) tmp.add(c);
                if (tmp.isEmpty()) for (Card c : cards) if (c.year() > 0 && c.year() > year - 2 && c.year() < year + 2) tmp.add(c);
                if (!tmp.isEmpty()) cards = tmp;
            }
        }
        if (cards.size() != 1 || !sure) return null;
        Card c = cards.get(0);
        if (year > 0 && c.year() > 0) sure = c.year() > year - 2 && c.year() < year + 2;
        if (sure) {
            sure = !originals.isEmpty() && any(list(c.orig(), c.title()), originals, true);
            sure |= !title.isEmpty() && any(list(c.title(), c.orig()), Collections.singletonList(title), true);
        }
        return sure ? c : null;
    }

    // display(): every card is a line of the list (component.similars); the link is the key and opens it.
    static List<Plugin.Choice> choices(List<Card> items) {
        List<Plugin.Choice> out = new ArrayList<>();
        for (Card c : items) out.add(new Plugin.Choice(c.link(), c.title(), c.orig(), c.year() > 0 ? String.valueOf(c.year()) : "", 0, 0));
        return out;
    }

    // Utils.fixLink (line 2509): a link with a scheme stays, else it hangs off the referrer.
    static String fix(String link, String referrer) {
        if (link.isEmpty() || referrer == null || referrer.isEmpty() || link.contains("://")) return link;
        URI u = URI.create(referrer);
        String origin = u.getScheme() + "://" + u.getRawAuthority();
        if (link.startsWith("//")) return u.getScheme() + ":" + link;
        if (link.startsWith("/")) return origin + link;
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        if (link.startsWith("?")) return origin + path + link;
        return origin + path.substring(0, path.lastIndexOf('/') + 1) + link;
    }

    private static final Pattern PLAYER = Pattern.compile("<iframe +id=\"iframe-player\" +src=\" *(/movies/(\\d+)[^\"]*)\"");

    // getPage() success: the player's iframe src (with its kp), null when the page has none.
    record Player(String src, String kp) {}

    static Player player(String page) {
        Matcher m = PLAYER.matcher((page == null ? "" : page).replace("\n", ""));
        return m.find() ? new Player(m.group(1), m.group(2)) : null;
    }

    // The player's address: film.php?kp=<kp>, the token after the iframe src's "?" added.
    static String playerUrl(Player p) {
        String token = token(p);
        return ref() + "film.php?kp=" + p.kp() + (token.isEmpty() ? "" : "&" + token);
    }

    // What the plugin keeps as online_mod_fancdn_token (line 9517).
    static String token(Player p) {
        int pos = p.src().indexOf('?');
        return pos == -1 ? "" : p.src().substring(pos + 1);
    }

    // parse(): the answer is a non-empty array, else there is nothing.
    static JSONArray list(String body) {
        try {
            JSONArray a = new JSONArray(body == null ? "" : body.trim());
            return a.length() > 0 ? a : null;
        } catch (JSONException e) {
            return null;
        }
    }

    private static String str(JSONObject o, String k) {
        return o == null || o.isNull(k) ? "" : o.optString(k, "");
    }

    private static boolean has(JSONObject o, String k) { // JS truthy for the keys read here
        return o != null && !o.isNull(k) && !str(o, k).isEmpty() && !str(o, k).equals("0") && !str(o, k).equals("false");
    }

    private static String name(JSONObject t) { // t.title || t.comment || ''
        return has(t, "title") ? str(t, "title") : str(t, "comment");
    }

    // `for (k in object)`: the integer-like keys ascending, then the others as they came (FanSerials' reading of it).
    private static List<String> keys(JSONObject o) {
        List<String> all = new ArrayList<>();
        if (o != null) for (Iterator<String> it = o.keys(); it.hasNext(); ) all.add(it.next());
        List<String> ints = new ArrayList<>();
        for (String k : all) if (k.matches("\\d{1,9}")) ints.add(k);
        Collections.sort(ints, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return Integer.compare(Integer.parseInt(a), Integer.parseInt(b));
            }
        });
        for (String k : all) if (!k.matches("\\d{1,9}")) ints.add(k);
        return ints;
    }

    private static double num(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    // filter(): the season numbers of the list, sorted by `a - b`.
    static List<String> seasons(JSONArray extract) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < extract.length(); i++) {
            JSONObject t = extract.optJSONObject(i);
            if (t != null && t.optJSONObject("folder") != null) for (String s : keys(t.optJSONObject("folder"))) if (!out.contains(s)) out.add(s);
        }
        Collections.sort(out, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return Double.isNaN(num(a)) || Double.isNaN(num(b)) ? 0 : Double.compare(num(a), num(b));
            }
        });
        return out;
    }

    // An item's url is the file; its subtitles' text goes after a line feed (no link has one), as the open() needs both.
    static String pack(String file, String subtitles) {
        return subtitles.isEmpty() ? file : file + "\n" + subtitles;
    }

    static String fileOf(String url) {
        int i = url.indexOf('\n');
        return i < 0 ? url : url.substring(0, i);
    }

    static String subtitlesOf(String url) {
        int i = url.indexOf('\n');
        return i < 0 ? "" : url.substring(i + 1);
    }

    // filtred() with every voice of the season: the asked episode of the asked season, an item a voice (season/episode 0:
    // the first ones); an item with a file and no folder is an item of its own. select: the title shown (a film item without a name).
    static List<Plugin.Item> items(JSONArray extract, int season, int episode, String select) {
        List<Plugin.Item> items = new ArrayList<>();
        if (extract == null) return items;
        List<String> seasons = seasons(extract);
        String sNum = season > 0 ? String.valueOf(season) : seasons.isEmpty() ? "" : seasons.get(0);
        Map<String, String> voices = new LinkedHashMap<>(); // the season's voices by id, the first item's name
        for (int i = 0; i < extract.length(); i++) {
            JSONObject t = extract.optJSONObject(i);
            if (t != null && t.optJSONObject("folder") != null && t.optJSONObject("folder").has(sNum) && !voices.containsKey(str(t, "id"))) voices.put(str(t, "id"), name(t));
        }
        for (int i = 0; i < extract.length(); i++) {
            JSONObject data = extract.optJSONObject(i);
            if (data == null) continue;
            JSONObject folder = data.optJSONObject("folder");
            if (folder != null) {
                // v_info.id == data.id: an item without an id never matches (undefined == '' is false)
                if (data.isNull("id") || !data.has("id") || !voices.containsKey(str(data, "id"))) continue;
                JSONObject s = folder.optJSONObject(sNum);
                JSONObject eps = s == null ? null : s.optJSONObject("folder");
                String eNum = null;
                for (String k : keys(eps)) {
                    JSONObject e = eps.optJSONObject(k);
                    if (!has(e, "file")) continue;
                    if (episode > 0 ? k.equals(String.valueOf(episode)) : eNum == null) {
                        eNum = k;
                        items.add(new Plugin.Item(voices.get(str(data, "id")), QUALITY, pack(str(e, "file"), str(e, "subtitles")), Collections.<String, String>emptyMap()));
                    }
                }
            } else if (has(data, "file")) {
                String t = name(data).isEmpty() ? select : name(data);
                items.add(new Plugin.Item(t, QUALITY, pack(str(data, "file"), str(data, "subtitles")), Collections.<String, String>emptyMap()));
            }
        }
        return items;
    }

    // component.parsePlaylist (line 20178): "[label]link or link,[label]{voice}link; ..." as items.
    record Entry(String label, String voice, List<String> links) {}

    static List<Entry> playlist(String str) {
        List<Entry> pl = new ArrayList<>();
        if (str == null || !str.startsWith("[")) return pl;
        for (String raw : str.substring(1).split(", *\\[")) {
            String item = raw.trim();
            if (item.endsWith(",")) item = item.substring(0, item.length() - 1).trim();
            int end = item.indexOf(']');
            if (end < 0) continue;
            String label = item.substring(0, end).trim();
            if (end + 1 < item.length() && item.charAt(end + 1) == '{') {
                for (String vraw : item.substring(end + 2).split("; *\\{")) {
                    String v = vraw.trim();
                    if (v.endsWith(";")) v = v.substring(0, v.length() - 1).trim();
                    int vend = v.indexOf('}');
                    if (vend >= 0) add(pl, new Entry(label, v.substring(0, vend).trim(), links(v.substring(vend + 1))));
                }
            } else {
                add(pl, new Entry(label, null, links(item.substring(end + 1))));
            }
        }
        return pl;
    }

    private static void add(List<Entry> pl, Entry e) {
        if (!e.links().isEmpty()) pl.add(e); // an entry with no link is no entry
    }

    private static List<String> links(String s) {
        List<String> out = new ArrayList<>();
        for (String l : s.split(" or ")) if (!l.trim().isEmpty()) out.add(l.trim());
        return out;
    }

    // Utils.fixLinkProtocol(link, prefer_http, true).
    static String protocol(String link, boolean http) {
        if (link == null || link.isEmpty()) return link;
        if (link.startsWith("//")) return (http ? "http:" : "https:") + link;
        return http ? link.replaceFirst("https://", "http://") : link;
    }

    // A stream's link with its label and the height the sort goes by (NaN: none).
    record Quality(String label, double quality, String file) {}

    // The items' sort: quality descending, then label descending; a NaN quality falls through to the label, as in JS.
    // Insertion sort: the comparator is not transitive with NaN, which a library sort may reject.
    private static void sort(List<Quality> items) {
        for (int i = 1; i < items.size(); i++) {
            Quality x = items.get(i);
            int j = i - 1;
            while (j >= 0 && after(items.get(j), x)) {
                items.set(j + 1, items.get(j));
                j--;
            }
            items.set(j + 1, x);
        }
    }

    private static boolean after(Quality a, Quality b) { // the JS comparator(a, b) > 0 with a before b
        if (b.quality() > a.quality()) return true;
        if (b.quality() < a.quality()) return false;
        return b.label().compareTo(a.label()) > 0;
    }

    // extractItemsPlaylist(), line 9655.
    static List<Quality> playlistItems(String str, boolean http) {
        List<Quality> out = new ArrayList<>();
        for (Entry it : playlist(str)) {
            Matcher q = Pattern.compile("(\\d\\d\\d+)").matcher(it.label());
            out.add(new Quality(it.label(), q.find() ? Double.parseDouble(q.group(1)) : Double.NaN, protocol(it.links().get(0), http)));
        }
        sort(out);
        return out;
    }

    // extractItems(), line 9616: an HLS master's lines (every line that is no comment is one), the height from RESOLUTION,
    // a bigger number before the dot of the link's name (up to 4320) wins.
    static List<Quality> m3uItems(String master, String url) {
        List<Quality> out = new ArrayList<>();
        int height = 0;
        for (String raw : master == null ? new String[0] : master.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#")) {
                if (line.startsWith("#EXT-X-STREAM-INF")) {
                    Matcher r = Pattern.compile("\\bRESOLUTION=(\\d+)x(\\d+)\\b").matcher(line);
                    if (r.find()) height = Integer.parseInt(r.group(2));
                }
            } else if (!line.isEmpty()) {
                int q = height;
                Matcher alt = Pattern.compile("\\b(\\d\\d\\d+)\\.").matcher(line);
                if (alt.find()) {
                    long h = Long.parseLong(alt.group(1));
                    if (h > q && h <= 4320) q = (int) h;
                }
                out.add(new Quality(q > 0 ? q + "p" : QUALITY, q, fix(line, url)));
                height = 0;
            }
        }
        sort(out);
        return out;
    }

    // The label -> file map of the items (a later item of a label replaces the file, the label keeps its place).
    static List<Plugin.Track> tracks(List<Quality> items) {
        Map<String, String> m = new LinkedHashMap<>();
        for (Quality q : items) m.put(q.label(), q.file());
        List<Plugin.Track> out = new ArrayList<>();
        for (Map.Entry<String, String> e : m.entrySet()) out.add(new Plugin.Track(e.getKey(), e.getValue()));
        return out;
    }

    // getStreamM3U(), line 9715: the manifest's suffix is cut, then the variant name /720xxx.m3u8 becomes /hlsxxx.m3u8.
    static String cut(String file) {
        return file.replaceFirst("\\.mp4:hls:manifest", "");
    }

    static String hls(String cut) {
        return cut.replaceFirst("/\\d\\d\\d+([^/]*\\.m3u8)$", "/hls$1");
    }

    // parseSubs(), line 9766: the subtitles' text as named files, a relative one against url.
    static List<Plugin.Track> subtitles(String str, String url, boolean http) {
        List<Plugin.Track> out = new ArrayList<>();
        for (Entry it : playlist(str)) out.add(new Plugin.Track(it.label(), fix(protocol(it.links().get(0), http), url)));
        return out;
    }
}
