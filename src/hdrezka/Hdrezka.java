package lampax.hdrezka;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import local.lampanative.Plugin;
import org.json.JSONObject;

/**
 * HDrezka, as the app had it built in: the site's own live search names the film's page, the page carries the film's id, its
 * voices (translations) and, for a series, the season's episode tabs; the CDN answer holds the playlist of qualities, base64
 * under junk. Its bot check (Anubis) challenges a browser's user agent only, so the plugin asks with the OkHttp one the site lets
 * past. online_mod.js rezka2, ~4000-6290. An item is a voice, its url the CDN call the voice leads to.
 */
public final class Hdrezka extends Plugin {
    private static final String UA = "okhttp/4.12.0";
    private static final String LANG = "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7";
    private static final String HTML = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";
    private static final String XHR = "application/json, text/javascript, */*; q=0.01";
    private static final List<String> HOSTS = List.of("prx.ukrtelcdn.net", "prx-cogent.ukrtelcdn.net", "prx2-cogent.ukrtelcdn.net", "prx3-cogent.ukrtelcdn.net",
        "prx4-cogent.ukrtelcdn.net", "prx-ams.ukrtelcdn.net", "prx2-ams.ukrtelcdn.net");
    private static final String SIGN_IN = "rezka_signin", SIGN_OUT = "rezka_signout", MIRROR = "rezka_mirror", COOKIES = "rezka_cookies", ANUBIS = "rezka_anubis",
        TITLES = "rezka_titles", BEST = "rezka_best", PREMIUM = "rezka_show_premium", FIX = "rezka_fix_stream", PROXY = "rezka_stream_proxy", PROXY_HOST = "rezka_prx_ukr";
    private static final SecureRandom RANDOM = new SecureRandom();

    // The session a page handed out: the CDN's answers keep it (Anubis' own check reads it too).
    private volatile String session;
    // Every cookie the site set at sign-in ("a=1; b=2", the login hash among them, never the password), kept as the option's text;
    // null: not signed in. jarText: the text it was read from, to notice another one (the user's own, typed in Settings).
    private String jar, jarText;

    // What the plugin keeps after its search while the component is open (rezka2: extract, parts): the page it settled on, its text,
    // and the list left to choose from. body null: nothing playable there. Per card (and the title picked from the list), a few for
    // ten minutes (a failure for seconds): the playlist asks once per episode, the Where screen once more.
    private final Kept<Page> held = new Kept<>();
    // The titles asked, by card and pick: forget() drops what is kept of every one of the card.
    private final Map<String, Title> seen = new LinkedHashMap<>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Title> eldest) {
            return size() > 32;
        }
    };
    // The page ids kept for the session (a bot check or an error page has none, and is asked again).
    // With what the parts choice needs (rezkaIds): a series page, and which part of its franchise it is (999: none shown).
    private final Map<String, Known> pageIds = new ConcurrentHashMap<>();
    private final Set<String> closedIds = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>()); // the site's ids of titles closed in the user's region

    public Hdrezka() {}

    private record Known(Site.Ids ids, boolean series, int part) {}

    // A page of the list to choose from, and whether the site has a next one.
    private record Choices(List<Choice> items, boolean more) {}

    private static final class Page {
        final String link, body, problem;
        final Choices left; // the first page of the choices; null: none
        final String clean; // the search's query, and the page of the full search "Show more" goes on with
        final int next;
        final Map<Integer, Choices> pages = new ConcurrentHashMap<>();
        // Per page link (the page and its merged parts): each voice's own episode tabs (extract.voice_data), asked once per voice
        // while the page is kept; closed in the user's region, its voices give no link.
        final Map<String, Map<String, List<Site.Tab>>> tabs = new ConcurrentHashMap<>();
        final Set<String> closed = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
        // "watch all parts" (mergeParts): the franchise's TV parts with their pages, in the parts' order; each is a season.
        volatile List<Site.Part> parts;

        Page(String link, String body, Choices left, String clean, int next, String problem) {
            this.link = link;
            this.body = body;
            this.left = left;
            this.clean = clean;
            this.next = next;
            this.problem = problem;
        }
    }

    // One answer: its status, its body and its Set-Cookie values.
    private record Got(int code, String body, List<String> cookies) {}

    // The site is the mirror setting's, so the calls' addresses are made when asked.
    private String site() {
        return Site.mirror(option(MIRROR));
    }

    private String cdn() {
        return site() + "/ajax/get_cdn_series/";
    }

    private boolean flag(String key) {
        return !option(key).isEmpty();
    }

    private int accountBest() {
        try {
            return Integer.parseInt(option(BEST));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ---- Settings ----

    @Override
    public List<Option> options() {
        String account = "The HDrezka account its sources play with: the site asks for one. ";
        return List.of(
            new Option(SIGN_IN, "Sign in", account + "OK asks for the login and password.", ACTION, List.of("Login", "*Password")),
            new Option(SIGN_OUT, "Sign out", account + "OK signs out.", ACTION, List.of()),
            new Option(MIRROR, "Mirror for HDrezka", "", SHOWN, List.of()),
            new Option(COOKIES, "Cookie for HDrezka", ""),
            new Option(PREMIUM, "Show Premium voices", "", SWITCH, List.of()),
            new Option(FIX, "Fix video stream for HDrezka", "", SWITCH, List.of()),
            new Option(PROXY, "Proxy video stream (Ukr)", "", SWITCH, List.of()),
            new Option(PROXY_HOST, "Proxy server for HDrezka (Ukr)", "", CHOICE, HOSTS));
    }

    @Override
    public String shown(String key) {
        return key.equals(SIGN_IN) ? signedIn() ? "Signed in" : "Not signed in" : null;
    }

    @Override
    public Done act(String key, Map<String, String> entered) throws Exception {
        if (key.equals(SIGN_OUT)) {
            signOut();
            return new Done("", 0);
        }
        String login = entered.containsKey("Login") ? entered.get("Login").trim() : "";
        String password = entered.containsKey("Password") ? entered.get("Password") : ""; // goes to the site once, kept nowhere
        if (!key.equals(SIGN_IN) || login.isEmpty() || password.isEmpty()) return new Done("", 0);
        String error = signIn(login, password);
        return new Done(error == null ? "Signed in to HDrezka" : error, 0);
    }

    // The account's cookies as the option's text. A PHPSESSID in it is the session, the rest the jar (Settings → Cookie for HDrezka).
    private synchronized String jar() {
        String text = option(COOKIES);
        if (!text.equals(jarText)) {
            List<String> parts = new ArrayList<>();
            for (String part : text.split(";")) {
                String t = part.trim();
                if (t.startsWith("PHPSESSID=") && t.length() > 10) session = t.substring(10);
                else parts.add(t);
            }
            jar = Site.mergeCookies(null, parts);
            if (jar.isEmpty()) jar = null;
            jarText = jar == null ? "" : jar;
            if (!jarText.equals(text)) option(COOKIES, jarText);
        }
        return jar;
    }

    private synchronized void jar(String cookies) {
        jar = cookies == null || cookies.isEmpty() ? null : cookies;
        jarText = jar == null ? "" : jar;
        option(COOKIES, jarText);
    }

    private boolean signedIn() {
        String j = jar();
        return j != null && !j.isEmpty();
    }

    // Signs in (off the UI thread): null when it worked, else what to tell the user. The cookies the answer sets are
    // kept whole (the plugin's rezka2Login), then the site's front page is asked for with them and its own are kept too.
    private String signIn(String login, String password) {
        try {
            Got a = anubisFetch(site() + "/ajax/login/", Site.loginForm(login, password), XHR);
            Site.Login r = Site.login(a.body());
            if (a.code() >= 300 || !r.ok()) return r.message().isEmpty() ? "HDrezka didn't accept it" : r.message();
            String all = Site.mergeCookies(jar(), a.cookies());
            try {
                all = Site.mergeCookies(all, anubisFetch(site() + "/", null, HTML).cookies());
            } catch (IOException e) {
                // the sign-in stands
            }
            if (all.isEmpty()) return "HDrezka sent no session";
            jar(all);
            return null;
        } catch (IOException e) {
            return "HDrezka doesn't answer";
        }
    }

    // Off the UI thread: the site's /logout/ with the cookies, then they are forgotten, the session too, whether
    // or not the site answered.
    private void signOut() {
        try {
            anubisFetch(site() + "/logout/", null, HTML);
        } catch (IOException e) {
            // forgotten all the same
        }
        session = null;
        jar(null);
    }

    // ---- find ----

    // Reload, a picked or forgotten title: the next find searches again.
    @Override
    public void forget(Title title) {
        String card = title.type + "_" + title.tmdb + "_";
        synchronized (seen) {
            List<String> gone = new ArrayList<>();
            for (Map.Entry<String, Title> e : seen.entrySet()) if (e.getKey().startsWith(card)) gone.add(e.getKey());
            for (String k : gone) held.drop(seen.remove(k));
        }
        held.drop(title);
    }

    // The kept title serves every episode and season without a request (the plugin filters the one page it has); only the
    // first find of a card runs the search, and leaves its list to choose from with the page.
    @Override
    public List<Item> find(Title title) throws Exception {
        if (title.page() > 0) {
            Choices c = more(title);
            title.choices(c.items(), c.more());
            return List.of();
        }
        Page h = page(title);
        if (h.left != null) title.choices(h.left.items(), h.left.more());
        Result r = serve(h, title.season, title.episode);
        if (r.rows.isEmpty() && r.problem != null && h.left == null) throw new Problem(r.problem);
        return r.rows;
    }

    private Page page(Title title) {
        synchronized (seen) {
            seen.put(title.type + "_" + title.tmdb + "_" + title.picked(), title);
        }
        Page h = held.get(title);
        if (h != null) return h;
        h = load(title);
        return held.put(title, h, h.body != null || h.left != null);
    }

    // search_more: the full search's page `page` of the list, the next one when the site has it.
    private Choices more(Title title) {
        Page h = page(title);
        int n = title.page();
        Choices have = h.pages.get(n);
        if (have != null) return have;
        boolean asked = n == 1 ? h.left != null && h.left.more() : h.pages.containsKey(n - 1) && h.pages.get(n - 1).more();
        if (!asked) return new Choices(List.of(), false);
        try {
            Got full = call(site() + "/search/?do=search&subaction=search&q=" + Site.enc20(h.clean) + "&page=" + (h.next + n - 1), null, HTML, null);
            if (full.code() >= 300) return new Choices(List.of(), false);
            List<Choice> list = Site.candidates(Site.fullCards(site(), full.body()));
            if (list.isEmpty()) return new Choices(List.of(), false);
            Choices got = new Choices(list, Site.haveNext(full.body()));
            h.pages.put(n, got);
            return got;
        } catch (IOException e) {
            return new Choices(List.of(), false);
        }
    }

    private record Result(List<Item> rows, String problem) {}

    private Result serve(Page h, int season, int episode) {
        String problem = h.problem;
        if (h.body == null) return new Result(new ArrayList<>(), problem);
        List<Site.Part> parts = h.parts;
        if (parts != null && season >= 1) {
            // merged parts are numbered in their order, a part's page has its own season id for its episodes
            if (season > parts.size()) return new Result(new ArrayList<>(), problem);
            Site.Part p = parts.get(season - 1);
            Matcher own = Site.SERIES.matcher(p.body());
            if (!own.find()) return new Result(new ArrayList<>(), problem);
            try {
                return rows(h, p.link(), p.body(), Integer.parseInt(Site.seasonIds(p.body(), own.group(3)).get(0)), episode, problem);
            } catch (NumberFormatException e) {
                return new Result(new ArrayList<>(), problem);
            }
        }
        return rows(h, h.link, h.body, season, episode, problem);
    }

    // mergeParts: an anime's TV parts (each its own page with one season, the page's own ids) are seasons 1..N in the
    // parts' order; a film of the franchise has other ids and stays out. Every part is opened and matched by its ids, one at
    // a time, and one that cannot be read (an error, a bot check) leaves the pages as they are: a season missing in the
    // middle would shift every number after it. null: the title has none.
    private List<Site.Part> mergeParts(String link, String body) {
        List<Site.Part> list = Site.parts(body);
        Site.Ids own = Site.pageIds(body);
        Matcher series = Site.SERIES.matcher(body);
        // shortcut: a list longer than eight (a big franchise of films) is not merged; raise it if a long anime shows up
        if (!series.find() || Site.seasonIds(body, series.group(3)).size() != 1 || list.size() < 2 || list.size() > 8
            || own.imdb().isEmpty() && own.kp().isEmpty()) return null;
        List<Site.Part> keep = new ArrayList<>();
        for (Site.Part p : list) {
            if (p.current()) {
                keep.add(new Site.Part(p.num(), p.title(), link, true, body));
                continue;
            }
            String url = p.link().isEmpty() ? null : Site.page(site(), p.link());
            if (url == null) return null;
            // a page already known to be another title is not opened again
            Known known = pageIds.get(url);
            if (known != null && !Site.sameIds(known.ids(), own.imdb(), own.kp())) continue;
            try {
                Got a = anubisFetch(url, null, HTML);
                if (a.code() >= 300) return null;
                String page = a.body().replaceAll("[\\r\\n]", "");
                Site.Ids ids = Site.pageIds(page);
                // a real page without rating links is another title; anything else (a bot check, an error) stops the merge
                if (ids.imdb().isEmpty() && ids.kp().isEmpty()) {
                    if (page.contains("b-post__partcontent")) continue;
                    return null;
                }
                pageIds.put(url, new Known(ids, page.contains(".initCDNSeriesEvents("), p.num()));
                if (Site.partFits(page, own, ids)) keep.add(new Site.Part(p.num(), p.title(), url, false, page));
            } catch (IOException e) {
                return null;
            }
        }
        return keep.size() >= 2 ? keep : null;
    }

    // The site's search, the page it names: the title-level requests, made once per card (or per title picked from the list).
    private Page load(Title title) {
        try {
            String link;
            Found f = null;
            if (!title.picked().isEmpty()) {
                link = title.picked(); // getPage(data[0].link): the title chosen from the list the search left
            } else {
                f = search(title);
                link = f.link();
            }
            Choices left = f == null || f.left() == null ? null : new Choices(f.left(), f.more());
            String clean = f == null ? "" : f.clean(), problem = f == null ? null : f.problem();
            int next = f == null ? 0 : f.next();
            if (link.isEmpty()) return new Page(link, null, left, clean, next, problem);
            Got up = anubisFetch(link, null, HTML);
            String body = up.body().replaceAll("[\\r\\n]", "");
            if (up.code() >= 300) return new Page(link, null, left, clean, next, null);
            if (!Site.SERIES.matcher(body).find() && !Site.MOVIE.matcher(body).find()) return new Page(link, null, left, clean, next, Site.problem(body));
            Page h = new Page(link, body, left, clean, next, null);
            h.parts = mergeParts(link, body);
            return h;
        } catch (Exception e) {
            return new Page("", null, null, "", 0, null);
        }
    }

    // One row per voice for the asked episode, from the page alone: the CDN call the row leads to is built here (the
    // plugin asks the CDN only in getStream, when a row is played).
    private Result rows(Page h, String link, String body, int season, int episode, String problem) {
        List<Item> rows = new ArrayList<>();
        Matcher series = Site.SERIES.matcher(body);
        boolean isSeries = series.find();
        Matcher movie = Site.MOVIE.matcher(body);
        String filmId;
        if (isSeries) filmId = series.group(1);
        else if (movie.find()) filmId = movie.group(1);
        else return new Result(rows, problem);
        if (Site.blocked(body)) closedIds.add(filmId);
        else closedIds.remove(filmId);
        // A film the app asked no season of: the page's own season and episode stand for the numbers.
        String seasonId = String.valueOf(isSeries && season < 1 ? series.group(3) : season);
        String episodeId = String.valueOf(isSeries && season < 1 ? series.group(4) : episode);
        List<Site.Voice> voices = Site.voices(body, flag(PREMIUM));
        if (voices.isEmpty()) {
            // No voice list: the page's own translation, the one its player starts with.
            String name = Site.value(Site.TRANSLATION, body);
            voices.add(isSeries ? new Site.Voice(series.group(2), name, "", "", "")
                : new Site.Voice(movie.group(2), name, movie.group(3), movie.group(4), movie.group(5)));
        }
        String favs = Site.value(Site.FAVS, body);
        Map<String, List<Site.Tab>> own = isSeries ? voiceTabs(h, link, filmId, favs, voices) : null;
        for (Site.Voice v : voices) {
            String query = "id=" + filmId + "&translator_id=" + v.id();
            if (isSeries) {
                // filter(): a voice is offered where its own tabs have the season's episode, with its own ids
                Site.Tab tab = Site.tab(own.get(v.id()), seasonId, episodeId);
                if (tab == null) continue;
                query += "&season=" + tab.season() + "&episode=" + tab.episode() + "&favs=" + Site.enc20(favs) + "&action=get_stream";
            } else {
                query += "&is_camrip=" + Site.or0(v.camrip()) + "&is_ads=" + Site.or0(v.ads()) + "&is_director=" + Site.or0(v.director())
                    + "&favs=" + Site.enc20(favs) + "&action=get_movie";
            }
            rows.add(new Item(v.name(), Site.range(isSeries, Site.titleBest(option(TITLES), filmId), accountBest(), flag(PREMIUM)), cdn() + "?" + query, Map.of()));
        }
        // The owner's call (2026-12-26), not in the plugin, which lists the voices and says it on the press: a title closed in the
        // user's region is no source. The mark alone doesn't prove it (the plugin tries the link all the same), so one voice is asked.
        if (Site.blocked(body) && !rows.isEmpty()) {
            if (!h.closed.contains(link)) {
                Linked probe = link(rows.get(0).url());
                if (probe.stream() == null && Site.BLOCKED.equals(probe.problem())) h.closed.add(link);
            }
            if (h.closed.contains(link)) return new Result(new ArrayList<>(), Site.BLOCKED);
            return new Result(rows, null);
        }
        return new Result(rows, problem);
    }

    // getEpisodes (online_mod.js ~4790): every voice is asked once, action=get_episodes with its translator id; the answer's
    // "episodes" html (extractEpisodes ~4832) holds that voice's own tabs. A failed voice has none kept (the plugin stores
    // nothing for it) and is asked again by the next find.
    private synchronized Map<String, List<Site.Tab>> voiceTabs(Page h, String link, String filmId, String favs, List<Site.Voice> voices) {
        Map<String, List<Site.Tab>> all = h.tabs.get(link);
        if (all == null) {
            all = new ConcurrentHashMap<>();
            h.tabs.put(link, all);
        }
        for (Site.Voice v : voices) {
            if (all.containsKey(v.id())) continue;
            try {
                Got a = call(cdn() + "?t=" + System.currentTimeMillis(), "id=" + filmId + "&translator_id=" + v.id() + "&favs=" + Site.enc20(favs)
                    + "&action=get_episodes", XHR, null);
                if (a.code() >= 300) continue;
                all.put(v.id(), Site.tabs(new JSONObject(a.body()).optString("episodes")));
            } catch (Exception e) {
                // asked again by the next find
            }
        }
        return all;
    }

    // ---- the link ----

    // What link() made of a row: the stream, or why there is none (null: the site's refusal, or nothing it said).
    private record Linked(Stream stream, String problem) {}

    // The row's url is the CDN call itself, its query the body: the answer's url is the playlist, decoded and read
    // for the best quality.
    @Override
    public Stream open(Item item) throws Exception {
        Linked l = link(item.url());
        if (l.stream() == null && l.problem() != null) throw new Problem(l.problem());
        return l.stream();
    }

    private Linked link(String url) {
        try {
            int at = url.indexOf('?');
            if (at < 0 || !url.startsWith(cdn())) return new Linked(null, null); // the cookies go to the site's own address only
            // The plugin's cache-buster: the answer is asked for afresh each time.
            Got a = paced(url.substring(0, at), url.substring(at + 1));
            if (a.code() >= 300) return new Linked(null, null);
            JSONObject answer = new JSONObject(a.body());
            // The site's refusal: with an account, most likely the session ended (no password is kept to renew it).
            if (!answer.optBoolean("success", true)) return new Linked(null, null);
            String playlist = Site.decode(answer.optString("url"));
            List<String[]> all = Site.entries(playlist, mp4(), http());
            List<String[]> items = Site.dropPremiumStubs(all);
            // proxyStream comes after the stubs went (they are told by the host's own address)
            for (String[] i : items) i[1] = Site.proxyStream(i[1], flag(PROXY), flag(FIX), option(PROXY_HOST));
            String problem = null;
            if (items.isEmpty() && !all.isEmpty()) problem = Site.PREMIUM; // every quality is the placeholder
            Matcher film = Pattern.compile("[?&]id=(\\d+)").matcher(url);
            String filmId = film.find() ? film.group(1) : "";
            if (all.isEmpty() && closedIds.contains(filmId)) problem = Site.BLOCKED; // line 6003
            String picked = Site.best(items); // the row's quality is a range for the list, no ceiling
            List<String> shown = new ArrayList<>();
            for (String[] i : items) shown.add(i[0]);
            int learned = Site.accountBest(shown, all.size());
            if (!items.isEmpty()) {
                List<String> offered = new ArrayList<>();
                for (String[] i : all) offered.add(i[0]);
                if (!filmId.isEmpty()) option(TITLES, Site.saveTitle(option(TITLES), filmId, Site.offered(offered)));
            }
            if (learned > 0 && learned != accountBest()) option(BEST, String.valueOf(learned)); // a title without premium tiers leaves it alone
            List<String[]> byQuality = new ArrayList<>(items);
            Collections.sort(byQuality, (x, y) -> Integer.compare(Site.quality(y[0]), Site.quality(x[0])));
            List<Track> qs = new ArrayList<>();
            for (String[] i : byQuality) qs.add(new Track(i[0], i[1]));
            if (picked == null) return new Linked(null, problem);
            // Nothing is signed: the CDN takes the site as its referrer for every one of the playlist's requests.
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", UA);
            headers.put("Referer", site() + "/");
            return new Linked(new Stream(picked, headers, qs, Site.subtitles(Site.decode(answer.optString("subtitle")), http()), "", "", Site.itemKey(url)), problem);
        } catch (Exception e) {
            return new Linked(null, null);
        }
    }

    // The app's own pacing (the plugin's calls each cross its proxy and never come fast): the site answered 503 to a
    // playlist's calls after ~89 at ~160 ms apiece, so calls start 400 ms apart at the least, and a 503 is retried once
    // after 1.5 s. The first call after a quiet spell is not delayed. Runs under the provider's lock, one item at a time.
    private static final long GAP_MS = 400;
    private static final long RETRY_MS = 1500;
    private static long lastCall; // guarded by Hdrezka.class

    private static void pace() throws InterruptedException {
        long wait;
        synchronized (Hdrezka.class) {
            long now = System.currentTimeMillis();
            long at = Math.max(now, lastCall + GAP_MS);
            lastCall = at;
            wait = at - now;
        }
        if (wait > 0) Thread.sleep(wait);
    }

    private Got paced(String cdn, String query) throws IOException {
        try {
            pace();
            Got a = call(cdn + "?t=" + System.currentTimeMillis(), query, XHR, null);
            if (a.code() == 503) {
                Thread.sleep(RETRY_MS);
                pace();
                a = call(cdn + "?t=" + System.currentTimeMillis(), query, XHR, null);
            }
            return a;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    // ---- the search ----

    // What the search made of the card: the page to open, or (link "") the list the plugin shows to choose from.
    private record Found(String link, List<Choice> left, boolean more, String clean, int next, String problem) {}

    // The plugin's search (rezka2.search, online_mod.js ~4036): the live search by the cleaned title, the cards narrowed
    // by titles and year, a sure one taken, else the candidates' pages checked by the card's ids (byIds), else the full
    // search's titles near the year; with no single page the list (settle): the live cards, the pages that matched the
    // ids, or the full search's first page, "Show more" being the next page of the full search.
    private Found search(Title t) throws IOException {
        // rezka2.search: the Russian title is the query, orig_titles every alternative title + the originals
        String title = t.name();
        int year = year(t.year);
        String clean = Site.cleanTitle(title);
        Got a = call(site() + "/engine/ajax/search.php", "q=" + Site.enc20(clean), XHR, null);
        String problem = Site.problem(a.body()); // what the search's answer said, used only if it named no page
        if (a.code() >= 300) return new Found("", null, false, clean, 0, problem);
        List<Site.Card> items = Site.liveCards(site(), a.body());
        if (items.isEmpty()) return new Found("", null, false, clean, 0, problem);
        Site.Narrowed n = Site.narrow(items, t.originals(), title, year);
        if (n.taken() != null) return new Found(n.taken().link(), null, false, clean, 0, problem);
        String imdb = t.imdb == null ? "" : t.imdb;
        int kpId = t.kinopoisk();
        String kp = kpId > 0 ? String.valueOf(kpId) : "";
        List<Site.Card> held = items;
        boolean more = Site.haveMore(a.body());
        int next = 1;
        List<Site.Card> matches = byIds(n.cards().isEmpty() ? items : n.cards(), imdb, kp, 5);
        if (matches.isEmpty() && more && year > 0 && !(imdb.isEmpty() && kp.isEmpty())) {
            // The live search shows a few matches and the title may be further: the full search's first page, its titles
            // near the year checked by their ids, and without a single match it is the list.
            Got full = call(site() + "/search/?do=search&subaction=search&q=" + Site.enc20(clean) + "&page=1", null, HTML, null);
            if (full.code() < 300) {
                List<Site.Card> page = Site.fullCards(site(), full.body());
                matches = byIds(Site.near(page, year), imdb, kp, 6);
                if (matches.isEmpty() && !page.isEmpty()) {
                    held = page;
                    more = Site.haveNext(full.body());
                    next = 2;
                }
            }
        }
        if (matches.size() == 1) return new Found(matches.get(0).link(), null, false, clean, 0, problem);
        // several series pages with the card's ids are an anime's parts: the oldest is opened, the rest join it as seasons
        Known first = null;
        String firstLink = null;
        for (Site.Card c : matches) {
            Known k = pageIds.get(c.link());
            if (k == null || !k.series()) continue;
            if (first == null || k.part() < first.part()) {
                first = k;
                firstLink = c.link();
            }
        }
        if (matches.size() > 1 && first != null) return new Found(firstLink, null, false, clean, 0, problem);
        // several pages with the card's ids (an anime's parts): only those are offered
        if (matches.size() > 1) {
            held = matches;
            more = false;
        }
        return new Found("", Site.candidates(held), more, clean, next, problem);
    }

    private static int year(String text) {
        try {
            return Integer.parseInt(text.trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static int part(String body) {
        for (Site.Part p : Site.parts(body)) if (p.current()) return p.num();
        return 999;
    }

    // byIds: up to max candidates' pages, one at a time (a page's ids kept for the session); the pages that hold the card's
    // id. Several are an anime's parts: the plugin opens the oldest and merges the rest, the app lists them (settle).
    private List<Site.Card> byIds(List<Site.Card> cards, String imdb, String kp, int max) {
        List<Site.Card> hits = new ArrayList<>();
        if (imdb.isEmpty() && kp.isEmpty()) return hits; // no ids of the card: nothing to check them by
        for (Site.Card c : cards.subList(0, Math.min(max, cards.size()))) {
            Known known = pageIds.get(c.link());
            Site.Ids ids = known == null ? null : known.ids();
            if (ids == null) {
                try {
                    Got p = anubisFetch(c.link(), null, HTML);
                    ids = Site.pageIds(p.body());
                    known = new Known(ids, p.body().contains(".initCDNSeriesEvents("), part(p.body()));
                } catch (IOException e) {
                    continue;
                }
                if (!ids.imdb().isEmpty() || !ids.kp().isEmpty()) pageIds.put(c.link(), known);
            }
            if (Site.sameIds(ids, imdb, kp)) hits.add(c);
        }
        return hits;
    }

    // ---- the network ----

    private static String both(String a, String b) {
        return a == null || a.isEmpty() ? b : b == null || b.isEmpty() ? a : a + "; " + b;
    }

    private String anubis() {
        String s = option(ANUBIS);
        return s.isEmpty() ? null : s;
    }

    // verification: a cookie of Anubis' own, sent ahead of the others (its pass-challenge call).
    private Got call(String url, String form, String accept, String verification) throws IOException {
        Map<String, String> h = new LinkedHashMap<>();
        String site = site();
        h.put("User-Agent", UA);
        h.put("Accept", accept);
        h.put("Accept-Language", LANG);
        h.put("Origin", site);
        h.put("Referer", site + "/");
        if (form != null) h.put("X-Requested-With", "XMLHttpRequest");
        // No session from the site yet: one of the plugin's own kind, kept until the site sets its own.
        String account = jar(); // first: it may bring the session the user typed
        if (session == null) session = Site.sessionId(RANDOM);
        String cookie = Site.own(site, url) ? Site.cookieHeader(session, both(account, anubis())) : null; // the login goes to the site only
        if (cookie != null && verification != null) cookie = verification + "; " + cookie;
        if (cookie != null) h.put("Cookie", cookie);
        byte[] body = null;
        if (form != null) {
            body = form.getBytes(StandardCharsets.UTF_8);
            h.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        }
        Answer a = ask(form != null ? "POST" : "GET", url, h, body, 20000, false);
        List<String> cookies = Site.setCookies(a.headers() == null ? null : a.headers().get("set-cookie"));
        String id = Site.cookieValue(cookies, "PHPSESSID");
        if (id != null) session = id;
        return new Got(a.code(), text(a.body()), cookies);
    }

    private static String text(InputStream in) throws IOException {
        try (InputStream body = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            for (int r; (r = body.read(b)) >= 0; ) {
                out.write(b, 0, r);
                if (out.size() > 16 << 20) throw new IOException("too long"); // shortcut: a page is a few hundred KB; raise it if one is not
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    // anubisFetch: the page, and if it is Anubis' challenge, solved (the nonce for its hash), passed, and the same
    // request made once more with the cookie it handed out. A refusal (HTTP error) is not solved, as in the plugin.
    private Got anubisFetch(String url, String form, String accept) throws IOException {
        Got a = call(url, form, accept, null);
        Site.Challenge ch = a.code() < 300 ? Site.challenge(a.body()) : null;
        if (ch == null) return a;
        try {
            Site.Solved solved = Site.solve(ch);
            String verification = Site.cookieFrom(a.cookies(), "techaro.lol-anubis-cookie-verification");
            Got pass = call(Site.passUrl(url, ch, solved), null, HTML, verification.isEmpty() ? null : verification);
            String auth = Site.cookieFrom(pass.cookies(), "techaro.lol-anubis-auth");
            if (!auth.isEmpty()) option(ANUBIS, Site.storeAnubis(anubis(), auth));
        } catch (IOException e) {
            return a; // the plugin hands over the challenge page when the pass fails
        }
        return call(url, form, accept, null);
    }
}
