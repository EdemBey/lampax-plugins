package lampax.alloha;

import android.util.Log;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Alloha, the balancer of Lampa's online_mod.js (alloha, ~16100-16800) with its helper server (server/alloha.mjs): the search by
 * the card's ids, the rows, and the stream through the app's local server, where this plugin signs the playlist and every
 * segment (Player). The app keeps what is not Alloha's to break: the server itself, the network stack, kinobox's list.
 */
public final class Alloha extends Player {
    // Settings → Alloha token: the user's own, for Alloha's API when kinobox has nothing ("": none). The app's lookups of
    // Kinopoisk ids read the same one.
    private static final String TOKEN = "alloha_token";
    // What the app says of a link that didn't come: one of its own texts, so it is shown in the user's language.
    private static final String NO_LINK = "Can't get the link. Try another one.";

    // What the plugin keeps while the page is open (alloha: the players answer's iframe, then only filtred()): the card's
    // translations {name, quality, iframe}; a find for another episode or season only puts the episode into each iframe.
    // Nothing found and every failure are not kept (the next find asks again); the iframe's token is the page's own, and
    // the signed session (infos) is another cache with its own life.
    private final Keep<List<String[]>> translations = new Keep<>();
    // The title's seasons and episodes (the plugin's getPage: the player page's fileList.all, read once at its search); kept as
    // the translations are, a failed read is not kept (empty: the episode goes as asked).
    private final Keep<Map<Integer, Map<Integer, Set<Integer>>>> seasons = new Keep<>();

    public Alloha() {}

    // Its list has a season's episode 0, as Kodik's.
    @Override
    public boolean specials() {
        return true;
    }

    // An OVA picked from an anime's list is searched by its own Kinopoisk id, never by its show's.
    @Override
    public boolean parts() {
        return true;
    }

    @Override
    public boolean bests() {
        return true;
    }

    // A part is kept apart from its show.
    private static String held(Title t) {
        return t.type + "_" + t.tmdb + (t.part == 0 ? "" : "#ova" + t.part);
    }

    @Override
    public void forget(Title t) {
        translations.forget(held(t));
        seasons.forget(held(t));
    }

    // The balancer's own list for the film: one row per translation, its page the link is asked of. The Kinopoisk id
    // first, the IMDb id when the answer holds no Alloha player (the plugin's alloha search, online_mod.js ~16113).
    @Override
    public List<Item> find(Title t) {
        List<Item> rows = new ArrayList<>();
        try {
            String key = held(t);
            long now = System.currentTimeMillis();
            List<String[]> found = translations.get(key, now);
            if (found == null) {
                found = search(t);
                if (!found.isEmpty()) translations.put(key, found, System.currentTimeMillis());
            }
            int season = t.season, episode = t.episode;
            if (season > 0 && !found.isEmpty()) {
                // Lampa's episode as Alloha numbers it (the plugin places its list: watch.hashOf); its list unread: as asked
                Map<Integer, Map<Integer, Set<Integer>>> list = seasonsOf(key, found.get(0)[2]);
                if (!list.isEmpty()) {
                    Map<Integer, List<Integer>> by = new LinkedHashMap<>();
                    for (Map.Entry<Integer, Map<Integer, Set<Integer>>> s : list.entrySet()) by.put(s.getKey(), new ArrayList<>(s.getValue().keySet()));
                    // episode 0 (an OVA kept there, the plugin's page lists it): Alloha's season is the one episode 1 is placed in
                    boolean zero = episode == 0;
                    int[] at = t.place(season, zero ? 1 : episode, by);
                    if (at != null && zero) at = new int[] {at[0], 0};
                    Log.i(TAG, "alloha: S" + season + "E" + episode + " is " + (at == null ? "not listed" : "its S" + at[0] + "E" + at[1]));
                    if (at == null) return rows;
                    season = at[0];
                    episode = at[1];
                    // only the voices that have this episode (the plugin's filter: all[season][episode]); else Alloha's 404 page
                    Map<Integer, Set<Integer>> episodes = list.get(season);
                    Set<Integer> voices = episodes == null ? null : episodes.get(episode);
                    if (voices == null && zero) return rows; // no episode 0 there
                    if (voices != null) found = Api.voicedIn(found, voices);
                } else if (episode == 0) {
                    return rows; // no list to tell an episode 0 by
                }
            }
            if (season == 0 && !found.isEmpty()) filmMarks(key, found.get(0)[2]);
            for (String[] f : found) {
                String page = Sign.withEpisode(f[2], season, episode);
                // the uhd mark the season list's page carried (markUhd): 4K shows before the voice plays (the owner's ask, 2026-12-09)
                rows.add(new Item(f[0], Api.listQuality(f[1], uhd(page)), page, Collections.<String, String>emptyMap(), "", null));
            }
            Log.i(TAG, "alloha: " + rows.size() + " rows for " + t.type + " " + t.tmdb);
        } catch (Exception e) {
            Log.w(TAG, "alloha: find " + t.type + " " + t.tmdb, e);
            rows.clear();
        }
        return rows;
    }

    private Map<Integer, Map<Integer, Set<Integer>>> seasonsOf(String key, String page) {
        Map<Integer, Map<Integer, Set<Integer>>> held = seasons.get(key, System.currentTimeMillis());
        if (held != null) return held;
        Map<Integer, Map<Integer, Set<Integer>>> out = Collections.emptyMap();
        try {
            JSONObject fileList = fileListOf(page);
            if (fileList != null) {
                out = Api.seasons(fileList);
                markUhd(fileList, page); // the same page marks each voice and episode uhd: the rows say 2160p from it
            }
        } catch (Exception e) {
            Log.w(TAG, "alloha: no season list: " + e);
        }
        if (!out.isEmpty()) seasons.put(key, out, System.currentTimeMillis());
        return out;
    }

    // A film's uhd marks, before any voice plays: its player page asked once a title (the owner's ask, 2026-12-09: 4K on
    // "Where to watch" for films too). shortcut: kept for the plugin's life with the marks; a failed read is asked again.
    private final Set<String> filmMarked = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    private void filmMarks(String key, String page) {
        if (!filmMarked.add(key)) return;
        try {
            JSONObject fileList = fileListOf(page);
            if (fileList != null) markUhd(fileList, page);
        } catch (Exception e) {
            filmMarked.remove(key);
            Log.w(TAG, "alloha: no film marks: " + e);
        }
    }

    // With the user's own token (Settings → Alloha token): Alloha's own API alone, by the Kinopoisk id, again by the IMDb
    // id; kinobox is not asked. Without it: the players list (kinobox, which the app asks as its browser, for Turbo too), the
    // same two ways. An OVA comes with its own Kinopoisk id and no IMDb id (Title.part).
    private List<String[]> search(Title t) throws Exception {
        int kp = t.kinopoisk();
        String query = Api.query(kp, t.imdb);
        if (query.isEmpty()) return new ArrayList<>();
        String again = Api.again(kp, t.imdb);
        String token = option(TOKEN).trim();
        List<String[]> found;
        if (token.isEmpty()) {
            String body = players(query);
            found = Api.listed(body);
            if (found.isEmpty() && !again.isEmpty()) found = Api.listed(body = players(again));
            // keep kinobox's token (never logged): the next film asks Alloha's own API
            if (!found.isEmpty() && !Api.token(body).isEmpty()) option(TOKEN, Api.token(body));
        } else {
            found = own(token, query);
            if (found.isEmpty() && !again.isEmpty()) found = own(token, again);
        }
        trust(found);
        if (found.isEmpty()) Log.w(TAG, "alloha: nothing for " + t.type + " " + t.tmdb + (token.isEmpty() ? " (no own token)" : " (own token)"));
        return found;
    }

    private static final String HOSTS = "hosts"; // kept across starts: the player asks an episode's marks after the app was gone too

    // The hosts of the player pages the search named are Alloha's from now on (Api.named).
    private synchronized void trust(List<String[]> found) {
        String had = option(HOSTS), now = had;
        for (String[] f : found) now = Api.named(now, f[2]);
        if (now.equals(had)) return;
        option(HOSTS, now);
        Log.i(TAG, "alloha: a new domain, " + now.substring(now.lastIndexOf('\n') + 1));
    }

    private boolean allowed(String page) {
        return Api.isAllowedIframe(page, option(HOSTS));
    }

    private List<String[]> own(String token, String query) throws IOException {
        Got a = api(token, query);
        return a.code() == 200 ? Api.translations(a.body()) : new ArrayList<String[]>();
    }

    private volatile long apiDown;

    // Alloha's API, then its mirror when api.alloha.tv can't be reached or answers something that isn't its JSON (a
    // block page): the owner's call, 2026-12-09, not in the plugin of Lampa. Never logged: the url holds the token.
    private Got api(String token, String query) throws IOException {
        Map<String, String> h = browser("cross-site", "empty", "cors");
        h.put("Accept", "application/json, text/plain, */*");
        try {
            if (System.currentTimeMillis() < apiDown) throw new IOException("down"); // straight to the mirror
            Got a = fetch(Api.searchUrl(Api.SEARCH, token, query), "GET", h, null, TIMEOUT);
            if (a.code() == 200 && a.body().startsWith("{")) return a;
            Log.w(TAG, "alloha: api " + a.code() + ", the mirror");
        } catch (IOException e) {
            if (!Thread.currentThread().isInterrupted() && System.currentTimeMillis() >= apiDown) apiDown = System.currentTimeMillis() + 120_000;
            Log.w(TAG, "alloha: api unreachable, the mirror: " + e.getClass().getSimpleName());
        }
        return fetch(Api.searchUrl(Api.MIRROR, token, query), "GET", h, null, TIMEOUT);
    }

    // The labels the pressed episode listed: a playlist's other episodes reuse them (subsFor(elem, external && element)).
    private volatile List<String> pressed = Collections.emptyList();

    /**
     * The row's link: the episode signed once and handed to the app's local server, where this plugin signs each segment as the
     * player asks for it and walks the recovery ladder when the CDN refuses one. A refusal keeps the episode quiet for a while,
     * which is all the player can be told. With it: the quality menu, the subtitles, the skip marks and the voices' path.
     */
    @Override
    public Stream open(Item item, boolean later) throws Problem {
        String src = item == null || item.url() == null ? "" : item.url();
        if (!src.startsWith("http")) throw new Problem(NO_LINK);
        String key = Sign.episodeKey(src);
        long quiet = Math.max(until(blocks, key), until(failures, key));
        if (System.currentTimeMillis() < quiet) {
            Log.w(TAG, "alloha: cooldown " + ((quiet - System.currentTimeMillis()) / 1000 + 1) + "s for "
                + src.replaceAll("\\?.*", "")); // the query carries the tokens
            throw new Problem(NO_LINK);
        }
        remember(key, src); // the routes ask by key alone, and the page is what a re-resolve needs
        String url;
        if (later) {
            // A playlist's other episodes: the plugin's /qualities answers a fixed list without a resolve ("a resolve here would
            // cost a /bnsi per episode"); the episode resolves when the player loads it (playlist()).
            url = hls(key, "", "");
        } else {
            try {
                // Resolve only: prepared() would close the socket of the episode playing (one at a time); playlist() opens it.
                Info info = info(src);
                String label = chosen(info.qualities);
                if (label == null) {
                    IOException none = new IOException("bnsi: 404 without hlsSource");
                    cooldown(key, none);
                    throw none;
                }
                Log.i(TAG, "alloha: " + label + "p through the proxy");
                url = hls(key, label, "");
            } catch (Exception e) {
                // The cooldown is set where the resolve or the socket failed, not here: this may be a cooldown's own answer.
                Log.w(TAG, "alloha: no link, " + e.getMessage());
                throw new Problem(NO_LINK);
            }
        }
        if (url == null) throw new Problem(NO_LINK); // the local server isn't running
        Info info = infos.get(key);
        boolean allowed = allowed(src);

        // The player's quality menu: every quality the resolved episode lists, best first, each as the local server's address
        // for it (the link is the chosen one's: the same string, so the player starts on it).
        List<String> labels = info == null ? new ArrayList<String>() : new ArrayList<>(info.qualities.keySet());
        // A playlist's other episodes: /qualities without real=1 (alloha.mjs QUALITIES), the plugin dropping 1440 and 2160
        // where the voice has no uhd mark (getStream); the player falls back in pickQuality for one the episode lacks.
        if (info == null && later && allowed) {
            labels = new ArrayList<>(uhd(src) ? Api.QUALITIES : Api.QUALITIES.subList(0, 4));
        }
        Collections.sort(labels, (a, b) -> Integer.compare(digits(b), digits(a)));
        List<Track> qualities = new ArrayList<>();
        for (String label : labels) qualities.add(new Track(label.matches("\\d+") ? label + "p" : label, hls(key, label, "")));

        // The episode's subtitle tracks through /sub.vtt (the player runs on this device). Forced ones go last: ExoPlayer
        // turns on the first sideloaded track, and Alloha lists a forced one (signs only) first.
        List<Track> subtitles = new ArrayList<>();
        String sub = local("/sub.vtt");
        if (sub != null && allowed) {
            List<String> names = new ArrayList<>();
            if (later) {
                names.addAll(pressed);
            } else if (info != null) {
                for (Sign.Subtitle x : info.subtitles) names.add(x.label());
                Collections.sort(names, (a, b) -> Boolean.compare(forced(a), forced(b)));
                pressed = Collections.unmodifiableList(new ArrayList<>(names));
            }
            for (String label : names) subtitles.add(new Track(label, sub + "?url=" + Web.encode(src) + "&label=" + Web.encode(label)));
        }

        // The row's own skip marks as an X-DDD-Segments entry: alloha_skips of the plugin (~16359) handed over as {url}, here
        // inline {segments} (DDD reads both; the marks are already in the resolve, so no second fetch). Not resolved (a
        // playlist's later episode): the plugin's alloha_skips, the player asks /skips itself.
        String skips = "";
        try {
            String at = local("/skips");
            if (info != null) skips = Voices.segments(info.skips);
            else if (at != null && allowed) skips = new JSONObject().put("url", at + "?url=" + Web.encode(src)).toString();
        } catch (JSONException e) {
            skips = "";
        }

        // first.voiceoverPath of the plugin (~16664): DDD asks the item's own address with this path (/voiceovers).
        String voices = info == null ? "" : path(local("/voiceovers"));
        return new Stream(url, Collections.<String, String>emptyMap(), qualities, subtitles, skips, voices);
    }

    @Override
    public Stream open(Item item) throws Problem {
        return open(item, false);
    }

    private static boolean forced(String label) {
        return label.toLowerCase(Locale.ROOT).contains("forced");
    }

    // The path of one of the local server's addresses.
    private static String path(String address) {
        return address == null ? "" : address.substring(address.indexOf('/', address.indexOf("://") + 3));
    }

    // qWatch's /qualities?real=1 of the plugin: the best resolution the voice really lists (the resolve is kept for the
    // play), 0 when it cannot be had; allohaBest drops 1440 and 2160 without the uhd mark.
    @Override
    public int best(Item item) {
        String src = item == null || item.url() == null ? "" : item.url();
        if (!src.startsWith("http") || !allowed(src)) return 0;
        try {
            int max = 0;
            Info info = info(src);
            boolean uhd = uhd(src);
            for (String label : info.qualities.keySet()) {
                int n = digits(label);
                if (n > max && (uhd || n != 2160 && n != 1440)) max = n;
            }
            return max;
        } catch (Exception e) {
            Log.w(TAG, "alloha: qualities " + e.getMessage());
            return 0;
        }
    }

    // ---- the local server's paths: alloha.mjs's routes, for the player and for Lampa itself in LampaX Mobile ----

    private static final String TEXT = "text/plain; charset=utf-8", JSON = "application/json; charset=utf-8", VTT = "text/vtt; charset=utf-8",
        HLS = "application/vnd.apple.mpegurl", BYTES = "application/octet-stream";
    private static final List<String> EPISODE = Arrays.asList("/sub.vtt", "/skips", "/page", "/tracks", "/qualities", "/audios", "/subs");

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

    /**
     * /play.m3u8, /stream.m3u8 and /seg: the HLS the player is handed. /voiceovers, /sub.vtt, /skips, /page, /tracks,
     * /qualities, /audios and /subs: what the player and the plugin of Lampa ask of an episode. What is thrown here the app
     * answers as 502 "failed", with the path alone in its log (the query carries the page's token).
     */
    @Override
    public Answer serve(String method, String path, Map<String, String> query, Map<String, String> headers) throws Exception {
        if ("/play.m3u8".equals(path) || "/stream.m3u8".equals(path) || "/seg".equals(path)) {
            if (!"GET".equals(method)) {
                Answer no = text(405, "only GET");
                no.headers().put("Allow", "GET");
                return no;
            }
            return "/seg".equals(path) ? segment(query, headers.get("range")) : list(query);
        }
        if ("/voiceovers".equals(path)) {
            // alloha.mjs asks by the iframe url; the app's own address names the episode by its key (the item's query).
            // The plugin's item (LampaX Mobile's AndroidJS hands it to DDD) names the episode by its iframe url and voice.
            String src = query.get("url");
            if (src != null && allowed(src)) return send(200, JSON, voiceovers(key(src), Sign.param(src, "audio")));
            String k = query.get("k");
            if (k == null || !known(k)) return text(400, "bad url");
            return send(200, JSON, voiceovers(k, query.get("a")));
        }
        if (!EPISODE.contains(path)) return null;
        String src = query.get("url");
        if (!allowed(src)) return text(400, "bad url");
        if ("/page".equals(path) || "/tracks".equals(path)) {
            Page page = playerPage(src);
            return send(page.code(), JSON, page.fileList());
        }
        if ("/qualities".equals(path)) {
            // Without real=1 answered right away: Lampa asks this for every episode of the season before playback starts.
            List<String> labels = Api.QUALITIES;
            if ("1".equals(query.get("real"))) {
                Sign.Source chosen = Voices.chosen(iframeInfo(src).sources, Sign.param(src, "audio"));
                labels = chosen == null ? Collections.<String>emptyList() : Api.real(chosen.qualities());
            }
            return send(200, JSON, Api.qualitiesAnswer(base(headers.get("host")), src, labels));
        }
        if ("/audios".equals(path)) return send(200, JSON, Api.audiosAnswer(iframeInfo(src).sources));
        if ("/subs".equals(path)) return send(200, JSON, Api.subsAnswer(iframeInfo(src).subtitles));
        if ("/skips".equals(path)) { // alloha.mjs /skips: the episode's marks, from its own resolve
            return send(200, JSON, new JSONObject(iframeInfo(src).skips).toString());
        }
        return subtitle(query.get("label"), src);
    }

    // The base of the request: the Host header when it is plain (alloha.mjs), else the local server's own; then where the
    // server has this plugin's paths.
    private String base(String host) {
        String at = local("/play.m3u8");
        if (at == null) at = "http://127.0.0.1/play.m3u8";
        String path = path(at), origin = at.substring(0, at.length() - path.length());
        if (host != null && host.matches("(?i)^[a-z0-9.:\\[\\]-]+$")) origin = "http://" + host;
        return origin + path.substring(0, path.length() - "/play.m3u8".length());
    }

    // The playlist: what Alloha signs, its URIs sent back here (a segment carrying the second it starts at).
    private Answer list(Map<String, String> query) {
        String key = query.get("k") == null ? "" : query.get("k");
        String audio = query.get("a");
        // alloha.mjs /play.m3u8 and /stream.m3u8: the plugin in Lampa (LampaX Mobile) names the episode by its iframe
        // url, the voice in its &audio=; the app's own links name it by key.
        String src = query.get("url");
        if (src != null) {
            if (!allowed(src)) return text(400, "bad url");
            key = key(src);
            audio = Sign.param(src, "audio");
        }
        try {
            return send(200, HLS, playlist(key, query.get("q") == null ? "" : query.get("q"), audio));
        } catch (Exception e) {
            // 503: hls.js asks again where a 500 makes it give up.
            Log.w(TAG, "playproxy: playlist " + e.getMessage());
            return text(503, "playlist not ready");
        }
    }

    private static void shut(Answer a) {
        try {
            if (a != null) a.body().close();
        } catch (IOException e) {
            // already gone
        }
    }

    // The segment: the CDN's bytes with this session's headers, the player's Range passed on and the answer's back,
    // streamed as it comes with the headers a player reads.
    private Answer segment(Map<String, String> query, String range) {
        String key = query.get("k") == null ? "" : query.get("k");
        String asked = query.get("u") == null ? "" : query.get("u"), url = relocate(key, asked);
        if (!cdn(url)) return text(403, "not a cdn address");
        try {
            revive(key);
        } catch (Exception e) {
            Log.w(TAG, "playproxy: segment not asked, " + e.getMessage());
            return text(503, "session blocked");
        }
        url = relocate(key, asked);
        // A closed range is a picture for seeking (DDD), maybe of the voice just left: refused, it opens no new session, or the
        // video would lose its own. The video's segments are asked whole, or from a byte on.
        boolean picture = range != null && !range.isEmpty() && !range.endsWith("-");
        for (int attempt = 0; ; attempt++) {
            Answer c = null;
            try {
                Map<String, String> h = headersFor(key);
                if (range != null && !range.isEmpty()) h.put("Range", range);
                c = ask("GET", url, h, null, TIMEOUT, true);
                int code = c.code();
                String vd = c.headers().get("x-vd");
                if (!picture && refused(code) && (attempt == 0 || attempt == 1 && !blocked(vd))) {
                    Log.w(TAG, "playproxy: segment " + code + " " + vd + ", recovering");
                    shut(c);
                    held(key, asked);
                    if (attempt == 1) recover(key, false, true); // signed anew and refused: the address itself is too old
                    else if (blocked(vd) || !follow(key, asked)) recover(key, blocked(vd), false);
                    url = relocate(key, asked); // the refresh may have moved the file
                    continue;
                }
                if (code >= 300 && code < 400) {
                    // Signed headers must never travel to another address: an answer the player retries is right.
                    shut(c);
                    Log.w(TAG, "playproxy: segment redirect " + code + ", not followed");
                    return text(502, "redirect");
                }
                if (code >= 400) {
                    shut(c);
                    Log.w(TAG, "playproxy: segment HTTP " + code + " " + vd);
                    return text(code, "segment HTTP " + code);
                }
                seen(key, query.get("n"), query.get("t"), c.headers().get("content-length"));
                Map<String, String> out = new LinkedHashMap<>();
                String type = c.headers().get("content-type");
                out.put("Content-Type", type == null || type.isEmpty() ? BYTES : type);
                for (String name : new String[] {"Content-Length", "Content-Range", "Accept-Ranges"}) {
                    String v = c.headers().get(name.toLowerCase(Locale.ROOT));
                    if (v != null && !v.isEmpty()) out.put(name, v);
                }
                return new Answer(code, out, c.body());
            } catch (Exception e) {
                shut(c);
                Log.w(TAG, "playproxy: segment failed, " + e.getMessage());
                return text(502, "segment failed");
            }
        }
    }

    // /sub.vtt: by label, so the plugin can hand the player links for episodes it has not resolved yet. An external
    // player fails the whole episode when one of its subtitle links fails, so what cannot be served is an empty track.
    private Answer subtitle(String label, String src) throws Exception {
        Info info = iframeInfo(src);
        Sign.Subtitle sub = null;
        for (Sign.Subtitle x : info.subtitles) {
            if (x.label().equals(label)) {
                sub = x;
                break;
            }
        }
        String why = null;
        String text = null;
        Web.Url target = sub == null ? null : Web.parse(sub.src());
        if (sub == null) why = "no such label";
        else if (target == null) why = "bad url";
        else if (!Api.isSubtitleHost(sub.src())) why = "foreign host";
        else {
            text = subtitle(info, target.href());
            if (text == null) why = "cdn";
        }
        if (text == null) {
            Log.i(TAG, "helper: sub.vtt empty, " + why);
            return send(200, VTT, "WEBVTT\n\n");
        }
        return send(200, VTT, text);
    }
}
