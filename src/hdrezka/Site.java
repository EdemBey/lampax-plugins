package lampax.hdrezka;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import local.lampanative.Plugin;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * The pure part of HDrezka (what the app's RezkaSite and the parsing half of Rezka were): the site's address and the check of a
 * page link the search names, the search's cards and the choice among them, the page's voices and episode tabs, the playlist
 * the CDN answers with, the cookies and Anubis' bot check. Nothing here asks the network. online_mod.js rezka2, ~4000-6290.
 */
final class Site {
    private Site() {}

    static final String SITE = "https://rezka.ag";
    // online_mod_blockedlink: the app translates it by these very words (Online.BLOCKED)
    static final String BLOCKED = "Sorry, this video is not available in your region";
    static final String LOGIN_NEEDED = "HDrezka needs sign-in: Settings \u2192 HDrezka";
    static final String PREMIUM = "HDrezka: this voice needs Premium";
    private static final Pattern HOST = Pattern.compile("(.+\\.)?(hd)?rezka\\.ag", Pattern.CASE_INSENSITIVE);

    // The plugin's rezka2Mirror: the setting's text as an https origin; empty (or a kvk.zone one) is the default site.
    static String mirror(String input) {
        String url = input == null ? "" : input.trim();
        if (url.isEmpty() || url.contains("kvk.zone")) return SITE;
        if (!url.contains("://")) url = "https://" + url;
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static boolean ownHost(String site, String host) {
        String mine = URI.create(site).getHost();
        return HOST.matcher(host).matches() || mine != null && (host.equalsIgnoreCase(mine) || host.toLowerCase(Locale.ROOT).endsWith("." + mine.toLowerCase(Locale.ROOT)));
    }

    // The search page's href as the full page url: https, no port, rezka.ag or hdrezka.ag (or the mirror) and their
    // subdomains; null for anything else (the page is third-party text, and the fetch carries the session cookie).
    static String page(String site, String href) {
        try {
            URI u = URI.create(site + "/").resolve(href);
            String host = u.getHost();
            boolean ok = "https".equals(u.getScheme()) && u.getPort() < 0 && host != null && ownHost(site, host);
            return ok ? u.toString() : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // Utils.fixLinkProtocol(link, prefer_http, 'full') (line 2527): an http link goes back to https when HTTP is not preferred.
    static String fix(String link, boolean http) {
        if (link == null || link.isEmpty()) return link;
        if (link.startsWith("//")) return (http ? "http:" : "https:") + link;
        return http ? link.replaceFirst("https://", "http://") : link.replaceFirst("http://", "https://");
    }

    private static boolean playable(String link, boolean http) {
        return link.startsWith("https://") || http && link.startsWith("http://");
    }

    // The answer's subtitle list, "[Русский]url,[English]url" (the plugin's parseSubtitles): the first of a label's
    // "a or b" addresses, fixLinkProtocol(link, prefer_http, 'full') on it; "" or the site's "false" give none.
    static List<Plugin.Track> subtitles(String list, boolean http) {
        List<Plugin.Track> out = new ArrayList<>();
        if (list == null) return out;
        for (String item : list.split(",")) {
            int close = item.indexOf(']');
            if (!item.startsWith("[") || close < 0) continue;
            String url = item.substring(close + 1).split(" or ")[0].trim();
            url = fix(url, http);
            if (playable(url, http)) out.add(new Plugin.Track(item.substring(1, close).trim(), url));
        }
        return out;
    }

    private static final String ALREADY = "Уже авторизован на сайте. Необходимо обновить страницу!";

    /** The login's answer: whether the site took it, and its words when it didn't. */
    record Login(boolean ok, String message) {}

    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e); // UTF-8 is always there
        }
    }

    // encodeURIComponent's space: %20 for what the site reads out of a query.
    static String enc20(String s) {
        return enc(s).replace("+", "%20");
    }

    // The login ajax's body: the site's own field names, the values URL-encoded (a password may hold & = + or Cyrillic).
    static String loginForm(String login, String password) {
        return "login_name=" + enc(login) + "&login_password=" + enc(password) + "&login_not_save=0";
    }

    // {"success":true} or {"success":false,"message":"..."}; an answer that isn't that JSON is a refusal too. The site's
    // "already signed in" refusal counts as signed in, as in the Lampa plugin's rezka2Login.
    static Login login(String body) {
        try {
            JSONObject o = new JSONObject(body);
            String message = o.optString("message");
            return new Login(o.optBoolean("success") || ALREADY.equals(message), message);
        } catch (JSONException e) {
            return new Login(false, "");
        }
    }

    // One cookie's value out of Set-Cookie header values, null when absent or "deleted" (the site's way to drop one).
    static String cookieValue(List<String> setCookies, String name) {
        String found = null;
        for (String h : setCookies) {
            String pair = h.split(";", 2)[0].trim();
            if (!pair.startsWith(name + "=")) continue;
            String v = pair.substring(name.length() + 1);
            if (!v.isEmpty() && !v.equals("deleted")) found = v;
        }
        return found;
    }

    // The cookie jar ("a=1; b=2") with a answer's Set-Cookie values merged in: every name=value the site sets stays, a
    // value "deleted" drops the cookie, PHPSESSID is the session's (kept in memory, not in the jar), attributes after
    // ";" are ignored. A cookie keeps its place in the jar when its value changes.
    static String mergeCookies(String jar, List<String> setCookies) {
        Map<String, String> all = new LinkedHashMap<>();
        if (jar != null) {
            for (String part : jar.split(";")) {
                int eq = part.indexOf('=');
                if (eq > 0) all.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
            }
        }
        for (String h : setCookies) {
            String pair = h.split(";", 2)[0];
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String name = pair.substring(0, eq).trim();
            String value = pair.substring(eq + 1).trim();
            if (name.isEmpty() || name.equals("PHPSESSID")) continue;
            if (value.equals("deleted")) all.remove(name);
            else all.put(name, value);
        }
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : all.entrySet()) b.append(b.length() > 0 ? "; " : "").append(e.getKey()).append('=').append(e.getValue());
        return b.toString();
    }

    // Whether the session's cookies may go to this address: the site (rezka.ag, or the mirror) and its subdomains, not hdrezka.ag.
    static boolean own(String site, String url) {
        try {
            String h = URI.create(url).getHost();
            h = h == null ? "" : h.toLowerCase(Locale.ROOT);
            String mine = URI.create(site).getHost().toLowerCase(Locale.ROOT);
            return h.equals(mine) || h.endsWith("." + mine);
        } catch (IllegalArgumentException | NullPointerException e) {
            return false;
        }
    }

    // The Cookie header: the session, then the jar; null when neither.
    static String cookieHeader(String sessionId, String jar) {
        String s = sessionId == null || sessionId.isEmpty() ? "" : "PHPSESSID=" + sessionId;
        String j = jar == null ? "" : jar;
        String both = s.isEmpty() || j.isEmpty() ? s + j : s + "; " + j;
        return both.isEmpty() ? null : both;
    }

    // A session id of the plugin's own kind (Utils.randomId(26)): lowercase letters and digits, for a request that
    // has none from the site yet.
    static String sessionId(Random r) {
        String chars = "0123456789abcdefghijklmnopqrstuvwxyz";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 26; i++) b.append(chars.charAt(r.nextInt(chars.length())));
        return b.toString();
    }

    // Set-Cookie lines of an answer, as Plugin.Answer gives them (one a line): none for an answer without.
    static List<String> setCookies(String lines) {
        List<String> out = new ArrayList<>();
        if (lines != null) for (String l : lines.split("\n")) if (!l.trim().isEmpty()) out.add(l.trim());
        return out;
    }

    private static final Pattern LOGIN_FORM = Pattern.compile(
        "<form id=\"check-form\" class=\"check-form\" method=\"post\" action=\"/ajax/login/\">|<form id=\"loginForm\" action=\"/ajax/login/\"");
    private static final Pattern ERROR_FORM = Pattern.compile(
        "<div class=\"error-code\">([^<]*)<div>([^<]*)</div>[^<]*</div>\\s*<div class=\"error-title\">([^<]*)</div>");

    // Why a page that should have held the player doesn't (the markers of the plugin's checkErrorForm and of its
    // extract's `blocked`), as a short reason for the user; null when none of them is there.
    static String problem(String body) {
        if (body == null) return null;
        if (LOGIN_FORM.matcher(body).find()) return LOGIN_NEEDED;
        Matcher e = ERROR_FORM.matcher(body);
        if (e.find()) return ("HDrezka: " + e.group(1).trim() + " " + e.group(2).trim() + " " + e.group(3).trim()).replaceAll("\\s+", " ");
        if (body.contains("<script id=\"anubis_challenge\"")) return "HDrezka's bot check (Anubis) can't be passed by the app";
        return blocked(body) ? BLOCKED : null;
    }

    // extract.blocked (line 5466): the page lists its voices all the same, and gives no link for them.
    static boolean blocked(String body) {
        return body.contains("b-player__restricted__block_message");
    }

    // A site's placeholder quality: the shared video it serves without Premium (the plugin's dropPremiumStubs).
    private static final Pattern STUB_FILE = Pattern.compile("/zrkms\\.mp4$", Pattern.CASE_INSENSITIVE);
    private static final Pattern KEY_HEAD = Pattern.compile("^[a-z]+://[^/]+/[^/]*:[^/]*:[^/]*", Pattern.CASE_INSENSITIVE);
    private static final Pattern KEY_TAIL = Pattern.compile(":hls:manifest\\.m3u8$", Pattern.CASE_INSENSITIVE);

    // What two qualities share when they are the same video: the link without its host and signed first part, and
    // without the manifest suffix (the plugin's videoKey).
    static String videoKey(String link) {
        return KEY_TAIL.matcher(KEY_HEAD.matcher(link == null ? "" : link).replaceFirst("")).replaceFirst("");
    }

    // Items {label, url}: those not pointing at a placeholder, i.e. a key under /1/5/3/6/4/2/4/, a key ending in
    // /zrkms.mp4, or a key that two different labels share.
    static List<String[]> dropPremiumStubs(List<String[]> items) {
        Map<String, Set<String>> labels = new HashMap<>();
        for (String[] it : items) {
            String k = videoKey(it[1]);
            Set<String> set = labels.get(k);
            if (set == null) labels.put(k, set = new HashSet<>());
            set.add(it[0]);
        }
        List<String[]> kept = new ArrayList<>();
        for (String[] it : items) {
            String key = videoKey(it[1]);
            if (key.isEmpty()) kept.add(it);
            else if (!key.startsWith("/1/5/3/6/4/2/4/") && !STUB_FILE.matcher(key).find() && labels.get(key).size() < 2) kept.add(it);
        }
        return kept;
    }

    // The best resolution the account plays, from the labels left after the stubs went (the plugin's rezkaBest): 2160,
    // 1080 for "Ultra"/2K, else 720; 0 when nothing was dropped and 720 says nothing about the account.
    static int accountBest(List<String> labels, int offered) {
        int best = 720;
        for (String l : labels) {
            if (l.contains("4K") || l.matches(".*\\b2160.*")) return 2160;
            if (l.matches("(?is).*(ultra|2K|1440).*")) best = 1080;
        }
        return best == 720 && labels.size() >= offered ? 0 : best;
    }

    // The row's quality line before any stream is asked (the plugin's filtred): a film's voice "360p ~ 1080p"; an episode
    // "360p ~ " the lower of the title's best seen (0: not yet, so the plain range) and the account's (720p until one
    // stream has shown more; 1080p with premium voices shown).
    static String range(boolean series, int titleBest, int accountBest, boolean showPremium) {
        if (!series) return "360p ~ 1080p";
        int max = Math.min(titleBest, accountBest > 0 ? accountBest : showPremium ? 1080 : 720);
        return max <= 0 ? "360p ~ 1080p" : "360p ~ " + (max >= 2160 ? "2160p" : max + "p");
    }

    // rezkaOffered: the best resolution the labels list (stubs included), 4K 2160 and 2K 1440; 0 for none.
    static int offered(List<String> labels) {
        int max = 0;
        for (String label : labels) {
            String t = label.replaceAll("<[^>]*>", "");
            int q;
            if (t.matches("(?is).*4K.*")) q = 2160;
            else if (t.matches("(?is).*2K.*")) q = 1440;
            else {
                Matcher m = Pattern.compile("^\\s*[+-]?(\\d+)").matcher(t);
                q = m.find() ? Integer.parseInt(m.group(1)) : 0;
            }
            max = Math.max(max, q);
        }
        return max;
    }

    // rezkaTitleSave on the stored text "t<film>=<best>;..." oldest first: the title's best moves to the end, the newest 300 stay.
    static String saveTitle(String stored, String film, int best) {
        if (film.isEmpty() || best <= 0) return stored;
        LinkedHashMap<String, String> all = new LinkedHashMap<>();
        for (String kv : stored == null ? new String[0] : stored.split(";")) {
            int eq = kv.indexOf('=');
            if (eq > 0) all.put(kv.substring(0, eq), kv.substring(eq + 1));
        }
        if (String.valueOf(best).equals(all.get("t" + film))) return stored;
        all.remove("t" + film);
        all.put("t" + film, String.valueOf(best));
        while (all.size() > 300) all.remove(all.keySet().iterator().next());
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : all.entrySet()) b.append(b.length() > 0 ? ";" : "").append(e.getKey()).append('=').append(e.getValue());
        return b.toString();
    }

    // rezkaTitleMax: what saveTitle kept for the film, 0 when none.
    static int titleBest(String stored, String film) {
        for (String kv : stored == null ? new String[0] : stored.split(";")) {
            if (kv.startsWith("t" + film + "=")) {
                try {
                    return Integer.parseInt(kv.substring(kv.indexOf('=') + 1));
                } catch (NumberFormatException e) {
                    return 0;
                }
            }
        }
        return 0;
    }

    // proxyStream: the stream's host swapped for the Ukrainian proxy (the setting on), else for femeretes.org (the fix); the
    // plugin's own patterns, its unescaped dots included.
    static String proxyStream(String url, boolean proxy, boolean fix, String prx) {
        if (url == null || url.isEmpty()) return url;
        if (proxy) {
            return url.replaceFirst("//(stream\\.voidboost\\.(cc|top|link|club)|[^/]*.ukrtelcdn.net|vdbmate.org|sambray.org|rumbegg.org|laptostack.org|frntroy.org|femeretes.org)/",
                Matcher.quoteReplacement("//" + (prx == null || prx.isEmpty() ? "prx.ukrtelcdn.net" : prx) + "/"));
        }
        if (fix) return url.replaceFirst("//(stream\\.voidboost\\.(cc|top|link|club)|[^/]*.ukrtelcdn.net)/", "//femeretes.org/");
        return url;
    }

    // One search result (the plugin's items of display() / query_more()): the page, the shown title, the original one
    // when the line names it, the year; 0: none.
    record Card(String link, String title, String orig, int year) {}

    private static final Pattern LIVE = Pattern.compile("<li><a href=\"([^\"]*)\"[^>]*>(.*?)</a>");
    private static final Pattern ENTY = Pattern.compile("<span class=\"enty\">(.*?)</span>");
    private static final Pattern RATING = Pattern.compile("<span class=\"rating\">.*?</span>");
    private static final Pattern YEAR_TAIL = Pattern.compile("\\((.*,\\s*)?\\b(\\d{4})(\\s*-\\s*[\\d.]*)?\\)$");
    private static final Pattern LATIN_NAME = Pattern.compile("^([^а-яА-ЯёЁ]+),");
    private static final Pattern FULL = Pattern.compile(
        "<div class=\"b-content__inline_item-link\">\\s*<a [^>]*?href=\"([^\"]*)\"[^>]*>([^<]*)</a>\\s*<div>([^<]*)</div>\\s*</div>");
    private static final Pattern FIRST_YEAR = Pattern.compile("^(\\d{4})\\b");
    private static final Pattern HELP = Pattern.compile("/help/([A-Za-z0-9+/=%]+?)/?[\"']");
    private static final Pattern TEXT = Pattern.compile("<[^>]*>");

    // The plugin's cleanTitle: the marks it treats as spaces are one space, the ends trimmed (the search is asked so).
    static String cleanTitle(String s) {
        return s.replaceAll("[\\s.,:;’'`!?]+", " ").trim();
    }

    // The live search's answer ("<li><a href><span class=enty>Title</span> (Original, 2026) <span class=rating>..."): a
    // page link that is not the site's own is dropped.
    static List<Card> liveCards(String site, String body) {
        List<Card> out = new ArrayList<>();
        Matcher m = LIVE.matcher(body.replaceAll("[\\r\\n]", ""));
        while (m.find()) {
            String link = page(site, m.group(1));
            if (link == null) continue;
            Matcher enty = ENTY.matcher(m.group(2));
            String title = enty.find() ? text(enty.group(1)) : "";
            String line = text(RATING.matcher(ENTY.matcher(m.group(2)).replaceAll("")).replaceAll(""));
            String orig = "";
            int year = 0;
            Matcher y = YEAR_TAIL.matcher(line);
            if (y.find()) {
                if (y.group(1) != null) {
                    Matcher alt = LATIN_NAME.matcher(y.group(1));
                    if (alt.find()) orig = alt.group(1).trim();
                }
                year = Integer.parseInt(y.group(2));
            }
            out.add(new Card(link, title, orig, year));
        }
        return out;
    }

    // Whether the live answer was cut: the "show all" link is there.
    static boolean haveMore(String body) {
        return body.contains("<a class=\"b-search__live_all\"");
    }

    // query_more's have_more: the page has a "next" link.
    static boolean haveNext(String body) {
        return Pattern.compile("<a [^>]*>\\s*<span class=\"b-navigation__next\\b").matcher(body.replaceAll("[\\r\\n]", "")).find();
    }

    // The lines of the list to choose from: the page link is the id (what opens it, and the saved choice's key).
    static List<Plugin.Choice> candidates(List<Card> cards) {
        List<Plugin.Choice> out = new ArrayList<>();
        for (Card c : cards) out.add(new Plugin.Choice(c.link(), c.title(), c.orig(), c.year() > 0 ? String.valueOf(c.year()) : "", 0, 0));
        return out;
    }

    // dddKey (~5226): a series' episode "rezka:film:translator:season_id:episode_id", a film "rezka:film:translator:is_director",
    // from the CDN call's query (id, translator_id, season, episode, is_director); "" when it isn't one.
    static String itemKey(String url) {
        String q = url == null || url.indexOf('?') < 0 ? "" : url.substring(url.indexOf('?') + 1);
        Map<String, String> p = new HashMap<>();
        for (String kv : q.split("&")) {
            int eq = kv.indexOf('=');
            if (eq > 0) p.put(kv.substring(0, eq), kv.substring(eq + 1));
        }
        if (!p.containsKey("id") || !p.containsKey("translator_id")) return "";
        String head = "rezka:" + p.get("id") + ":" + p.get("translator_id");
        if (p.containsKey("season")) return head + ":" + p.get("season") + ":" + (p.containsKey("episode") ? p.get("episode") : "");
        String dir = p.containsKey("is_director") ? p.get("is_director") : "";
        return head + ":" + (dir.isEmpty() ? "0" : dir);
    }

    // The full search page's items: the title, and the year the info line starts with (no original title).
    static List<Card> fullCards(String site, String body) {
        List<Card> out = new ArrayList<>();
        Matcher m = FULL.matcher(body.replaceAll("[\\r\\n]", ""));
        while (m.find()) {
            String link = page(site, m.group(1));
            if (link == null) continue;
            Matcher y = FIRST_YEAR.matcher(m.group(3).trim());
            out.add(new Card(link, m.group(2).trim(), "", y.find() ? Integer.parseInt(y.group(1)) : 0));
        }
        return out;
    }

    private static String text(String html) {
        return TEXT.matcher(html).replaceAll("").trim();
    }

    private static final Pattern JUNK = Pattern.compile("[\\s.,:;’'`!?]+");
    private static final Pattern DASHES = Pattern.compile("[\\-‐-―⸺⸻﹘﹣－]+");

    // The titles compared as the plugin compares them (AniLibriaRows.norm of the app): lower case, one dash, е for ё, no marks.
    static String norm(String s) {
        String t = DASHES.matcher(s.toLowerCase(Locale.ROOT)).replaceAll("-").replace('ё', 'е');
        return JUNK.matcher(t).replaceAll(" ").trim();
    }

    private static boolean has(Card c, List<String> titles, boolean whole) {
        for (String t : titles) {
            if (t.isEmpty()) continue;
            for (String s : new String[] {c.title(), c.orig()}) {
                if (s.isEmpty()) continue;
                if (whole ? norm(s).equals(norm(t)) : norm(s).contains(norm(t))) return true;
            }
        }
        return false;
    }

    private static boolean within(int year, int of) {
        return year > 0 && year > of - 2 && year < of + 2;
    }

    /** What display() settles on: the cards left, and whether the one left is "sure" (taken without asking its ids). */
    record Narrowed(List<Card> cards, boolean sure) {
        // The one page the plugin opens without a check: a single sure card.
        Card taken() {
            return cards.size() == 1 && sure ? cards.get(0) : null;
        }
    }

    // The plugin's display(): the cards that contain an original title of the card, then the shown one; with several
    // left and a year, the exact year, else within one; a single card is sure when its year is within one of the
    // card's (if both have one) and a name of it equals one of the card's.
    static Narrowed narrow(List<Card> items, List<String> originals, String title, int year) {
        List<Card> cards = items;
        boolean sure = false;
        List<String> shown = title == null || title.isEmpty() ? new ArrayList<String>() : List.of(title);
        for (List<String> want : List.of(originals, shown)) {
            if (want.isEmpty() || cards.isEmpty()) continue;
            List<Card> tmp = new ArrayList<>();
            for (Card c : cards) if (has(c, want, false)) tmp.add(c);
            if (!tmp.isEmpty()) {
                cards = tmp;
                sure = true;
            }
        }
        if (cards.size() > 1 && year > 0) {
            List<Card> tmp = new ArrayList<>();
            for (Card c : cards) if (c.year() == year) tmp.add(c);
            if (tmp.isEmpty()) for (Card c : cards) if (within(c.year(), year)) tmp.add(c);
            if (!tmp.isEmpty()) cards = tmp;
        }
        if (cards.size() == 1 && sure) {
            Card c = cards.get(0);
            if (year > 0 && c.year() > 0) sure = within(c.year(), year);
            if (sure) sure = has(c, originals, true) || has(c, shown, true);
        }
        return new Narrowed(cards, sure);
    }

    // rezkaNear: the cards whose year is within one of the card's, the nearest first.
    static List<Card> near(List<Card> items, int year) {
        List<Card> out = new ArrayList<>();
        if (year <= 0) return out;
        for (Card c : items) if (c.year() > 0 && Math.abs(c.year() - year) <= 1) out.add(c);
        Collections.sort(out, (a, b) -> Integer.compare(Math.abs(a.year() - year), Math.abs(b.year() - year))); // stable: ties keep the site's order
        return out;
    }

    /** The ids of a page: IMDb "tt123" and Kinopoisk "123", "" when absent. */
    record Ids(String imdb, String kp) {}

    // rezkaPageIds: the rating links go through /help/<base64 of the URL-encoded address>/.
    static Ids pageIds(String body) {
        String imdb = "";
        String kp = "";
        Matcher m = HELP.matcher(body == null ? "" : body);
        while (m.find()) {
            try {
                String b64 = URLDecoder.decode(m.group(1), "UTF-8");
                byte[] bytes = base64(b64);
                if (bytes == null) continue;
                String target = URLDecoder.decode(new String(bytes, StandardCharsets.UTF_8), "UTF-8");
                Matcher i = Pattern.compile("imdb\\.com/title/(tt\\d+)").matcher(target);
                Matcher k = Pattern.compile("kinopoisk\\.ru/film/(\\d+)").matcher(target);
                if (i.find()) imdb = i.group(1);
                if (k.find()) kp = k.group(1);
            } catch (java.io.UnsupportedEncodingException | IllegalArgumentException e) {
                // a link that is not one of those is skipped
            }
        }
        return new Ids(imdb, kp);
    }

    // rezkaIdMatches: a page is the card's when one of its ids equals the card's.
    static boolean sameIds(Ids page, String imdb, String kp) {
        return !imdb.isEmpty() && page.imdb().equals(imdb) || !kp.isEmpty() && page.kp().equals(kp);
    }

    // One episode tab of a voice (get_episodes' answer): the ids the CDN call wants in place of the numbers, and the
    // episode's number as its name shows it.
    record Tab(String season, String episode, String number) {}

    private static final Pattern TAB = Pattern.compile("<li\\b([^>]*b-simple_episode__item[^>]*)>(.*?)</li>", Pattern.DOTALL);

    // extractEpisodes: a voice's tabs out of the answer's "episodes" html.
    static List<Tab> tabs(String html) {
        List<Tab> out = new ArrayList<>();
        Matcher m = TAB.matcher(html == null ? "" : html);
        while (m.find()) {
            Matcher id = Pattern.compile("\\bdata-episode_id=\"([^\"]*)\"").matcher(m.group(1));
            Matcher season = Pattern.compile("\\bdata-season_id=\"([^\"]*)\"").matcher(m.group(1));
            Matcher number = Pattern.compile("(\\d+)").matcher(TEXT.matcher(m.group(2)).replaceAll(" "));
            if (id.find() && !id.group(1).isEmpty() && season.find() && number.find()) out.add(new Tab(season.group(1), id.group(1), number.group(1)));
        }
        return out;
    }

    // filter(): the season's episode among a voice's own tabs; null when it has none (the voice is not offered), or when
    // its tabs were never asked (null list).
    static Tab tab(List<Tab> tabs, String season, String episode) {
        if (tabs == null) return null;
        for (Tab t : tabs) if (t.season().equals(season) && t.number().equals(episode)) return t;
        return null;
    }

    /** One entry of HDrezka's "watch all parts" list; link "" is the open page itself (the plugin's rezkaParts). */
    record Part(int num, String title, String link, boolean current, String body) {}

    private static final Pattern PART = Pattern.compile(
        "<div class=\"b-post__partcontent_item( current)?\"(?: data-url=\"([^\"]*)\")?>\\s*<div class=\"td num\">(\\d+)</div>\\s*<div class=\"td title\">(?:<a [^>]*>)?([^<]*)");

    // rezkaParts: the parts oldest first; a part's body is filled in later, when its page is read.
    static List<Part> parts(String body) {
        List<Part> out = new ArrayList<>();
        Matcher m = PART.matcher(body == null ? "" : body);
        while (m.find()) {
            String title = m.group(4).replace("&amp;", "&").replace("&quot;", "\"").replaceAll("&#0?39;", "'").replace("&lt;", "<").replace("&gt;", ">").trim();
            out.add(new Part(Integer.parseInt(m.group(3)), title, m.group(2) == null ? "" : m.group(2), m.group(1) != null, null));
        }
        Collections.sort(out, (a, b) -> Integer.compare(a.num(), b.num())); // List.sort is API 24
        return out;
    }

    private static final Pattern SEASON_TABS = Pattern.compile("<ul id=\"simple-seasons-tabs\".*?</ul>", Pattern.DOTALL);

    // extractData's season list: the tabs' ids, else the one season the player starts with (SERIES' third number).
    static List<String> seasonIds(String body, String startSeason) {
        List<String> out = new ArrayList<>();
        Matcher tabs = SEASON_TABS.matcher(body);
        if (tabs.find()) {
            Matcher m = Pattern.compile("data-tab_id=\"([^\"]*)\"").matcher(tabs.group());
            while (m.find()) out.add(m.group(1));
        }
        if (out.isEmpty()) out.add(startSeason);
        return out;
    }

    // mergeParts: a part's page counts when it is the same title, a series, with one season of its own.
    static boolean partFits(String body, Ids own, Ids page) {
        return sameIds(page, own.imdb(), own.kp()) && body.contains(".initCDNSeriesEvents(") && seasons(body) <= 1;
    }

    // Counted by hand (stops past 1): Matcher.results() is API 34.
    private static int seasons(String body) {
        Matcher m = Pattern.compile("class=\"b-simple_season__item").matcher(body);
        int n = 0;
        while (n < 2 && m.find()) n++;
        return n;
    }

    /** An Anubis ("not a bot") challenge: the page's anubis_challenge data (the plugin's anubisParseChallenge). */
    record Challenge(String id, String randomData, int difficulty, String basePrefix) {}

    // The JSON inside <script id="..">, null when absent or not JSON (anubisJson).
    private static Object scriptJson(String html, String id) {
        Matcher m = Pattern.compile("<script id=\"" + id + "\"[^>]*>([\\s\\S]*?)</script>").matcher(html);
        if (!m.find()) return null;
        try {
            return new JSONTokener(m.group(1).replaceAll("</?[^>]+>", "").trim()).nextValue();
        } catch (JSONException e) {
            return null;
        }
    }

    static Challenge challenge(String html) {
        if (html == null || !html.contains("anubis_challenge")) return null;
        if (!(scriptJson(html, "anubis_challenge") instanceof JSONObject data)) return null;
        JSONObject c = data.optJSONObject("challenge");
        if (c == null || c.optString("id").isEmpty() || c.optString("randomData").isEmpty()) return null;
        JSONObject rules = data.optJSONObject("rules");
        Object d = rules != null && !rules.isNull("difficulty") ? rules.opt("difficulty") : c.opt("difficulty");
        Matcher n = Pattern.compile("^\\s*[+-]?(\\d+)").matcher(String.valueOf(d));
        if (!n.find()) return null;
        int difficulty = Integer.parseInt(n.group(1));
        Object prefix = scriptJson(html, "anubis_base_prefix");
        return new Challenge(c.optString("id"), c.optString("randomData"), difficulty, prefix instanceof String p ? p : "");
    }

    /** The nonce found for a challenge and its hash; elapsed in milliseconds. */
    record Solved(String hash, int nonce, long elapsed) {}

    // anubisSolve: the first nonce whose SHA-256 of randomData+nonce starts with `difficulty` zero hex digits; past the
    // plugin's limit of 6,000,000 the last hash goes as the answer all the same (the plugin has no check there).
    static Solved solve(Challenge c) {
        long started = System.currentTimeMillis();
        int bytes = c.difficulty() / 2;
        boolean odd = c.difficulty() % 2 == 1;
        byte[] hash = new byte[32];
        int nonce = 0;
        try {
            java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
            while (nonce < 6000000) {
                hash = sha.digest((c.randomData() + nonce).getBytes(StandardCharsets.ISO_8859_1));
                boolean ok = true;
                for (int i = 0; i < bytes && ok; i++) ok = hash[i] == 0;
                if (ok && (!odd || (hash[bytes] & 0xf0) == 0)) break;
                nonce++;
            }
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : hash) hex.append(String.format("%02x", b & 0xff));
        return new Solved(hex.toString(), nonce, System.currentTimeMillis() - started);
    }

    // anubisPass's address: the page's origin, the challenge's base prefix, the pass-challenge call.
    static String passUrl(String requested, Challenge c, Solved s) {
        Matcher o = Pattern.compile("^https?://[^/]+").matcher(requested);
        return (o.find() ? o.group() : "") + c.basePrefix() + "/.within.website/x/cmd/anubis/api/pass-challenge?id=" + enc20(c.id())
            + "&response=" + s.hash() + "&nonce=" + s.nonce() + "&redir=" + enc20(requested) + "&elapsedTime=" + s.elapsed();
    }

    // anubisCookieFromHeaders: "name=value" of the first Set-Cookie holding `part` that does not expire at once; "" if none.
    static String cookieFrom(List<String> setCookies, String part) {
        for (String line : setCookies) {
            if (line.contains(part) && !Pattern.compile("Max-Age=0\\b").matcher(line).find()) return line.split(";")[0];
        }
        return "";
    }

    // anubisStoreCookie: the cookie joins the kept ones (one of its name replaces it; an auth cookie replaces the other auth one).
    static String storeAnubis(String kept, String line) {
        if (line.isEmpty()) return kept;
        String name = line.split("=")[0];
        List<String> out = new ArrayList<>();
        for (String part : (kept == null ? "" : kept).split(";")) {
            part = part.trim();
            if (part.isEmpty()) continue;
            String key = part.split("=")[0];
            if (key.equals(name) || name.startsWith("techaro.lol-anubis-auth") && key.startsWith("techaro.lol-anubis-auth")) continue;
            out.add(part);
        }
        out.add(line);
        return String.join("; ", out);
    }

    // ---- what Rezka did with the page and the CDN's answers ----

    private static final Pattern VOICE_LIST = Pattern.compile("<ul\\b[^>]*id=[\"']translators-list[\"'][^>]*>(.*?)</ul>", Pattern.DOTALL);
    // The marked element first, then whatever else the page names a translation by.
    private static final Pattern VOICE = Pattern.compile("<(li|a|option|div|span)\\b([^>]*data-translator_id=[^>]*)>(.*?)</\\1>", Pattern.DOTALL);
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");
    private static final Pattern QUALITY = Pattern.compile("(\\d{3,4})");
    private static final Pattern KILOS = Pattern.compile("(\\d)\\s*[Kk]");

    /** One translation of the film, with what the movie's call wants of it (a series' call takes its id alone). */
    record Voice(String id, String name, String camrip, String ads, String director) {}

    // The page's translations, the premium ones left out unless the setting shows them (they play a placeholder without the
    // site's own premium). The list repeats every voice: a mark on any copy hides it.
    static List<Voice> voices(String body, boolean showPremium) {
        List<Voice> voices = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> premium = new HashSet<>();
        Matcher list = VOICE_LIST.matcher(body);
        String where = list.find() ? list.group(1) : body;
        if (!showPremium) {
            Matcher marks = VOICE.matcher(where);
            while (marks.find()) if (marks.group(2).contains("b-prem_translator")) premium.add(attr(marks.group(2), "data-translator_id"));
        }
        Matcher m = VOICE.matcher(where);
        while (m.find()) {
            String tag = m.group(2);
            String id = attr(tag, "data-translator_id");
            if (id.isEmpty() || !seen.add(id) || premium.contains(id)) continue;
            String title = attr(tag, "title");
            voices.add(new Voice(id, title.isEmpty() ? words(m.group(3)) : title, attr(tag, "data-camrip"), attr(tag, "data-ads"), attr(tag, "data-director")));
        }
        return voices;
    }

    // One attribute of a tag, "" when it has none.
    static String attr(String tag, String name) {
        Matcher m = Pattern.compile("\\b" + name + "=\"([^\"]*)\"").matcher(tag);
        return m.find() ? m.group(1) : "";
    }

    // The first group's text without its tags and with its spaces collapsed, "" when it has none.
    static String value(Pattern p, String body) {
        Matcher m = p.matcher(body);
        return m.find() ? words(m.group(1)) : "";
    }

    static String words(String html) {
        return SPACES.matcher(TAGS.matcher(html).replaceAll(" ")).replaceAll(" ").trim();
    }

    static final Pattern SERIES = Pattern.compile("\\.initCDNSeriesEvents\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,");
    static final Pattern MOVIE = Pattern.compile("\\.initCDNMoviesEvents\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,");
    static final Pattern FAVS = Pattern.compile("<input type=\"hidden\" id=\"ctrl_favs\" value=\"([^\"]*)\"");
    static final Pattern TRANSLATION = Pattern.compile("<h2>В переводе</h2>.*?<td>(.*?)</td>", Pattern.DOTALL);

    // The junk the site weaves into its base64, each one as a script would encode it (encodeURIComponent, then base64 of
    // those bytes); decode() drops every one after "//_//".
    static final List<String> TRASH = List.of("JTI0JTI0ISElNDAlMjQlMjQlNDAlNUUhJTQwJTIzJTI0JTI0JTQw", "JTQwJTQwJTQwJTQwJTQwISUyMyUyMyElNUUlNUUlNUU=",
        "JTIzJTIzJTIzJTIzJTVFISElMjMlMjMhJTQwJTQw", "JTVFJTVFJTVFISU0MCUyMyUyMyEhJTIzJTIz", "JTI0JTI0JTIzISElNDAlMjMhJTQwJTIzJTIz");

    // java.util.Base64 came with Android 8: the standard alphabet only, '=' padding at the end only (added when it is missing), a
    // lone last character is no base64, as in the strict decoder the app used. null: not base64.
    static byte[] base64(String s) {
        StringBuilder x = new StringBuilder(s);
        while (x.length() % 4 != 0) x.append('=');
        int end = x.length();
        while (end > 0 && x.charAt(end - 1) == '=') end--;
        if (x.length() - end > 2 || (end % 4 == 1)) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int bits = 0, n = 0;
        for (int i = 0; i < end; i++) {
            char c = x.charAt(i);
            int v = c >= 'A' && c <= 'Z' ? c - 'A' : c >= 'a' && c <= 'z' ? c - 'a' + 26 : c >= '0' && c <= '9' ? c - '0' + 52 : c == '+' ? 62 : c == '/' ? 63 : -1;
            if (v < 0) return null;
            bits = bits << 6 | v;
            n += 6;
            if (n >= 8) {
                n -= 8;
                out.write(bits >> n & 0xff);
                bits &= (1 << n) - 1;
            }
        }
        return out.toByteArray();
    }

    // The site's answers hide their payload: two characters off, the junk out, the rest base64 of the text.
    static String decode(String data) {
        if (data == null || !data.startsWith("#")) return data;
        String x = data.substring(2);
        for (String trash : TRASH) x = x.replace("//_//" + trash, "");
        x = x.replaceAll("\\s", "");
        byte[] bytes = base64(x);
        return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
    }

    // The playlist's qualities, "[1080p]url" one after another, as {label, url}: of a label's alternatives ("a or b")
    // the mp4 ones (prefer_mp4) or the m3u8 ones, else all; the first of them, fixLinkProtocol(link, prefer_http, 'full').
    static List<String[]> entries(String playlist, boolean mp4, boolean http) {
        List<String[]> out = new ArrayList<>();
        for (String item : playlist.split(",")) {
            int close = item.indexOf(']');
            if (!item.startsWith("[") || close < 0) continue;
            String label = SPACES.matcher(TAGS.matcher(item.substring(1, close)).replaceAll("")).replaceAll(" ").trim();
            String[] alts = item.substring(close + 1).split(" or ");
            String url = alts[0].trim();
            String ext = mp4 ? ".mp4" : ".m3u8";
            for (String alt : alts) {
                if (alt.trim().toLowerCase(Locale.ROOT).endsWith(ext)) {
                    url = alt.trim();
                    break;
                }
            }
            url = fix(url, http);
            if (url.startsWith("http")) out.add(new String[] {label, url});
        }
        return out;
    }

    // The highest quality there, an m3u8 before an mp4 (the row's quality is a range for the list, so no ceiling); null: none.
    static String best(List<String[]> items) {
        String best = null;
        int score = -1;
        for (String[] item : items) {
            int s = quality(item[0]) * 2 + (item[1].toLowerCase(Locale.ROOT).contains(".m3u8") ? 1 : 0);
            if (s > score) {
                score = s;
                best = item[1];
            }
        }
        return best;
    }

    // A label's resolution: "1080p", "1080p Ultra" and "4K" whatever the words around the number.
    static int quality(String label) {
        Matcher m = QUALITY.matcher(label);
        if (m.find()) return Integer.parseInt(m.group(1));
        Matcher k = KILOS.matcher(label);
        return k.find() ? Integer.parseInt(k.group(1)) * 1000 : 0;
    }

    static String or0(String v) {
        return v == null || v.isEmpty() ? "0" : v;
    }
}
