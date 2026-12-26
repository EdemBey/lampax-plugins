package lampax.fancdn;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import local.lampanative.Plugin;
import org.json.JSONArray;

/**
 * FanCDN, the plugin's balancer on the FanSerials site: its search form names the title's page, the page's player iframe gives
 * film.php, whose JSON lists the voices, seasons and episodes with their files. An item is a voice of an episode (or a film item);
 * open() reads the file for its qualities. The site's cookie is the user's own (no cookie: the plugin says the site wants a sign-in
 * when the search finds nothing). The plugin sends Origin, Referer and a Chrome user agent on Android.
 */
public final class FanCdn extends Plugin {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String COOKIE = "fancdn_cookie", TOKEN = "fancdn_token", FILL = "fancdn_fill";

    /** What the plugin keeps after its search: the player's list, or the candidates left; a find for another season or episode only filters it. */
    private record Held(JSONArray list, List<Choice> choices, String problem) {}

    private final Kept<Held> held = new Kept<>();

    public FanCdn() {}

    private static String hex() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    @Override
    public void forget(Title title) {
        held.clear(); // a chosen title is another page: every one of the card goes
    }

    @Override
    public List<Item> find(Title title) throws Problem {
        Held h = held.get(title);
        if (h == null) h = load(title);
        if (!h.choices.isEmpty()) title.choices(h.choices, false); // the list to choose from, nothing else
        List<Item> items = Rows.items(h.list, title.season, title.episode, title.card);
        if (items.isEmpty() && h.problem != null) throw new Problem(h.problem);
        return items;
    }

    // pick: a card chosen from the list the search left (its page); none: search for it.
    private Held load(Title title) {
        String saved = option(COOKIE);
        boolean auth = saved.isEmpty(); // authorization_required
        String cookie = Rows.cookie(saved, hex());
        Held h;
        try {
            String link;
            if (!title.picked().isEmpty()) {
                link = title.picked();
            } else {
                String shown = title.name();
                Reply a = fetch(Rows.searchUrl(), Rows.headers(Rows.ref(), cookie), Rows.searchBody(shown), 10);
                if (a.code() >= 400) throw new IOException("HTTP " + a.code());
                List<Rows.Card> cards = Rows.cards(a.body());
                if (cards.isEmpty()) return remember(title, new Held(null, List.of(), auth ? Rows.AUTH : null));
                Rows.Card hit = Rows.pick(cards, title.originals(), shown, year(title));
                if (hit == null) return remember(title, new Held(null, Rows.choices(cards), null)); // component.similars(items)
                link = hit.link();
            }
            // getPage()
            Reply page = fetch(Rows.fix(link, Rows.ref()), Rows.headers(Rows.ref(), cookie), null, 10);
            if (page.code() >= 400) throw new IOException("HTTP " + page.code());
            Rows.Player player = Rows.player(page.body());
            if (player == null) return remember(title, new Held(null, List.of(), auth ? Rows.AUTH : null));
            String token = Rows.token(player);
            if (!token.isEmpty()) option(TOKEN, token);
            // line 9535: the player's request carries no cookie (the plugin puts it on the page's headers by mistake)
            Reply json = fetch(Rows.playerUrl(player), Rows.headers(Rows.fix(player.src(), Rows.ref()), null), null, 10);
            if (json.code() >= 400) throw new IOException("HTTP " + json.code());
            h = new Held(Rows.list(json.body()), List.of(), null);
        } catch (IOException e) {
            h = new Held(null, List.of(), Rows.DOWN);
        }
        return remember(title, h);
    }

    private Held remember(Title title, Held h) {
        held.put(title, h, h.list != null || !h.choices.isEmpty());
        return h;
    }

    private static int year(Title title) {
        try {
            return Integer.parseInt(title.year.trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    // getStream(): a playlist text lists the qualities, an HLS file is read for its variants, any other file plays as it is.
    @Override
    public Stream open(Item item) throws Problem {
        String url = Rows.fileOf(item.url()), subs = Rows.subtitlesOf(item.url());
        List<Rows.Quality> items;
        String base = "";
        boolean http = http();
        if (url.startsWith("[")) {
            items = Rows.playlistItems(url, http);
        } else {
            url = Rows.protocol(url, http);
            if (url.endsWith(".m3u8")) {
                String file = Rows.cut(url), hls = Rows.hls(file);
                base = hls;
                try {
                    items = Rows.m3uItems(get(hls), hls);
                } catch (IOException e) {
                    if (file.equals(hls)) throw new Problem(Rows.NO_LINK);
                    base = file;
                    try {
                        items = Rows.m3uItems(get(file), file);
                    } catch (IOException e2) {
                        throw new Problem(Rows.NO_LINK);
                    }
                }
            } else if (!url.isEmpty()) {
                return new Stream(url, Collections.<String, String>emptyMap(), List.of(), Rows.subtitles(subs, url, http));
            } else {
                throw new Problem(Rows.NO_LINK);
            }
        }
        if (items.isEmpty()) throw new Problem(Rows.NO_LINK); // parseStream: no file
        return new Stream(items.get(0).file(), Collections.<String, String>emptyMap(), Rows.tracks(items), Rows.subtitles(subs, base, http));
    }

    // The stream's own requests carry no headers of ours; 5 seconds (lines 9719-9728).
    private static String get(String url) throws IOException {
        Reply a = fetch(url, Collections.<String, String>emptyMap(), null, 5);
        if (a.code() >= 400) throw new IOException("HTTP " + a.code());
        return a.body();
    }

    // ---- Settings: the cookie, and the login that fills it ----

    @Override
    public List<Option> options() {
        return List.of(new Option(COOKIE, "Cookie for FanSerials", ""),
            new Option(FILL, "Fill cookie for FanSerials", "The site's login and password are asked and sent once, not stored.", ACTION, List.of("Login", "*Password")));
    }

    @Override
    public Done act(String key, Map<String, String> entered) throws Problem {
        if (!key.equals(FILL)) return null;
        String login = entered.containsKey("Login") ? entered.get("Login").trim() : "", password = entered.containsKey("Password") ? entered.get("Password") : "";
        if (login.isEmpty() || password.isEmpty()) return new Done("", 0);
        String error = fillCookie(login, password);
        if (error != null) throw new Problem(error);
        return new Done("Cookie for FanSerials filled", 0);
    }

    private record Page(String body, List<String> cookies) {}

    // One request of the fill-cookie login: no redirect followed (the cookies of a 302 are the answer), the site's own headers. Its
    // own connection: fetch() gives no cookies of the answer and follows redirects.
    private static Page page(String post, String cookie) throws IOException {
        HttpURLConnection c;
        try {
            c = (HttpURLConnection) URI.create(Rows.host() + "/").toURL().openConnection();
        } catch (IllegalArgumentException e) {
            throw new IOException("bad URL", e);
        }
        c.setConnectTimeout(10000);
        c.setReadTimeout(8000);
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent", Rows.UA);
        if (cookie != null) c.setRequestProperty("Cookie", cookie);
        try {
            if (post != null) {
                byte[] b = post.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestMethod("POST");
                c.setFixedLengthStreamingMode(b.length);
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(b);
                }
            }
            int code = c.getResponseCode();
            List<String> cookies = new ArrayList<>();
            for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                if ("Set-Cookie".equalsIgnoreCase(e.getKey())) cookies.addAll(e.getValue());
            }
            try (InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) {
                return new Page(in == null ? "" : new String(read(in), StandardCharsets.UTF_8), cookies);
            }
        } finally {
            c.disconnect();
        }
    }

    private static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        for (int r; (r = in.read(b)) >= 0; ) {
            out.write(b, 0, r);
            if (out.size() > 8 << 20) throw new IOException("body too large"); // a page, never video: more is a wrong answer
        }
        return out.toByteArray();
    }

    // fancdnFillCookie: the login, then the front page with the cookie it gave; the cookie goes to fancdn_cookie. null: done, else
    // why not. The password is not kept.
    private String fillCookie(String login, String password) {
        Map<String, String> values = new LinkedHashMap<>();
        try {
            Page a = page(Rows.loginForm(login, password), null);
            String error = Rows.formError(a.body());
            if (error != null) return error;
            Rows.keepCookies(values, a.cookies());
            String sid = values.get("PHPSESSID");
            String cookie = Rows.cookieText(values, false);
            if (cookie.isEmpty()) return Rows.NO_COOKIE;
            option(COOKIE, cookie);
            values.remove("PHPSESSID");
            Page b = page(null, "PHPSESSID=" + (sid == null || sid.isEmpty() ? hex() : sid) + "; " + cookie);
            error = Rows.formError(b.body());
            if (error != null) return error;
            Rows.keepCookies(values, b.cookies());
            String plain = Rows.cookieText(values, true);
            if (!plain.isEmpty()) option(COOKIE, plain);
        } catch (IOException e) { // the second request failing is still a success, as in the plugin
            return values.isEmpty() ? Rows.DOWN : null;
        }
        return null;
    }
}
