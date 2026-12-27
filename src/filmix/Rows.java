package lampax.filmix;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The pure part of Filmix (online_mod.js filmix, lines 8041-8700, and its settings, 8700-8900), moved here with it from the app: the
 * app API's requests (it has no https: the certificate names another host), the plugin's choice of the card a title means, the rows
 * a post's player_links give (a voice a row, the best quality the account's tier allows), and the device-code sign-in's answers. The
 * plugin's "abuse" path (a second, proxied token that swaps the mirror's /s/ path) is never on: its proxy is empty (line 2416), so
 * it is not ported.
 */
final class Rows {
    private Rows() {}

    static final String API = "http://filmixapp.cyou/api/v2/"; // line 2328
    static final String SITE = "https://filmix.gg"; // line 2324
    static final String APP_UA = "okhttp/3.10.0"; // line 2336: the Filmix Android app's
    static final String SITE_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/153.0.0.0 Safari/537.36";
    static final String ANON = "aaaabbbbccccddddeeeeffffaaaabbbb"; // the token of a device with no account
    static final int FREE = 480; // the plugin's quality ceiling until a profile says more (line 8099)
    static final String DOWN = "Filmix doesn't answer";
    static final String BLOCKED = "Filmix: not available at the copyright holders' request";
    static final String DEVICE_TEXT = "Enter it at " + SITE + "/consoles in your authorized account!";
    static final String REFUSED = "Authorization failed"; // network_401

    private static final Pattern JUNK = Pattern.compile("[\\s.,:;’'`!?]+");
    private static final Pattern DASHES = Pattern.compile("[\\-‐-―⸺⸻﹘﹣－]+");
    private static final Pattern YEAR_LIKE = Pattern.compile("(?<![A-Za-z0-9_])(\\d{4,})(?![A-Za-z0-9_])"); // JS \b is ASCII
    private static final Pattern BRACKET = Pattern.compile("\\[([\\d,]*)\\]\\.mp4", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRACKETED = Pattern.compile("\\[[\\d,]*\\](\\.mp4)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SLOT = Pattern.compile("%s(\\.mp4)", Pattern.CASE_INSENSITIVE);
    private static final Pattern S_E = Pattern.compile("s(\\d+)e(\\d+)_%s\\.mp4", Pattern.CASE_INSENSITIVE);

    // line 2331: the fake device the app API asks for; token "" for a token request.
    static String query(String devId, String token) {
        return "?user_dev_id=" + devId + "&user_dev_name=Xiaomi&user_dev_token=" + encode(token) // typed by hand: a space in it made an exception that named it
            + "&user_dev_vendor=Xiaomi&user_dev_os=14&user_dev_apk=2.2.0&app_lang=ru-rRU";
    }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); // encodeURIComponent
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e); // UTF-8 is always there
        }
    }

    // line 19802 cleanTitle, then the plugin's year handling: a number of 4+ digits is a "+", except the card's own year at the end.
    static String cleanTitle(String title, int year) {
        String t = JUNK.matcher(title).replaceAll(" ").trim();
        t = YEAR_LIKE.matcher(t).replaceAll("+$1");
        return year > 0 ? t.replaceFirst(" \\+" + year + "$", " " + year) : t;
    }

    static String searchUrl(String devId, String token, String clean) {
        return API + "search" + query(devId, token.isEmpty() ? ANON : token) + "&story=" + encode(clean);
    }

    static String siteSearchUrl(String clean) {
        return SITE + "/api/v2/suggestions?search_word=" + encode(clean);
    }

    static String postUrl(String devId, String token, int id) {
        return API + "post/" + id + query(devId, token.isEmpty() ? ANON : token);
    }

    static String profileUrl(String devId, String token) {
        return API + "user_profile" + query(devId, token);
    }

    static String tokenRequestUrl(String devId) {
        return API + "token_request" + query(devId, "");
    }

    private static String str(JSONObject o, String k) {
        return o == null || o.isNull(k) ? "" : o.optString(k);
    }

    // The plugin's normalizeTitle: lower case, one dash, "е" for "ё", the punctuation a space.
    static String norm(String s) {
        String t = DASHES.matcher(s.toLowerCase(Locale.ROOT)).replaceAll("-").replace('ё', 'е');
        return JUNK.matcher(t).replaceAll(" ").trim();
    }

    // The year a card has: its own, else the tail of its alt_name ("komandante-2013"); 0: none.
    private static int yearOf(JSONObject c) {
        int y = c.optInt("year");
        if (y > 0) return y;
        String alt = str(c, "alt_name");
        try {
            return Integer.parseInt(alt.substring(alt.lastIndexOf('-') + 1).trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static List<String> names(JSONObject c) {
        // display(): c.orig_title stays as the answer gave it, else original_title, else original_name
        String orig = !str(c, "orig_title").isEmpty() ? str(c, "orig_title") : !str(c, "original_title").isEmpty() ? str(c, "original_title") : str(c, "original_name");
        List<String> out = new ArrayList<>();
        out.add(str(c, "title"));
        out.add(orig);
        return out;
    }

    private static boolean has(List<String> strings, List<String> titles, boolean whole) {
        for (String t : titles) {
            if (t.isEmpty()) continue;
            for (String s : strings) {
                if (s.isEmpty()) continue;
                if (whole ? norm(s).equals(norm(t)) : norm(s).contains(norm(t))) return true;
            }
        }
        return false;
    }

    private static boolean near(int year, int of) {
        return year > 0 && year > of - 2 && year < of + 2;
    }

    // The plugin's display(): the cards that contain a title of the card (its original names, then the shown one),
    // narrowed by the year (exact, else within one); the post is taken only when exactly one card is left, sure, with a
    // year within one (if both have one) and a name equal to a title of the card. Otherwise 0: choices() is the list.
    static int pick(JSONArray items, List<String> originals, String title, int year) {
        List<JSONObject> cards = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) if (items.optJSONObject(i) != null) cards.add(items.optJSONObject(i));
        List<String> shown = title == null || title.isEmpty() ? Collections.<String>emptyList() : Collections.singletonList(title);
        boolean sure = false;
        for (List<String> want : List.of(originals, shown)) {
            if (want.isEmpty()) continue;
            List<JSONObject> tmp = new ArrayList<>();
            for (JSONObject c : cards) if (has(names(c), want, false)) tmp.add(c);
            if (!tmp.isEmpty()) {
                cards = tmp;
                sure = true;
            }
        }
        if (cards.size() > 1 && year > 0) {
            List<JSONObject> tmp = new ArrayList<>();
            for (JSONObject c : cards) if (yearOf(c) == year) tmp.add(c);
            if (tmp.isEmpty()) for (JSONObject c : cards) if (near(yearOf(c), year)) tmp.add(c);
            if (!tmp.isEmpty()) cards = tmp;
        }
        if (cards.size() != 1 || !sure) return 0;
        JSONObject c = cards.get(0);
        if (year > 0 && yearOf(c) > 0 && !near(yearOf(c), year)) return 0;
        return has(names(c), originals, true) || has(names(c), shown, true) ? c.optInt("id") : 0;
    }

    // display(): every card of the answer, in its order, is a line of the list (component.similars): the post id is the key.
    static List<Plugin.Choice> choices(JSONArray items) {
        List<Plugin.Choice> out = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject c = items.optJSONObject(i);
            if (c == null) continue;
            String title = str(c, "title"), orig = names(c).get(1);
            int y = yearOf(c);
            JSONObject last = c.optJSONObject("last_episode");
            out.add(new Plugin.Choice(String.valueOf(c.optInt("id")), title, orig, y > 0 ? String.valueOf(y) : "", last == null ? 0 : last.optInt("season"),
                last == null ? 0 : last.optInt("episode")));
        }
        return out;
    }

    // JS for..in over an object or an array: the keys in order.
    private static List<String> keys(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof JSONObject) for (Iterator<String> it = ((JSONObject) o).keys(); it.hasNext();) out.add(it.next());
        else if (o instanceof JSONArray) for (int i = 0; i < ((JSONArray) o).length(); i++) out.add(String.valueOf(i));
        return out;
    }

    private static Object child(Object o, String key) {
        if (o instanceof JSONObject) return ((JSONObject) o).opt(key);
        if (o instanceof JSONArray) return ((JSONArray) o).opt(Integer.parseInt(key));
        return null;
    }

    private static int number(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (RuntimeException e) {
            return -1;
        }
    }

    // A link as the plugin takes it: "//host/…" gets https (Utils.fixLinkProtocol, prefer_http: http).
    static String https(String link, boolean http) {
        if (link == null || link.isEmpty()) return link;
        if (link.startsWith("//")) return (http ? "http:" : "https:") + link;
        return http ? link.replaceFirst("https://", "http://") : link;
    }

    // The qualities at or under the ceiling, best first.
    private static List<Integer> allowed(List<Integer> all, int cap) {
        List<Integer> out = new ArrayList<>();
        for (int q : all) if (q > 0 && q <= cap) out.add(q);
        Collections.sort(out, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return b - a;
            }
        });
        return out;
    }

    private static String csv(List<Integer> qs) {
        StringBuilder b = new StringBuilder();
        for (int q : qs) b.append(b.length() == 0 ? "" : ",").append(q);
        return b.toString();
    }

    // An item's url is the link with its "%s" slot, then after a line feed (no link has one) the qualities it has: open() needs both.
    private static Plugin.Item item(String voice, int best, String url, List<Integer> qs) {
        String csv = csv(qs);
        return new Plugin.Item(voice(voice), best + "p", csv.isEmpty() ? url : url + "\n" + csv, Collections.<String, String>emptyMap());
    }

    // Filmix writes the quality into the voice («LostFilm, 4K», «LostFilm (4K)»): the badge says it, the name is the voice
    // (the owner's call, 2026-12-09), so it merges with the other sources' «LostFilm».
    private static final Pattern QUALITY = Pattern.compile("\\s*(?:,\\s*(?:4k|uhd|2160p?)|[(\\[]\\s*(?:4k|uhd|2160p?)\\s*[)\\]])\\s*$", Pattern.CASE_INSENSITIVE);

    static String voice(String name) {
        String v = QUALITY.matcher(name).replaceFirst("");
        return v.isEmpty() ? name : v;
    }

    // The voice's name as the list shows it (Lampa.Utils.shortText, 50).
    private static String shorten(String voice) {
        return voice.length() > 50 ? voice.substring(0, 50) + "..." : voice;
    }

    // online_mod.js checkAbuse() (line 8406): the copyright-block placeholder Filmix serves in player_links.movie when a
    // title is taken down. The owner's call (2026-12-13, not in online_mod.js, which lists the stub when its abuse proxy
    // is empty): drop the stub instead of offering it as a playable voice, and report the post as blocked.
    static boolean isAbuse(JSONObject file) {
        return file != null && "Заблокировано правообладателем!".equals(str(file, "translation"))
            && str(file, "link").contains("/abuse_");
    }

    static boolean blocked(JSONObject post) {
        JSONObject links = post == null ? null : post.optJSONObject("player_links");
        if (links == null || !keys(links.opt("playlist")).isEmpty()) return false;
        Object movie = links.opt("movie");
        boolean abuse = false;
        for (String id : keys(movie)) {
            Object f = child(movie, id);
            if (!(f instanceof JSONObject)) continue;
            if (isAbuse((JSONObject) f)) abuse = true;
            else return false;
        }
        return abuse;
    }

    // The post's items for the asked episode (season 0 or none: a film; a series asked for a film gets its first
    // season's first episode). A film: an item per translation. A series: an item per voice of the season that has the
    // episode. cap: the account's ceiling (extractData's filmix_max_qualitie); an item's quality is the best at or under it.
    static List<Plugin.Item> items(JSONObject post, int cap, int season, int episode, String film, boolean http) {
        List<Plugin.Item> out = new ArrayList<>();
        JSONObject links = post == null ? null : post.optJSONObject("player_links");
        if (links == null) return out;
        Object playlist = links.opt("playlist");
        if (!keys(playlist).isEmpty()) {
            int seasonNo = 0;
            int firstSeason = Integer.MIN_VALUE;
            for (String seasonId : keys(playlist)) { // pass 1: the season's number as the plugin names it
                ++seasonNo;
                int n = number(seasonId);
                if (firstSeason == Integer.MIN_VALUE) firstSeason = n < 0 ? seasonNo : n;
            }
            int wantSeason = season < 1 ? firstSeason : season;
            seasonNo = 0;
            for (String seasonId : keys(playlist)) {
                ++seasonNo;
                Object voices = child(playlist, seasonId);
                for (String voice : keys(voices)) {
                    Object episodes = child(voices, voice);
                    int episodeNo = 0;
                    int firstEpisode = Integer.MIN_VALUE;
                    for (String episodeId : keys(episodes)) {
                        ++episodeNo;
                        JSONObject file = episodes instanceof JSONObject ? ((JSONObject) episodes).optJSONObject(episodeId)
                            : ((JSONArray) episodes).optJSONObject(Integer.parseInt(episodeId));
                        if (file == null) continue;
                        List<Integer> qs = new ArrayList<>();
                        JSONArray raw = file.optJSONArray("qualities");
                        for (int i = 0; raw != null && i < raw.length(); i++) qs.add(raw.optInt(i, -1));
                        qs = allowed(qs, cap);
                        if (qs.isEmpty()) continue; // no quality the account may play: the plugin drops it
                        String url = https(str(file, "link"), http);
                        int s = number(seasonId);
                        int e = number(episodeId);
                        if (s < 0 || e < 0) {
                            String tail = url.substring(Math.max(0, url.lastIndexOf('/')));
                            Matcher m = S_E.matcher(tail);
                            if (m.find()) {
                                s = Integer.parseInt(m.group(1));
                                e = Integer.parseInt(m.group(2));
                            }
                        }
                        if (s < 0) s = seasonNo;
                        if (e < 0) e = episodeNo;
                        if (firstEpisode == Integer.MIN_VALUE) firstEpisode = e;
                        int wantEpisode = season < 1 ? firstEpisode : episode;
                        if (s == wantSeason && e == wantEpisode) {
                            out.add(item(shorten(voice), qs.get(0), url, qs));
                            break;
                        }
                    }
                }
            }
            return out;
        }
        Object movie = links.opt("movie");
        for (String id : keys(movie)) {
            Object f = child(movie, id);
            if (!(f instanceof JSONObject) || isAbuse((JSONObject) f)) continue;
            JSONObject file = (JSONObject) f;
            String url = https(str(file, "link"), http);
            int best = cap;
            List<Integer> qs = new ArrayList<>();
            Matcher m = BRACKET.matcher(url);
            if (m.find()) {
                List<Integer> all = new ArrayList<>();
                for (String q : m.group(1).split(",")) all.add(number(q));
                qs = allowed(all, cap);
                if (qs.isEmpty()) continue; // see above
                best = qs.get(0);
            }
            String voice = str(file, "translation");
            out.add(item(voice.isEmpty() ? film : voice, best, BRACKETED.matcher(url).replaceFirst("%s$1"), qs));
        }
        return out;
    }

    static String linkOf(String url) {
        int i = url.indexOf('\n');
        return i < 0 ? url : url.substring(0, i);
    }

    // The item's qualities, best first, each its own link (getFile): empty when the post named none.
    static List<Plugin.Track> qualities(String url) {
        List<Plugin.Track> out = new ArrayList<>();
        int i = url.indexOf('\n');
        if (i < 0) return out;
        for (String q : url.substring(i + 1).split(",")) out.add(new Plugin.Track(q + "p", SLOT.matcher(linkOf(url)).replaceFirst(q + "$1")));
        return out;
    }

    // The item's own link: its best quality's.
    static String link(String url) {
        List<Plugin.Track> q = qualities(url);
        return q.isEmpty() ? linkOf(url) : q.get(0).url();
    }

    // The ceiling a profile gives (find()): 720 with an account, 1080 Pro, 2160 Pro+; the free one's when it names none.
    static int cap(JSONObject profile) {
        JSONObject u = profile == null ? null : profile.optJSONObject("user_data");
        if (u == null) return FREE;
        return u.optBoolean("is_pro_plus") ? 2160 : u.optBoolean("is_pro") ? 1080 : 720;
    }

    // token_request's answer: {"status":"ok","code":…,"user_code":…}. code is the token the polls ask with, user_code
    // is what the user types at the site; null when the answer is no such thing.
    record Device(String token, String userCode) {}

    static Device device(String body) {
        try {
            JSONObject o = new JSONObject(body);
            if (!"ok".equals(str(o, "status")) || str(o, "code").isEmpty() || str(o, "user_code").isEmpty()) return null;
            return new Device(str(o, "code"), str(o, "user_code"));
        } catch (JSONException e) {
            return null;
        }
    }

    // user_profile's user_data, kept as the plugin keeps it; null when the answer has none (a token not yet accepted).
    static JSONObject userData(String body) {
        try {
            return new JSONObject(body).optJSONObject("user_data");
        } catch (JSONException e) {
            return null;
        }
    }

    // The status line of the settings page (showStatus): "login - PRO to - date". to, none: the words in the user's language.
    static String status(JSONObject u, String to, String none) {
        if (u == null || str(u, "login").isEmpty()) return none;
        if (u.optBoolean("is_pro")) return str(u, "login") + " - PRO " + to + " - " + str(u, "pro_date");
        if (u.optBoolean("is_pro_plus")) return str(u, "login") + " - PRO_PLUS " + to + " - " + str(u, "pro_date");
        return str(u, "login") + " - NO PRO";
    }
}
