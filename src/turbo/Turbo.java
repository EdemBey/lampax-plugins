package lampax.turbo;

import android.util.Log;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Turbo (obrut.show): the balancer's iframe carries its whole PlayerJS playlist — a film's voices or a series'
 * seasons, episodes and voices, each voice a quality string like "[720]url,[auto]url" — hidden as base64 with
 * markers spliced in. obrut serves that page only to a client holding the wd_approval cookie of its "confirm you are
 * human" box, so a search without it comes back empty and says so: the box itself is the app's check screen, which
 * hands the site's cookies and user agent back here (Plugin.checked). Moved out of the app (lampax-plugins, src/turbo).
 */
public final class Turbo extends Plugin {
    private static final String TAG = "LampaNative"; // the app's own log tag
    private static final String PARENT = "https://on.kinohub.vip/"; // the site kinobox's links are issued to
    private static final String UA = "Mozilla/5.0"; // until a check has been passed: then the passing browser's own
    private static final String HTML = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";
    private static final String DOMAIN_KEY = "own_domain", ID_KEY = "own_id", APPROVAL_KEY = "approval";
    private static final String ASK = "Turbo asks to confirm you are human. Choose Pass the check.";
    private static final String NO_ADDRESS = "No address or id";
    private static final String NO_LINK = "Can't get the link. Try another one.";
    private static final String TEXT = "text/plain; charset=utf-8", JSON = "application/json; charset=utf-8",
        HLS = "application/vnd.apple.mpegurl", HTML_TYPE = "text/html; charset=utf-8";

    private record Ref(String embed, String place, String title, String voice, String quality, String url) {}

    private record Edge(String url, boolean forbidden) {}

    private record Voices(int code, String body) {}

    // What the plugin keeps while the page is open (turbo(): extract.embed, extract.seasons): the card's Turbo iframe and
    // each embed's whole playlist (every season, episode and voice), so a find for another episode or season asks nothing,
    // and /turbo/voiceovers re-reads the embed only when nothing is kept (the helper's lastPlaylist). A failed search,
    // "nothing found" and a human check are never kept; no stream link or CDN edge is.
    private final Keep<String> embeds = new Keep<>();
    private final Keep<JSONArray> lists = new Keep<>();
    // Row metadata (its embed and place) that open() needs, as the app's built-in source carried them on the row; PLUGIN
    // rows have only voice, quality and url. Bounded, but past a long playlist: 25 episodes of ten voices in five qualities are
    // 1250, and a row of the list still on the screen must keep its voice menu.
    private final Map<String, Ref> refs = Collections.synchronizedMap(new LinkedHashMap<String, Ref>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Ref> e) {
            return size() > 5000;
        }
    });

    private volatile Approval.Value approval;
    private volatile boolean approvalLoaded;

    // state.host of turbo.mjs: the site the stream links take as their referrer (the last /turbo/playlist asked).
    private volatile String lastEmbed;

    public Turbo() {}

    // ---- Settings ----

    @Override
    public List<Option> options() {
        return List.of(
            new Option(DOMAIN_KEY, "Turbo domain", "Your own obrut subdomain, for example 1a2b3c4d. With Turbo id set, Turbo "
                + "opens titles on your own link by their Kinopoisk or IMDb id. OK enters it; empty forgets it.", SHOWN, List.of()),
            new Option(ID_KEY, "Turbo id", "Your own obrut id as it stands in your link (.../embed/<id>/content/...). OK enters it; "
                + "empty forgets it."));
    }

    // ---- the human check (obrut's "confirm you are human" box, on the app's own screen) ----

    @Override
    public List<String> checkHosts() {
        return List.of("obrut.show");
    }

    // The app's check screen asks with the WebView's cookies and user agent: turbo.mjs's signal is the embed page now
    // holding the player. Kept only for the host the check was passed on.
    @Override
    public boolean checked(String url, String referer, String cookies, String userAgent) throws Exception {
        if (!Rows.trusted(url)) return false;
        String ck = cookies == null ? "" : cookies, ua = userAgent == null ? "" : userAgent;
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", ua);
        h.put("Referer", referer == null ? "" : referer);
        int code;
        String html;
        if (ck.isEmpty()) {
            Reply r = fetch(url, h, null, 20);
            code = r.code();
            html = r.body();
        } else {
            h.put("Cookie", ck);
            Answer a = ask("GET", url, h, null, 20000, false);
            code = a.code();
            try (InputStream in = a.body()) {
                html = readText(in);
            }
        }
        // obrut has no such title: past the check its embed answers 404, not the player (turbo.mjs approves that too)
        boolean player = Approval.isPlayer(html) || code == 404 && Approval.hasApproval(ck);
        if (!player) return false;
        Approval.Value a = Approval.make(Rows.host(URI.create(url)), ck, ua, System.currentTimeMillis());
        if (a == null) return false;
        approve(a);
        return true;
    }

    private synchronized Approval.Value currentApproval() {
        if (!approvalLoaded) {
            approval = Approval.decode(option(APPROVAL_KEY));
            approvalLoaded = true;
        }
        return approval;
    }

    private synchronized void approve(Approval.Value a) {
        approval = a;
        approvalLoaded = true;
        option(APPROVAL_KEY, Approval.encode(a));
    }

    // The site asked for its check again: what we hold is dead.
    private synchronized void forgetApproval() {
        approval = null;
        approvalLoaded = true;
        option(APPROVAL_KEY, "");
    }

    private String ua() {
        Approval.Value a = currentApproval();
        return a == null ? UA : a.ua();
    }

    // ---- the balancer ----

    @Override
    public void forget(Title t) {
        String key = t.type + "_" + t.tmdb;
        String embed = embeds.get(key, System.currentTimeMillis());
        embeds.forget(key);
        if (embed != null) lists.forget(embed);
    }

    // onomovie's search takes a kinopoisk or an imdb id, never a title.
    @Override
    public List<Item> find(Title t) throws Exception {
        List<Rows.Row> rows = new ArrayList<>();
        try {
            String key = t.type + "_" + t.tmdb;
            long now = System.currentTimeMillis();
            String embed = embeds.get(key, now);
            if (embed == null) embed = search(t);
            if (embed.isEmpty()) throw new Problem(NO_ADDRESS);
            int[] got = new int[2];
            JSONArray file = playlist(embed, got);
            if (file == null) {
                if (got[1] == 1 && Rows.trusted(embed)) throw new Check(embed, PARENT, ASK);
                throw new Problem(NO_ADDRESS);
            }
            embeds.put(key, embed, now);
            int season = t.season, episode = t.episode;
            if (season > 0 && Rows.series(file)) {
                // Lampa's episode as Turbo numbers it: the plugin places every row (watch.hashOf) with its seasons' span
                int[] at = placed(file, t, season, episode);
                if (at == null) return new ArrayList<>();
                season = at[0];
                episode = at[1];
            }
            rows = Rows.rows(file, t.name(), season, episode);
            List<Item> items = new ArrayList<>();
            for (Rows.Row r : rows) {
                items.add(new Item(r.voice(), r.quality(), r.url(), Map.of(), t.name(), null));
                refs.put(refKey(r.url(), r.voice(), r.quality()), new Ref(embed, r.place(), t.name(), r.voice(), r.quality(), r.url()));
            }
            Log.i(TAG, "turbo: " + rows.size() + " rows for " + t.name());
            return items;
        } catch (Problem p) {
            throw p;
        } catch (Check c) {
            throw c;
        } catch (Exception e) {
            Log.w(TAG, "turbo: find " + t.name(), e);
            rows.clear();
            return new ArrayList<>();
        }
    }

    // Lampa's season and episode as Turbo numbers them (turbo() of the plugin: element season choice.season + 1, episode
    // episodeNum, watch_info.span seasonSpan, placed by watch.hashOf with the card's alt); null: Turbo has no such episode.
    private static int[] placed(JSONArray file, Title t, int season, int episode) {
        Map<Integer, List<Integer>> by = new LinkedHashMap<>();
        for (int i = 0; i < file.length(); i++) {
            List<Integer> nums = new ArrayList<>();
            JSONObject se = file.optJSONObject(i);
            JSONArray eps = se == null ? null : se.optJSONArray("folder");
            for (int j = 0; eps != null && j < eps.length(); j++) nums.add(Rows.episodeNum(eps.optJSONObject(j), j));
            by.put(i + 1, nums);
        }
        int[] at = t.place(season, episode, by);
        Log.i(TAG, "turbo: S" + season + "E" + episode + " is " + (at == null ? "not listed" : "its S" + at[0] + "E" + at[1]));
        return at;
    }

    // turbo().search: the Kinopoisk id first (kinopoisk=), the IMDb id (imdb=) when that has no Turbo iframe or there is no kp.
    // "" when it names none.
    private String search(Title t) {
        String imdb = t.imdb == null ? "" : t.imdb.trim();
        int kp = t.kinopoisk();
        if (kp == 0 && imdb.isEmpty()) {
            Log.w(TAG, "turbo: no ids for " + t.name());
            return "";
        }
        // Settings → Turbo domain and id: the user's own obrut link by the same ids, kinobox not asked.
        String own = Rows.ownEmbed(option(DOMAIN_KEY), option(ID_KEY), kp, imdb);
        if (Rows.trusted(own)) return own;
        String embed = kp > 0 ? embed("kinopoisk=" + kp) : "";
        if (embed.isEmpty() && !imdb.isEmpty()) embed = embed("imdb=" + encode(imdb));
        if (embed.isEmpty()) Log.w(TAG, "turbo: no iframe for " + t.name());
        else rememberOwn(embed); // the fields were empty (own above was not trusted): keep this domain and id
        return embed;
    }

    // kinobox's Turbo iframe fills Settings → Turbo domain and id when they are empty, so the next find opens the user's
    // own link and does not ask kinobox again (until the domain goes stale and the fields are cleared by hand).
    private void rememberOwn(String embed) {
        String[] parts = Rows.ownParts(embed);
        if (parts != null) {
            option(DOMAIN_KEY, parts[0]);
            option(ID_KEY, parts[1]);
        }
    }

    private static String encode(String s) {
        return Web.enc(s).replace("+", "%20");
    }

    // The balancer list for the id query (kinopoisk=… or imdb=…): the first Turbo iframe, "" when it names none.
    // The players list the plugin asks (kinobox), one Turbo iframe per film or series.
    private static String embed(String query) {
        String body = players(query);
        if (body.isEmpty()) return "";
        JSONArray data;
        try {
            data = new JSONObject(body).optJSONArray("data");
        } catch (JSONException e) {
            Log.w(TAG, "turbo: players json", e);
            return "";
        }
        for (int i = 0; data != null && i < data.length(); i++) {
            JSONObject p = data.optJSONObject(i);
            if (p == null || !"Turbo".equals(p.optString("type"))) continue;
            String url = p.optString("iframeUrl").trim();
            if (!url.isEmpty()) return url;
        }
        return "";
    }

    private static String refKey(String url, String voice, String quality) {
        return url + "\n" + voice + "\n" + quality;
    }

    private Ref ref(Item item) {
        String url = item.url() == null ? "" : item.url();
        String voice = item.voice() == null ? "" : item.voice();
        String quality = item.quality() == null ? "" : item.quality();
        Ref r = refs.get(refKey(url, voice, quality));
        if (r != null) return r;
        synchronized (refs) {
            for (Ref x : refs.values()) if (x.url().equals(url)) return x;
        }
        return null;
    }

    // The obrut stream link answers with the CDN link in its Location, and takes the embed's site as its referrer:
    // the CDN's own url plays as it is.
    @Override
    public Stream open(Item item) throws Exception {
        Ref ref = ref(item);
        String embed = ref == null ? "" : ref.embed();
        String place = ref == null ? "" : ref.place();
        int[] at = Rows.place(place);
        String target = item.url() == null ? "" : item.url();
        boolean proxied = at != null && local("/turbo/voiceovers") != null;
        if (proxied) {
            // getStream (~17181): with voices an external player gets the helper's /turbo/stream.m3u8; the stream link
            // is resolved when the player loads it (stream()).
            String url = proxied(target, embed, at);
            if (url == null) throw new Problem(NO_LINK);
            return new Stream(url, Map.of("User-Agent", ua()), qualities(item, target, embed, place, at, true, null), List.of(),
                "", "/turbo/voiceovers", "");
        }
        Edge ed = edge(target, embed);
        if (ed.forbidden()) {
            Log.w(TAG, "turbo: human check needed");
            forgetApproval();
            if (!embed.isEmpty()) lists.forget(embed);
            if (Rows.trusted(embed)) throw new Check(embed, PARENT, ASK);
            throw new Problem(ASK);
        }
        if (ed.url() == null) throw new Problem(NO_LINK);
        return new Stream(ed.url(), Map.of("User-Agent", ua()), qualities(item, target, embed, place, at, false, ed.url()), List.of(),
            "", "", "");
    }

    private String proxied(String u, String embed, int[] at) {
        String base = local("/turbo/stream.m3u8");
        if (base == null) return null;
        return base + "?u=" + encode(u) + "&e=" + encode(embed)
            + (at == null || at[0] < 0 || at[1] < 0 ? "" : "&s=" + at[0] + "&ep=" + at[1]);
    }

    private Edge edge(String u, String embed) {
        try {
            URI target = URI.create(u);
            String host = Rows.host(target);
            if (!"https".equals(target.getScheme()) || !Rows.obrut(host)) {
                Log.w(TAG, "turbo: not a stream url");
                return new Edge(null, false);
            }
            Map<String, String> h = new HashMap<>();
            h.put("User-Agent", ua()); // no cookies here: the stream link is asked without the site's
            h.put("Referer", "https://" + refererHost(embed, u) + "/");
            // The CDN's address is this answer's Location: followed here, it would lose the referrer obrut wants.
            Answer a = ask("GET", u, h, null, 20000, false);
            int code = a.code();
            String location = a.headers().get("location");
            InputStream body = a.body();
            body.close(); // the redirect carries no body we need
            if (code == 403) return new Edge(null, true);
            if (code < 300 || code >= 400 || location == null) {
                Log.w(TAG, "turbo: stream HTTP " + code);
                if (!embed.isEmpty()) lists.forget(embed); // its links may have gone stale: ask the embed again
                return new Edge(null, false);
            }
            String edge = Rows.edge(target, location);
            if (edge == null) Log.w(TAG, "turbo: unexpected stream host");
            return new Edge(edge, false);
        } catch (Exception e) {
            Log.w(TAG, "turbo: link " + hostOf(u), e);
            return new Edge(null, false);
        }
    }

    private static String hostOf(String url) {
        try {
            return Rows.host(URI.create(url));
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    // The voice's other rows (every quality of every voice of the episode), from the playlist kept for the row's embed.
    private List<Track> qualities(Item item, String rowUrl, String embed, String place, int[] at, boolean proxied, String edge) {
        JSONArray file = lists.get(embed, System.currentTimeMillis());
        if (file == null) return new ArrayList<>();
        String title = item.title() == null ? "" : item.title();
        List<Rows.Row> ep = at == null ? Rows.rows(file, title, 0, 0)
            : Rows.voiceRows(Rows.episodeVoices(file, at[0], at[1]), title, place);
        String voice = item.voice() == null ? "" : item.voice();
        List<Rows.Row> mine = new ArrayList<>();
        for (Rows.Row r : ep) {
            if (r.voice().equals(voice) && r.quality().matches("\\d+p")) mine.add(r);
        }
        Collections.sort(mine, (a, b) -> Integer.compare(Integer.parseInt(b.quality().replace("p", "")), Integer.parseInt(a.quality().replace("p", ""))));
        List<Track> out = new ArrayList<>();
        for (Rows.Row r : mine) {
            String url;
            if (proxied) {
                int[] p = Rows.place(r.place());
                url = proxied(r.url(), embed, p == null ? at : p);
            } else {
                url = r.url().equals(rowUrl) ? edge : Rows.derived(edge, Integer.parseInt(r.quality().replace("p", "")));
            }
            if (url != null) out.add(new Track(r.quality(), url));
        }
        return out;
    }

    // The embed's own host (the site obrut approved), else the stream's without its "cdn-" prefix.
    private static String refererHost(String embed, String url) {
        try {
            String h = Rows.host(URI.create(embed == null ? "" : embed));
            if (Rows.obrut(h)) return h;
        } catch (IllegalArgumentException e) {
            // no page: the stream's own host answers for it
        }
        try {
            return Rows.host(URI.create(url)).replaceFirst("^cdn-", "");
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    // ---- the embed page's playlist ----

    // A plain request with UA, Accept and the approval's cookies on the host they were earned on; no redirects with a
    // cookie. Without one: the app's own connection, which follows redirects as before.
    private Reply getText(String url, String referer) throws IOException {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", ua());
        h.put("Accept", HTML);
        String cookies = Approval.cookiesFor(currentApproval(), Rows.host(URI.create(url)));
        if (referer != null) h.put("Referer", referer);
        if (cookies == null) return fetch(url, h, null, 20);
        h.put("Cookie", cookies);
        Answer a = ask("GET", url, h, null, 20000, false);
        try (InputStream in = a.body()) {
            return new Reply(a.code(), readText(in));
        }
    }

    // The embed page's playlist, null when obrut asks for its human check instead (or names no playlist).
    private JSONArray playlist(String embed, int[] got) throws IOException {
        if (!Rows.trusted(embed)) {
            Log.w(TAG, "turbo: not an obrut url");
            return null;
        }
        JSONArray have = lists.get(embed, System.currentTimeMillis());
        if (have != null) return have;
        Reply a = getText(embed, PARENT);
        String html = a.body();
        got[0] = a.code();
        if (Approval.isCheck(html)) {
            got[1] = 1;
            Log.w(TAG, "turbo: human check needed");
            needCheck(embed);
            return null;
        }
        JSONObject cfg = Rows.decode(html);
        JSONArray file = cfg == null ? null : cfg.optJSONArray("file");
        if (file == null) {
            Log.w(TAG, "turbo: no playlist HTTP " + a.code());
            return null;
        }
        lists.put(embed, file, System.currentTimeMillis());
        return file;
    }

    private void needCheck(String embed) {
        forgetApproval();
        if (embed != null) lists.forget(embed); // after the check the playlist is asked again
    }

    private static String readText(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) >= 0; ) out.write(b, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    // ---- the local server's routes: turbo.mjs's paths, for the player and for Lampa itself in LampaX Mobile ----

    private static Answer send(int code, String type, byte[] body) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", type);
        h.put("Content-Length", String.valueOf(body.length));
        return new Answer(code, h, new ByteArrayInputStream(body));
    }

    private static Answer send(int code, String type, String body) {
        return send(code, type, body.getBytes(StandardCharsets.UTF_8));
    }

    private static Answer text(int code, String body) {
        return send(code, TEXT, body);
    }

    private static Answer json(int code, String body) {
        return send(code, JSON, body);
    }

    private static Answer redirect(String location) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Location", location);
        h.put("Cache-Control", "no-store");
        h.put("Content-Length", "0");
        return new Answer(302, h, new ByteArrayInputStream(new byte[0]));
    }

    private static String first(Map<String, List<String>> query, String name) {
        List<String> v = query == null ? null : query.get(name);
        return v == null || v.isEmpty() ? null : v.get(0);
    }

    private static List<String> all(Map<String, List<String>> query, String name) {
        List<String> v = query == null ? null : query.get(name);
        return v == null ? List.of() : v;
    }

    private static int number(String s) {
        return s != null && s.matches("\\d{1,6}") ? Integer.parseInt(s) : -1;
    }

    // req.base() of HelperHttp: the Host header when plain, else the local server's own origin.
    private String base(Map<String, String> headers) {
        String at = local("/turbo/status");
        String path = at == null ? "/turbo/status" : at.substring(at.indexOf('/', at.indexOf("://") + 3));
        String origin = at == null ? "http://127.0.0.1" : at.substring(0, at.length() - path.length());
        String host = headers == null ? null : headers.get("host");
        if (host != null && host.matches("(?i)^[a-z0-9.:\\[\\]-]+$")) origin = "http://" + host;
        return origin;
    }

    @Override
    public Answer serveAll(String method, String path, String search, Map<String, List<String>> query, Map<String, String> headers) throws Exception {
        if (path == null) return null;
        if ("/turbo/playlist".equals(path) || "/turbo/verify".equals(path)) {
            String embed = first(query, "url");
            if (embed == null || Web.parse(embed) == null) return json(400, "{\"error\":\"bad url\"}");
            if (!Rows.trusted(embed)) return json(400, "{\"error\":\"not a turbo url\"}");
            if ("/turbo/verify".equals(path)) {
                // turbo.mjs redirects to obrut's checkbox page proxied through itself; the app opens its own check
                // screen on that page (the Check the app catches) and the plugin's frame stays empty under it.
                needCheck(embed);
                throw new Check(embed, PARENT, "");
            }
            lastEmbed = embed;
            int[] got = new int[2];
            JSONArray file = playlist(embed, got);
            // turbo.mjs: obrut's 404 (no such title, past the check) is an empty list, not the check again
            if (file != null) return json(200, new JSONObject().put("file", Rows.slim(file)).toString());
            if (got[1] == 1 || got[0] == 0) return json(200, "{\"verify\":true}");
            if (got[0] == 404) return json(200, "{\"file\":[]}");
            return json(502, "{\"error\":\"turbo " + got[0] + "\"}");
        }
        if ("/turbo/status".equals(path)) { // the plugin's poll while the check is open
            return json(200, "{\"approved\":" + (currentApproval() != null) + "}");
        }
        if ("/turbo/stream".equals(path)) {
            String u = first(query, "u");
            if (u == null || Web.parse(u) == null) return json(400, "{\"error\":\"bad stream url\"}");
            if (!Rows.trusted(u)) return json(400, "{\"error\":\"not a turbo stream\"}");
            Edge e = edge(u, lastEmbed == null ? "" : lastEmbed);
            if (e.forbidden()) {
                forgetApproval();
                if (lastEmbed != null) lists.forget(lastEmbed);
                return json(502, "{\"error\":\"stream\"}");
            }
            if (e.url() == null) return json(502, "{\"error\":\"stream\"}");
            String base = base(headers);
            // Lampa asks with json=1 and hands the link to its player: a redirect from here to the CDN makes the
            // browser send Origin: null, which the CDN refuses.
            if (first(query, "json") != null && !first(query, "json").isEmpty()) {
                return json(200, new JSONObject().put("url", Rows.cdnProxyUrl(e.url(), base)).toString());
            }
            return redirect(Rows.cdnProxyUrl(e.url(), base));
        }
        if (path.startsWith("/turbo/cdn/")) {
            Matcher m = Pattern.compile("^/turbo/cdn/([^/]+)(/.*)?$").matcher(path);
            if (!m.matches()) return null;
            return cdn(m.group(1), m.group(2) == null ? "/" : m.group(2), search == null ? "" : search, headers, base(headers));
        }
        if ("/turbo/master.m3u8".equals(path)) return master(query, headers);
        if ("/turbo/voiceovers".equals(path) || "/turbo/stream.m3u8".equals(path)) {
            boolean voices = "/turbo/voiceovers".equals(path);
            String u = first(query, "u");
            String e = first(query, "e");
            URI target;
            try {
                target = URI.create(u == null ? "" : u);
            } catch (IllegalArgumentException x) {
                target = null;
            }
            // Only obrut's own embed and stream links, over https (the embed page is the referrer the link wants). The voices
            // ask needs no u (turbo.mjs reads it with a default); with one it must be obrut's.
            boolean linkOk = target != null && "https".equals(target.getScheme()) && Rows.obrut(Rows.host(target));
            if (e == null || !Rows.trusted(e) || (voices ? u != null && !u.isEmpty() && !linkOk : !linkOk)) {
                return json(400, "{\"error\":\"not a turbo url\"}");
            }
            if (voices) {
                // turbo.mjs: s and ep are digits; without them the episode is the one holding u
                int s = number(first(query, "s")), ep = number(first(query, "ep"));
                if ((s < 0 || ep < 0) && (u == null || u.isEmpty())) return json(400, "{\"error\":\"bad episode\"}");
                Voices v = voiceovers(u, e, s, ep);
                return json(v.code(), v.body());
            }
            String playlist = stream(u, e);
            if (playlist == null) {
                Log.w(TAG, "turbo: stream.m3u8 not served");
                return text(502, "playlist");
            }
            return send(200, HLS, playlist);
        }
        return null;
    }

    // /turbo/voiceovers: the voices of the episode named by the request's own e (embed), s and ep (from 0; else the episode
    // holding the link u), the embed's playlist re-read when none is kept, so it answers after the app's process was
    // started again. 503 verify: the embed asks its human check.
    private Voices voiceovers(String u, String e, int s, int ep) throws IOException, JSONException {
        JSONArray file = playlist(e, new int[2]);
        if (file == null) return new Voices(503, "{\"error\":\"verify\"}");
        JSONArray voices = s >= 0 && ep >= 0 ? Rows.episodeVoices(file, s, ep) : Rows.episodeOf(file, u);
        if (voices == null || voices.length() == 0) return new Voices(404, "{\"error\":\"no episode\"}");
        final String embed = e;
        final int[] at = s >= 0 && ep >= 0 ? new int[] {s, ep} : null;
        List<Rows.Row> rows = Rows.voiceRows(voices, "", "");
        return new Voices(200, Rows.voiceovers(rows, u == null ? "" : u, link -> proxied(link, embed, at)));
    }

    // /turbo/stream.m3u8 of turbo.mjs: obrut's stream link to the CDN link, its playlist with absolute URIs; null when it fails.
    private String stream(String u, String e) throws IOException {
        Edge ed = edge(u, e);
        if (ed.forbidden()) {
            forgetApproval();
            if (e != null) lists.forget(e);
            return null;
        }
        if (ed.url() == null) return null;
        Reply a = getText(ed.url(), null);
        return a.code() < 300 && a.body().contains("#EXTM3U") ? Rows.absolute(a.body(), ed.url()) : null;
    }

    // /turbo/cdn/<host>/<path>: all CDN traffic (playlists and segments) through this origin, so the page's player
    // never asks the CDN itself.
    private Answer cdn(String host, String rest, String search, Map<String, String> headers, String base) throws Exception {
        if (!Rows.cdn(host.toLowerCase(Locale.ROOT))) return json(400, "{\"error\":\"bad cdn host\"}");
        String range = headers == null ? null : headers.get("range");
        String url = "https://" + host + rest + search;
        Answer a = null;
        String gotUrl = url;
        URI current = URI.create(url);
        for (int hops = 0; ; hops++) {
            Map<String, String> h = new HashMap<>();
            h.put("User-Agent", ua());
            if (range != null && !range.isEmpty()) h.put("Range", range);
            close(a);
            a = ask("GET", gotUrl, h, null, 20000, false);
            int code = a.code();
            String location = a.headers().get("location");
            if (code >= 300 && code < 400 && location != null && hops < 5) {
                current = current.resolve(location);
                gotUrl = current.toString();
                continue;
            }
            break;
        }
        int code = a.code();
        try {
            String finalHost = current.getHost() == null ? "" : current.getHost().toLowerCase(Locale.ROOT);
            if (!Rows.cdn(finalHost)) {
                close(a);
                return json(502, "{\"error\":\"unexpected cdn host\"}");
            }
            if (rest.endsWith(".m3u8")) {
                String text;
                try (InputStream in = a.body()) {
                    text = readText(in);
                }
                if (!text.contains("#EXTM3U")) return json(502, "{\"error\":\"playlist\"}");
                return send(200, HLS, Rows.proxyPlaylist(text, gotUrl, base));
            }
            Map<String, String> out = new LinkedHashMap<>();
            String enc = a.headers().get("content-encoding");
            for (String name : new String[] {"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"}) {
                if (name.equals("Content-Length") && enc != null) continue;
                String v = a.headers().get(name.toLowerCase(Locale.ROOT));
                if (v != null) out.put(name, v);
            }
            return new Answer(code, out, a.body());
        } catch (Exception e) {
            close(a);
            throw e;
        }
    }

    private static void close(Answer a) {
        if (a == null) return;
        try {
            a.body().close();
        } catch (IOException e) {
            // already gone
        }
    }

    // /turbo/master.m3u8: one playlist with every voice as an audio track, its links in this server's /turbo/cdn/ form.
    private Answer master(Map<String, List<String>> query, Map<String, String> headers) throws JSONException {
        String baseParam = first(query, "base");
        Web.Url b = baseParam == null ? null : Web.parse(baseParam);
        Web.Url own = Web.parse(base(headers));
        boolean proxyForm = b != null && own != null && b.origin().equals(own.origin()) && b.path().startsWith("/turbo/cdn/")
            && b.path().endsWith("/") && b.search().isEmpty() && b.hash().isEmpty()
            && Rows.cdn(b.path().substring("/turbo/cdn/".length()).split("/")[0].toLowerCase(Locale.ROOT));
        if (!proxyForm) return json(400, "{\"error\":\"bad base\"}");
        List<String> asked = all(query, "a");
        List<Rows.Track> tracks = new ArrayList<>();
        for (String a : asked) {
            Matcher m = Pattern.compile("^(\\d{1,2}):([\\s\\S]*)$").matcher(a);
            if (m.find()) tracks.add(new Rows.Track(Integer.parseInt(m.group(1)), m.group(2)));
        }
        if (asked.isEmpty() || asked.size() > 32 || tracks.size() != asked.size()) return json(400, "{\"error\":\"bad tracks\"}");
        String d = first(query, "d");
        String aqParam = first(query, "aq");
        int audioQ = aqParam == null ? 240 : number(aqParam);
        String qParam = first(query, "q") != null ? first(query, "q") : first(query, "qs") != null ? first(query, "qs") : "240,360,480,720,1080";
        String[] qs = qParam.split(",", -1);
        int[] qualities = new int[qs.length];
        boolean known = Rows.knownQuality(audioQ);
        for (int i = 0; i < qs.length; i++) {
            qualities[i] = number(qs[i]);
            known &= Rows.knownQuality(qualities[i]);
        }
        if ((d != null && !d.matches("\\d{1,2}")) || !known) return json(400, "{\"error\":\"bad quality\"}");
        return send(200, HLS, Rows.masterPlaylist(b.href(), tracks, d == null ? tracks.get(0).n() : Integer.parseInt(d), qualities, audioQ));
    }
}
