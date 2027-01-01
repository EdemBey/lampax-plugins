package lampax.alloha;

import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The player's side of Alloha, which signs every request to its CDN three ways: the Borth header from the fingerprint of the page
 * it serves, a guard token from /sarn + /vorf, and an edge hash that only its websocket sends. All three are reproduced here,
 * without a browser; the app gives the Chromium network stack, the websocket and the local server (Plugin.ask, socket, local).
 * The maps are typed by their interfaces: ConcurrentHashMap.keySet() as Java 8 compiles it isn't on Android 6.
 */
abstract class Player extends Plugin {
    static final String TAG = "LampaNative"; // the app's own log tag
    static final String PARENT = "https://on.kinohub.vip"; // the site kinobox's Alloha links are issued to: any other Referer gets 404
    private static final String LANG = "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7";
    private static final String HTML = "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8";
    private static final String FORM = "application/x-www-form-urlencoded; charset=UTF-8";
    private static final String XHR = "application/json, text/javascript, */*; q=0.01";
    // The player page hides the film's id and its translations in this assignment, and the Borth value in a meta tag.
    private static final Pattern FILE_LIST = Pattern.compile("fileList = JSON\\.parse\\('(\\{.*\\})'\\);");
    private static final Pattern VIEWPORT = Pattern.compile("name=\"viewporti\" content=\"([^\"]+)\"");
    private static final Pattern NUMBER = Pattern.compile("(\\d{3,4})");
    // How long the websocket has to name its edge hash: it arrives in the first message, or it does not come.
    private static final long SOCKET_WAIT = 10;

    // One socket at a time: the edge hash signs every quality of the page, and a second socket is what the CDN
    // blocked the Lampa helper for. An episode is keyed by its own address, answered once however many callers ask
    // at the same moment, and kept while it is used; a refusal keeps the key quiet for a while instead of hammering.
    final ConcurrentMap<String, Info> infos = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, FutureTask<Info>> pending = new ConcurrentHashMap<>();
    final ConcurrentMap<String, Long> failures = new ConcurrentHashMap<>();  // episode key -> quiet until
    final ConcurrentMap<String, Long> blocks = new ConcurrentHashMap<>();    // episode key -> quiet until
    private final ConcurrentMap<String, Info> parked = new ConcurrentHashMap<>(); // blocked with no new session: the viewer's place waits for one
    private final ConcurrentMap<String, Long> refreshes = new ConcurrentHashMap<>(); // episode key -> last refresh
    // What the routes need of an episode: the page its key stands for, the quality last asked for, the directory the
    // player's playlist sits in and the one a refresh moved it to, and a recovery arriving while another runs.
    private final ConcurrentMap<String, String> pages = new ConcurrentHashMap<>();    // episode key -> player page
    private final ConcurrentMap<String, String> want = new ConcurrentHashMap<>();     // episode key -> quality asked
    private final ConcurrentMap<String, String> voice = new ConcurrentHashMap<>();    // episode key -> voice the player switched to
    private final ConcurrentMap<String, String> origins = new ConcurrentHashMap<>();  // episode key -> playlist's dir
    private final ConcurrentMap<String, String> moves = new ConcurrentHashMap<>();    // episode key -> dir after refresh
    private final Given given = new Given();
    private final ConcurrentMap<String, Long> recovered = new ConcurrentHashMap<>();  // episode key -> quiet until
    // Episodes whose last recovery kept the addresses they had: refused all the same, it is the addresses that are too old.
    private final Set<String> resigned = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final ConcurrentMap<String, FutureTask<Boolean>> recoveries = new ConcurrentHashMap<>();
    private final Set<String> hosts = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>()); // the CDN's own hostnames
    private final Object socket = new Object();
    private static final SecureRandom RANDOM = new SecureRandom();
    private final AtomicBoolean ticking = new AtomicBoolean();
    private volatile ScheduledExecutorService ticker;
    private volatile boolean closed; // the plugin is being replaced: no new socket, no new tick
    private static final long TICK = 30;
    private static final int KEPT = 200; // episodes whose page is remembered
    // How long a finished recovery is remembered before the sweep forgets it.
    private static final long RECOVERED_KEPT = TimeUnit.MINUTES.toMillis(5);
    // A resolve costs four requests and Alloha throttles a repeat of the last one, so a refusal waits long, a plain
    // network failure only a moment, and a session the CDN has stopped serving waits out the block.
    private static final long INFO_TTL = TimeUnit.MINUTES.toMillis(30);
    private static final long SESSION_TTL = TimeUnit.MINUTES.toMillis(10);
    private static final long FAIL_ALLOHA = TimeUnit.SECONDS.toMillis(30);
    private static final long FAIL_NETWORK = TimeUnit.SECONDS.toMillis(2);
    private static final long SESSION_BLOCK = TimeUnit.SECONDS.toMillis(60);
    private static final long REFRESH_EVERY = TimeUnit.MINUTES.toMillis(2);
    // After a recovery that worked, the segments that were refused with the same dead token ask no more of it.
    private static final long RECOVER_QUIET = TimeUnit.SECONDS.toMillis(15);
    // How long a caller waits for a resolve another one started: four requests, the slowest of them twenty seconds.
    private static final long RESOLVE_WAIT = 60;
    // What Alloha says when it throttles a repeated /bnsi or will not hand out a session: another resolve that soon
    // can only fail, and every retry digs deeper.
    private static final Pattern REFUSAL = Pattern.compile("no websocket session|guard:|player page:|bnsi HTTP|bnsi: \\d+ without hlsSource");

    // The pages of the last episodes handed out, kept by the app for the plugin (never logged: the query carries the token), so
    // after the process is started again the player's /play.m3u8, /seg and /voiceovers still find the page by key and the
    // ladder signs the episode again, as alloha.mjs's url parameter lets it.
    private static final int PERSISTED = 20;
    private static final int ORDER_MAX = 8000; // what the app keeps of one text (8192)

    synchronized void remember(String key, String src) {
        if (src.equals(pages.put(key, src))) return;
        List<String> order = new ArrayList<>(Arrays.asList(option("order").split("\n")));
        order.remove(key);
        order.remove("");
        order.add(key);
        option("p." + key, src);
        while (order.size() > PERSISTED || order.size() > 1 && String.join("\n", order).length() > ORDER_MAX) option("p." + order.remove(0), "");
        option("order", String.join("\n", order));
    }

    String page(String key) {
        String src = key == null ? null : pages.get(key);
        if (src == null && key != null) {
            src = option("p." + key);
            if (src.isEmpty()) return null;
            pages.put(key, src);
        }
        return src;
    }

    // A request's answer: its status, its body and its headers, looked up by name without case.
    record Got(int code, String body, Map<String, String> headers) {
        String header(String name) {
            String v = headers.get(name.toLowerCase(Locale.ROOT));
            return v == null ? "" : v;
        }
    }

    // One episode: the film's id on its page, the CDN qualities it lists, the websocket session that signs them and
    // the socket that carries its edge hash. The ids die with their socket, so the whole answer goes when a
    // reconnect fails.
    static final class Info {
        final String src;
        final String origin;
        final String id;
        final String kind;
        final ConcurrentMap<String, String> qualities = new ConcurrentHashMap<>(); // "1080" -> master playlist url
        final String pnr;
        final String pnk;
        volatile String guard;
        volatile String edge;
        volatile Socket ws;
        volatile long used;        // when the answer was last handed out, or a segment of it was asked for
        // What the player reports about the episode (alloha.mjs keeps these on its session): the segment route writes pos
        // and bytes, the tick reads them. NaN: no segment has named its second yet.
        final String audio;        // the track's label, for /events
        final ConcurrentMap<String, Sign.Meta> meta = new ConcurrentHashMap<>(); // "1080" -> what its playlists said
        final long playerInitAt = System.currentTimeMillis();
        final String clientSessionId = randomHex();
        volatile String q;         // the quality being played
        volatile String track;     // the audioId of the track being played: the reports' track_id
        volatile Place place = new Place();
        volatile double reportedPos = Double.NaN;
        final AtomicLong bytes = new AtomicLong();
        long bytesReported;        // the tick's alone
        volatile boolean paused;
        volatile boolean viewStarted;
        volatile long lastFlush;
        volatile boolean lost;     // the socket closed on its own: the tick reopens it
        // What the helper's routes read of bnsi (alloha.mjs info.sources, .subtitles, .skips): every track, not only the richest.
        volatile List<Sign.Source> sources = Collections.emptyList();
        volatile List<Sign.Subtitle> subtitles = Collections.emptyList();
        volatile Map<String, Object> skips = Sign.skipsOf("");

        Info(String src, String origin, String id, String kind, String pnr, String pnk, String audio) {
            this.audio = audio;
            this.src = src;
            this.origin = origin;
            this.id = id;
            this.kind = kind;
            this.pnr = pnr;
            this.pnk = pnk;
        }
    }

    // Map.getOrDefault came with Android 7.
    static long until(Map<String, Long> m, String key) {
        Long v = m.get(key);
        return v == null ? 0 : v;
    }

    // The player page's fileList (the plugin's extract.pl), null when the page has none.
    JSONObject fileListOf(String page) throws Exception {
        Map<String, String> h = browser("cross-site", "iframe", "navigate");
        h.put("Accept", HTML);
        h.put("Referer", PARENT + "/");
        Matcher list = FILE_LIST.matcher(get(page, h).body().replace("\n", ""));
        return list.find() ? new JSONObject(list.group(1).replace("\\'", "'")) : null;
    }

    record Page(int code, String fileList) {}

    // playerPage() of alloha.mjs: the player page's fileList as the plugin reads it ({} when the page has none).
    Page playerPage(String src) throws IOException {
        Map<String, String> h = browser("cross-site", "iframe", "navigate");
        h.put("Accept", HTML);
        h.put("Referer", PARENT + "/");
        Got page = get(src, h);
        Matcher list = FILE_LIST.matcher(page.body().replace("\n", ""));
        return new Page(page.code(), list.find() ? list.group(1).replace("\\'", "'") : "{}");
    }

    // The address the player is given for one episode: the quality it holds or the best the episode lists, and the voice it
    // switched to (/voiceovers lists these). alloha.mjs /play.m3u8: the .m3u8 is what tells the player it is HLS. DDD's quality
    // switch reloads the item with the new address and no type, so ExoPlayer guesses it from the path. Null while the local
    // server is not running.
    String hls(String key, String quality, String audio) {
        String at = local("/play.m3u8");
        if (at == null) return null;
        return at + "?k=" + Web.encode(key) + "&q=" + Web.encode(quality == null ? "" : quality)
            + (audio == null || audio.isEmpty() ? "" : "&a=" + Web.encode(audio));
    }

    boolean known(String key) {
        return page(key) != null;
    }

    // /voiceovers of alloha.mjs: the episode's tracks as streams of the local server. The row's own track keeps the plain
    // address open() gave, so the player finds the quality it plays in the list.
    String voiceovers(String key, String audio) throws Exception {
        String src = key == null ? null : page(key);
        if (src == null) throw new IOException("proxy: unknown episode");
        Info info = info(src);
        Sign.Source own = Voices.chosen(info.sources, info.audio);
        Sign.Source now = audio == null || audio.isEmpty() ? own : Voices.chosen(info.sources, audio);
        return Voices.voiceovers(info.sources, now, (s, q) -> hls(key, q, s == own ? "" : s.label()));
    }

    // The audioId the player reports for the track: the asked one, else the default, else the first (its AA()).
    private static String trackOf(Info info, String audio) {
        Sign.Source s = Voices.chosen(info.sources, audio);
        return s == null || s.audioId() == null || s.audioId().isEmpty() ? "1" : s.audioId();
    }

    // The qualities of the voice the player switched to (alloha.mjs sourceFor); without one, the row's own.
    private static Map<String, String> qualitiesOf(Info info, String audio) {
        Sign.Source s = Voices.pick(info.sources, audio);
        return s == null ? info.qualities : s.qualities();
    }

    static int digits(String label) {
        Matcher m = NUMBER.matcher(label);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    // A failed resolve keeps the episode quiet: long for a refusal, a moment for a network failure.
    void cooldown(String key, Exception e) {
        // not an IOException: /sarn or /vorf answered something that isn't its JSON
        boolean refusal = !(e instanceof IOException) || REFUSAL.matcher(String.valueOf(e.getMessage())).find();
        long pause = refusal ? FAIL_ALLOHA : FAIL_NETWORK;
        failures.put(key, System.currentTimeMillis() + pause);
        Log.w(TAG, "alloha: cooldown " + pause / 1000 + "s, " + e.getMessage());
    }

    // What the master and its segments need: the page's own origin and the three signatures, as the player sends them.
    Map<String, String> headersFor(String key) {
        Info info = key == null ? null : infos.get(key);
        if (info != null) info.used = System.currentTimeMillis(); // a segment is use, as sessionFor's touch in alloha.mjs
        return info == null || info.guard == null ? new LinkedHashMap<String, String>() : headersFor(info);
    }

    private static Map<String, String> headersFor(Info info) {
        Map<String, String> h = browser("cross-site", "empty", "cors");
        h.put("Accept", "*/*");
        h.put("Origin", info.origin);
        h.put("Referer", info.origin + "/");
        h.put("Accepts-Controls", info.edge == null ? "" : info.edge);
        h.put("Authorizations", "Bearer " + info.guard);
        return h;
    }

    // The episode, ready to sign: its answer from the cache, and the socket that carries its edge hash while the
    // session lasts. A socket that died is reopened with the ids the answer holds; only when that fails do they go.
    private Info prepared(String src) throws Exception {
        Info info = info(src);
        // A socket idle for SESSION_TTL is closed by the tick, so here a socket is open or it is not.
        if (info.ws != null && info.edge != null) {
            info.used = System.currentTimeMillis();
            return info;
        }
        synchronized (socket) {
            if (info.ws == null || info.edge == null) {
                close(info); // a half-open socket still there would be a second one on this session id
                only(info); // another episode's socket goes: one at a time is what the CDN tolerates
                try {
                    connect(info);
                } catch (Exception e) {
                    // The session id dies with its socket, so a reconnect that failed needs a fresh /bnsi.
                    infos.remove(Sign.episodeKey(src), info);
                    cooldown(Sign.episodeKey(src), e);
                    throw e;
                }
            }
        }
        info.used = System.currentTimeMillis();
        return info;
    }

    // One resolve per episode at a time: whoever asks while another one is asking waits for it instead of spending
    // another /bnsi, which Alloha answers with a 404 once it has served one.
    Info info(String src) throws Exception {
        String key = Sign.episodeKey(src);
        long now = System.currentTimeMillis();
        Info hit = infos.get(key);
        if (hit != null) {
            if (now - hit.used <= INFO_TTL) {
                hit.used = now;
                return hit;
            }
            if (infos.remove(key, hit)) close(hit);
        }
        if (now < until(failures, key)) throw new IOException("resolve cooling down");
        FutureTask<Info> task = new FutureTask<>(() -> {
            Info again = infos.get(key); // a resolve that finished between the check above and this one
            if (again != null) return again;
            try {
                Info made = resolveInfo(src);
                // Visible before pending goes: a caller arriving between the two must find it, not start a /bnsi.
                made.used = System.currentTimeMillis();
                infos.put(key, made);
                failures.remove(key);
                return made;
            } catch (Exception e) {
                cooldown(key, e); // here, so every caller of a resolve gets it, not only open()
                throw e;
            }
        });
        FutureTask<Info> running = pending.putIfAbsent(key, task);
        if (running == null) {
            running = task;
            try {
                task.run();
            } finally {
                pending.remove(key, task);
            }
        }
        Info info;
        try {
            info = running.get(RESOLVE_WAIT, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw cause instanceof Exception ? (Exception) cause : new IOException(cause);
        }
        info.used = System.currentTimeMillis();
        return info;
    }

    // Closes every episode's socket but keep's (null: all of them). The answers stay: their ids reopen a socket.
    private void only(Info keep) {
        for (Info info : infos.values()) {
            if (info != keep) close(info);
        }
    }

    private static void close(Info info) {
        Socket ws = info.ws;
        info.ws = null;
        info.edge = null;
        if (ws != null) ws.close();
    }

    // The plugin is replaced by its update, or removed: its sockets and its tick go with it.
    @Override
    public void close() {
        closed = true;
        ScheduledExecutorService t = ticker;
        if (t != null) t.shutdownNow();
        only(null); // without the lock: a connect in flight may hold it for its ten seconds, and ends by itself (connect())
        infos.clear();
    }

    // The episode's playlist for the player: the asked quality (or the best it lists), the master and then its first
    // variant, and every URI made absolute: the local server knows no other address to resolve them against.
    byte[] playlist(String key, String quality, String audio) throws Exception {
        try {
            return listed(key, quality, audio);
        } catch (Refused e) { // the episode's answer was kept over a long pause, and its addresses died meanwhile
            recover(key, false, true);
            return listed(key, quality, audio);
        }
    }

    /** The CDN refused an address that was signed anew. */
    private static final class Refused extends IOException {
        private static final long serialVersionUID = 1;

        Refused(String why) {
            super(why);
        }
    }

    private static IOException failed(String what, Got a) {
        String why = what + " HTTP " + a.code() + " " + a.header("x-vd");
        return refused(a.code()) && !blocked(a.header("x-vd")) ? new Refused(why) : new IOException(why);
    }

    static boolean refused(int code) {
        return code == 401 || code == 403 || code == 410;
    }

    private byte[] listed(String key, String quality, String audio) throws Exception {
        String src = key == null ? null : page(key);
        if (src == null) throw new IOException("proxy: unknown episode");
        Info info = info(src);
        voice.put(key, audio == null ? "" : audio);
        Map<String, String> qualities = qualitiesOf(info, audio);
        String label = qualities.containsKey(quality) ? quality : best(qualities);
        if (label == null) throw new IOException("bnsi: 404 without hlsSource");
        want.put(key, label);
        // The player's AA(quality, audioId) on readyhls and audiochange: a new quality or track is a new playback_start,
        // and the edge hash its config_update brings is the one the CDN takes for that track's segments. The socket is
        // opened (or reopened) with both already set, so its first report names them.
        String track = trackOf(info, audio);
        if (!label.equals(info.q) || !track.equals(info.track)) {
            info.q = label;
            info.track = track;
            synchronized (socket) {
                close(info);
            }
        }
        info = prepared(src);
        parked.remove(key); // opened anew: it reports from where the player starts now
        String url = qualities.get(label);
        String masterUrl = url;
        Got a = signed(key, url);
        if (a.code() != 200) throw failed("master", a);
        String text = a.body().replace("\r\n", "\n");
        String master = text;
        if (text.contains("#EXT-X-STREAM-INF")) { // the quality is a master: the player is given its first variant
            url = resolve(url, first(text));
            a = signed(key, url);
            if (a.code() != 200) throw failed("variant", a);
            text = a.body(); // no replace(): its CRs are trimmed line by line, and a film's variant is megabytes
        }
        if (!text.startsWith("#EXTM3U")) throw new IOException("proxy: not a playlist, " + a.header("content-type"));
        origins.put(key, dir(url));
        given.put(dir(url), label, audio);
        moves.remove(key); // the playlist the player is given sits where the player will ask for its segments
        info.meta.put(label, Sign.meta(masterUrl, master, text)); // what /events reports of the stream
        String base = url;
        String seg = local("/seg");
        if (seg == null) throw new IOException("proxy: not running");
        // the segments' path alone: the player asks them at the address it asked the playlist at
        return Hls.bytes(text, key, seg.substring(seg.indexOf('/', seg.indexOf("://") + 3)), s -> s.startsWith("#") ? tags(s, base) : uri(s, base));
    }

    // A refused signature (401/403/410, or the CDN saying so with x-vd): the ladder runs once, then the answer stands.
    private Got signed(String key, String url) throws Exception {
        Got a = get(url, headersFor(key));
        if (refused(a.code()) || blocked(a.header("x-vd"))) {
            Log.w(TAG, "alloha: cdn " + a.code() + " " + a.header("x-vd") + ", recovering");
            recover(key, blocked(a.header("x-vd")), false);
            a = get(relocate(key, url), headersFor(key));
        }
        return a;
    }

    /**
     * A refused segment of another voice or quality than the session is opened for: the player plays that one, so the session goes
     * over to it. Two playlists asked at once (a voice picked in the player) left the session with the one asked last while the
     * player played the first, and every segment was refused (stream_token_invalid, the box, 2026-12-28). False: it is the
     * session's own, so something else is wrong.
     */
    boolean follow(String key, String url) {
        Given.Playlist of = given.of(dir(url));
        if (of == null || key == null) return false;
        synchronized (socket) { // as the ladder connects: the segments refused beside it wait, and find the session theirs
            Info info = infos.get(key);
            if (info == null) { // forgotten over a pause: the ladder resolves it with the voice being played, not the one asked last
                want.put(key, of.label());
                voice.put(key, of.audio());
                return false;
            }
            String track = trackOf(info, of.audio());
            if (of.label().equals(info.q) && track.equals(info.track)) return false;
            want.put(key, of.label());
            voice.put(key, of.audio());
            if (!dir(url).equals(origins.put(key, dir(url)))) moves.remove(key);
            info.q = of.label();
            info.track = track;
            Log.i(TAG, "alloha: the session goes over to the voice being played");
            close(info);
            only(info);
            try {
                connect(info);
            } catch (Exception e) {
                recovered.remove(key); // the ladder goes on, with this voice
                return false;
            }
            resigned.add(key);
            recovered.put(key, System.currentTimeMillis() + RECOVER_QUIET); // those that waited only ask again
        }
        return true;
    }

    /**
     * The recovery ladder: new guard, reopened socket, and only then the page resolved again (a refused signature is
     * usually a socket that died, and a /bnsi costs Alloha a throttle). One task per episode however many segments ask
     * at once, and a quarter of a minute of quiet after it worked. again: refused after a recovery too, so one that only signed
     * the old addresses anew (after a long pause they are dead themselves: token_decrypt) is followed by the page's.
     */
    void recover(String key, boolean blocked, boolean again) throws Exception {
        if (key == null || System.currentTimeMillis() < until(recovered, key) && !(again && resigned.contains(key))) return;
        if (blocked && System.currentTimeMillis() < until(blocks, key)) throw new IOException("the block isn't over"); // a segment asked before it
        FutureTask<Boolean> task = new FutureTask<>(() -> {
            try {
                ladder(key, blocked, again);
            } catch (Exception e) {
                if (blocked) { // a blocked client that cannot get a fresh session is left alone for a while
                    Info dead = infos.remove(key);
                    if (dead != null) close(dead);
                    blocks.put(key, System.currentTimeMillis() + SESSION_BLOCK);
                    Log.w(TAG, "alloha: the cdn blocked the session, quiet for " + SESSION_BLOCK / 1000 + "s");
                }
                throw e;
            }
            return true;
        });
        FutureTask<Boolean> running = recoveries.putIfAbsent(key, task);
        if (running == null) {
            running = task;
            try {
                task.run();
            } finally {
                recoveries.remove(key, task);
            }
        }
        try {
            running.get(RESOLVE_WAIT, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw cause instanceof Exception ? (Exception) cause : new IOException(cause);
        }
    }

    // How long one segment waits out a block; the player waits two minutes for an answer, and asks some five times.
    private static final long HOLD = TimeUnit.SECONDS.toMillis(45);

    /**
     * A segment of an episode the CDN blocked, with no new session to be had then: it waits until the block's quiet minute is
     * over and one more session is asked for. Refused at once, the player used up its tries in twenty seconds and gave up.
     */
    void revive(String key) throws Exception {
        long end = System.currentTimeMillis() + HOLD;
        while (key != null && !closed && parked.containsKey(key) && !infos.containsKey(key)) {
            long now = System.currentTimeMillis();
            for (Info x : infos.values()) if (x.ws != null) throw new IOException("another episode plays"); // its socket would go
            if (now >= until(blocks, key)) {
                refreshes.remove(key); // the quiet minute was the wait
                recover(key, true, false);
                return;
            }
            if (now >= end) throw new IOException("the block isn't over");
            Thread.sleep(500);
        }
    }

    // blocked: the CDN said session_blocked or client_blocked, so the cheap step is skipped, it would be refused again; so it
    // was if it is asked again.
    private void ladder(String key, boolean blocked, boolean again) throws Exception {
        Info info = infos.get(key);
        if (!blocked && !again && info != null && info.guard != null) {
            try {
                info.guard = signGuard(info.src, info.origin, info.id);
                synchronized (socket) { // as prepared(): two sockets on one session id is what gets it blocked
                    close(info);
                    only(info);
                    connect(info);
                }
                resigned.add(key);
                recovered.put(key, System.currentTimeMillis() + RECOVER_QUIET);
                Log.i(TAG, "alloha: signed again with the ids it had");
                return;
            } catch (Exception e) {
                // The session id dies with its socket: only a fresh /bnsi can sign again.
                Log.w(TAG, "alloha: the old ids are stale, " + e.getMessage());
            }
        }
        if (blocked && info != null) parked.put(key, info); // before it goes: the segments that come meanwhile wait (revive)
        long now = System.currentTimeMillis();
        Long at = refreshes.get(key);
        if (at != null && now - at < REFRESH_EVERY) throw new IOException("refreshed " + (now - at) / 1000 + "s ago");
        refreshes.put(key, now);
        if (info != null) {
            infos.remove(key, info);
            close(info);
            recovered.remove(key); // that quiet was for the session gone now
        }
        String src = page(key);
        if (src == null) throw new IOException("proxy: unknown episode");
        Info next = null;
        Map<String, String> qualities;
        String label;
        try {
            next = info(src);
            String wanted = want.get(key);
            qualities = qualitiesOf(next, voice.get(key)); // the voice the player holds, not the row's
            label = wanted != null && qualities.containsKey(wanted) ? wanted : best(qualities);
            next.q = label;
            next.track = trackOf(next, voice.get(key)); // set before the socket opens, as in playlist()
            Info was = parked.get(key);
            if (was != null) { // refreshEpisode in alloha.mjs: the position and bytes carry over; before the socket's first report, which names them
                next.place = was.place;
                next.reportedPos = was.reportedPos;
                next.bytes.set(was.bytes.get());
            }
            next = prepared(src); // also opens the socket: without its edge hash the master gets a 401
        } catch (Exception e) {
            // nothing was refreshed (no network yet after sleep): the cooldown or the block says when to ask again
            if (blocked || next == null) refreshes.remove(key);
            throw e;
        }
        parked.remove(key);
        String url = label == null ? null : qualities.get(label);
        if (url != null) {
            try {
                Got a = get(url, headersFor(key));
                if (a.code() == 200) {
                    if (a.body().contains("#EXT-X-STREAM-INF")) url = resolve(url, first(a.body()));
                    moves.put(key, dir(url)); // the player holds a playlist of the old path: its segments move here
                    Sign.trust(hosts, url); // refreshEpisode in alloha.mjs trusts the new path's host
                }
            } catch (IOException e) {
                Log.w(TAG, "alloha: the new path is unknown, " + e.getMessage());
                if (!blocked) { // no recovery without it: the next segment asks again
                    refreshes.remove(key);
                    throw e;
                }
            }
        }
        resigned.remove(key);
        recovered.put(key, now + RECOVER_QUIET);
        Log.i(TAG, "alloha: episode resolved again");
    }

    // ---- what the episode's routes ask (alloha.mjs) ----------------------------------------------------------------------

    // The episode's key; its page is remembered, as the recovery needs it by key alone.
    String key(String src) {
        String key = Sign.episodeKey(src);
        remember(key, src);
        return key;
    }

    // iframeInfo() of alloha.mjs: the resolved episode (no socket yet), refused while the CDN has the key blocked.
    Info iframeInfo(String src) throws Exception {
        String key = key(src);
        if (!infos.containsKey(key) && System.currentTimeMillis() < until(blocks, key)) {
            throw new IOException("cdn session blocked");
        }
        return info(src);
    }

    // The subtitle file as the player loads it: a plain GET with the page's origin and address, no session headers.
    // Null when the CDN does not answer 2xx (the route says what it was in its log).
    static String subtitle(Info info, String url) throws IOException {
        Map<String, String> h = browser("cross-site", "empty", "cors");
        h.put("Accept", "*/*");
        h.put("Origin", info.origin);
        h.put("Referer", info.src);
        Got a = get(url, h);
        return a.code() >= 200 && a.code() < 300 ? a.body() : null;
    }

    // A refused segment's episode may be forgotten (sweep: half an hour's pause), and the directory the player's playlist sits in
    // with it: the segment names it, or the new path would have nothing to replace.
    void held(String key, String url) {
        origins.putIfAbsent(key, dir(url));
    }

    // A segment of the playlist the player was given: after a refresh the same file sits under a new signed path.
    String relocate(String key, String url) {
        String from = key == null ? null : origins.get(key);
        String to = key == null ? null : moves.get(key);
        if (from == null || to == null || from.equals(to) || url == null || !url.startsWith(from)) return url;
        return to + url.substring(from.length());
    }

    // A segment's address: https, no port, and a host the playlists have named already (this port is no open proxy).
    boolean cdn(String url) {
        if (url == null) return false;
        return Sign.cdn(hosts, url);
    }

    private static final Pattern URI_ATTRIBUTE = Pattern.compile("URI=\"([^\"]*)\"");

    // A playlist's URI as an absolute address, its host remembered as one of the CDN's.
    private String uri(String s, String base) {
        if (s.startsWith("https://")) {
            Sign.trust(hosts, s);
            return s;
        }
        String abs = resolve(base, s);
        Sign.trust(hosts, abs);
        return abs;
    }

    private String tags(String line, String base) {
        Matcher m = URI_ATTRIBUTE.matcher(line);
        StringBuffer b = new StringBuffer(line.length() + 64); // appendReplacement takes a StringBuilder only from API 34
        while (m.find()) {
            m.appendReplacement(b, Matcher.quoteReplacement("URI=\"" + uri(m.group(1), base) + "\""));
        }
        m.appendTail(b);
        return b.toString();
    }

    private static String resolve(String base, String ref) {
        try {
            return URI.create(base).resolve(ref).toString();
        } catch (IllegalArgumentException e) {
            return ref;
        }
    }

    // The first line that is neither a tag nor blank: a master playlist's first variant.
    private static String first(String text) {
        for (String line : text.split("\n")) {
            String s = line.trim();
            if (!s.isEmpty() && !s.startsWith("#")) return s;
        }
        return "";
    }

    // The directory a playlist sits in: what a refresh rewrites in front of a segment's file name.
    private static String dir(String url) {
        int at = url.lastIndexOf('/');
        return at < 0 ? url : url.substring(0, at + 1);
    }

    // session_blocked and client_blocked: the CDN has stopped serving this client, and a retry digs deeper.
    static boolean blocked(String vd) {
        return "session_blocked".equals(vd) || "client_blocked".equals(vd);
    }

    // The player page, its signed qualities and the id of the websocket session: four requests, and Alloha throttles
    // repeats of them, so an answer is kept and asked for once per episode.
    private Info resolveInfo(String src) throws Exception {
        String origin = Sign.originOf(src);
        Map<String, String> pageHeaders = browser("cross-site", "iframe", "navigate");
        pageHeaders.put("Accept", HTML);
        pageHeaders.put("Referer", PARENT + "/");
        Got page = get(src, pageHeaders);
        String body = page.body().replace("\n", "");
        Matcher list = FILE_LIST.matcher(body);
        Matcher viewport = VIEWPORT.matcher(body);
        if (!list.find() || !viewport.find()) throw new IOException("player page: " + page.code());
        JSONObject fileList;
        try {
            fileList = new JSONObject(list.group(1).replace("\\'", "'"));
        } catch (Exception e) {
            throw new IOException("player page: unreadable fileList");
        }
        // The page turns the asked translation into active.id; id_file is the film's own id, whose answer would be the
        // default track instead of the row's voice.
        JSONObject active = fileList.optJSONObject("active");
        String id = active == null ? "" : active.optString("id");
        if (id.isEmpty() || id.equals("0")) id = active == null ? "" : active.optString("id_file");
        if (id.isEmpty()) throw new IOException("player page: no id");
        String kind = "trailer".equals(fileList.optString("type")) ? "trailers" : "movies";
        markUhd(fileList, src);
        Map<String, String> bnsiHeaders = browser("same-origin", "empty", "cors");
        bnsiHeaders.put("Content-Type", FORM);
        bnsiHeaders.put("X-Requested-With", "XMLHttpRequest");
        bnsiHeaders.put("Accept", XHR);
        bnsiHeaders.put("Referer", src);
        bnsiHeaders.put("Origin", origin);
        bnsiHeaders.put("Borth", Sign.borthFor(viewport.group(1)));
        byte[] form = ("token=" + Web.encode(Sign.param(src, "token")) + "&av1=true&autoplay=0&audio=&subtitle=")
            .getBytes(StandardCharsets.UTF_8);
        Got answer = post(origin + "/bnsi/" + kind + "/" + id, bnsiHeaders, form);
        JSONObject bnsi;
        try {
            bnsi = new JSONObject(answer.body());
        } catch (Exception e) {
            throw new IOException("bnsi HTTP " + answer.code());
        }
        // alloha.mjs: the track bnsi marks default (else the first) is the row's voice; the page already turned the asked
        // translation into active.id, and every track of the file is listed beside it.
        JSONArray sources = bnsi.optJSONArray("hlsSource");
        List<Sign.Source> listed = Api.sources(sources);
        Sign.Source own = Voices.chosen(listed, null);
        if (own == null) throw new IOException("bnsi: " + answer.code() + " without hlsSource");
        String audio = own.label();
        String pnr = bnsi.optString("pnr");
        String pnk = bnsi.optString("pnk");
        // Without its websocket session Alloha hands out links the CDN will not decrypt.
        if (pnr.isEmpty() || pnk.isEmpty()) throw new IOException("bnsi: no websocket session");
        Info info = new Info(src, origin, id, kind, pnr, pnk, audio);
        info.qualities.putAll(own.qualities());
        info.sources = listed;
        info.subtitles = Api.subtitles(bnsi.optJSONArray("tracks"));
        Object skipTime = bnsi.opt("skipTime"); // String(bnsi.skipTime || '')
        boolean none = skipTime == null || skipTime == JSONObject.NULL || Boolean.FALSE.equals(skipTime)
            || "".equals(skipTime) || Integer.valueOf(0).equals(skipTime);
        info.skips = Sign.skipsOf(none ? "" : String.valueOf(skipTime));
        info.guard = signGuard(src, origin, id);
        info.q = chosen(info.qualities); // playlist() names the quality really played; the socket opens before it
        return info;
    }

    // The player page's fileList.all is the plugin's extract.pl.all: serial all[season][episode][voice id], film
    // all[type][voice name][quality], each a media with id_translation and the uhd mark. The marks of every episode and voice
    // are kept by episodeKey, so a playlist's other episodes know theirs before they resolve.
    // shortcut: kept for the plugin's life, a few hundred booleans per title; drop with the title if it ever grows.
    private final ConcurrentMap<String, Boolean> uhds = new ConcurrentHashMap<>();

    void markUhd(JSONObject fileList, String src) {
        for (Map.Entry<String, Boolean> m : Api.uhdMarks(fileList, src).entrySet()) {
            if (m.getValue()) uhds.put(m.getKey(), true);
            else uhds.putIfAbsent(m.getKey(), false);
        }
    }

    // The plugin's gate (getStream, allohaBest): 1440 and 2160 only where Alloha marks the voice or episode uhd.
    boolean uhd(String src) {
        return Boolean.TRUE.equals(uhds.get(Sign.episodeKey(src)));
    }

    // The guard token: /sarn hands out a nonce and a challenge, /vorf takes a proof of them with the fingerprint.
    private static String signGuard(String src, String origin, String id) throws Exception {
        Map<String, String> h = browser("same-origin", "empty", "cors");
        h.put("Accept", "*/*");
        h.put("Referer", src);
        h.put("acceptis", Sign.YB + "." + id);
        Got sarn = get(origin + "/sarn", h);
        JSONObject s = new JSONObject(sarn.body());
        String proof = hex(MessageDigest.getInstance("SHA-256")
            .digest((s.optString("nonce") + "|" + Sign.YB + "|" + s.optString("uap") + "|" + origin + "|" + origin)
                .getBytes(StandardCharsets.UTF_8)));
        JSONObject request = new JSONObject();
        request.put("challenge", s.opt("challenge"));
        request.put("proof", proof);
        request.put("parentOrigin", origin);
        request.put("referrer", PARENT + "/");
        Map<String, String> v = browser("same-origin", "empty", "cors");
        v.put("Accept", "*/*");
        v.put("Referer", src);
        v.put("Origin", origin);
        v.put("Content-Type", "application/json");
        v.put("accepts-block", Sign.YB);
        Got vorf = post(origin + "/vorf", v, request.toString().getBytes(StandardCharsets.UTF_8));
        String token = new JSONObject(vorf.body()).optString("token");
        if (token.isEmpty()) throw new IOException("guard: refused " + vorf.code());
        return token;
    }

    // The player's own socket: the first message names the edge hash that signs every request to the CDN.
    private void connect(Info s) throws Exception {
        if (closed) throw new IOException("proxy: stopped");
        Log.i(TAG, "alloha: ws " + s.pnr.replaceAll("\\?.*", ""));
        s.lost = false;
        CountDownLatch ready = new CountDownLatch(1);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Origin", s.origin);
        h.put("User-Agent", "Mozilla/5.0"); // its place among the headers: the app says its browser's here, as the http requests do
        h.put("Accept-Language", LANG);
        h.put("Cache-Control", "no-cache");
        h.put("Pragma", "no-cache");
        Socket ws = socket(s.pnr + "?sid=" + Web.encode(s.pnk) + "&v=2.1&t=" + System.currentTimeMillis(), h, new Heard() {
            @Override
            public void opened(Socket socket) {
                Log.i(TAG, "alloha: ws open");
                report(s, socket, "playback_start", s.place.at); // a lost report is no loss: the socket still carries the edge hash
            }

            @Override
            public void text(Socket socket, String text) {
                try {
                    JSONObject message = new JSONObject(text);
                    String type = message.optString("type");
                    Log.i(TAG, "alloha: ws< " + type);
                    String edge = message.optString("edge_hash");
                    if (!edge.isEmpty()) {
                        s.edge = edge; // credentials: never logged
                        boolean first = ready.getCount() > 0;
                        ready.countDown();
                        if (first && !s.paused) report(s, socket, "resumed", s.place.at);
                    }
                } catch (Exception e) {
                    // not json: a report's echo, nothing to sign with
                }
            }

            @Override
            public void closed(Socket socket, int code) {
                Log.i(TAG, "alloha: ws closed " + code);
                if (s.ws == socket) {
                    s.ws = null;
                    s.lost = true;
                }
                ready.countDown();
            }

            @Override
            public void failed(Socket socket, String why) {
                Log.w(TAG, "alloha: ws failed " + why);
                if (s.ws == socket) {
                    s.ws = null;
                    s.lost = true;
                }
                ready.countDown();
            }
        });
        if (ws == null) throw new IOException("proxy: no websocket");
        s.ws = ws;
        if (!ready.await(SOCKET_WAIT, TimeUnit.SECONDS) || s.edge == null || closed) {
            ws.cancel();
            s.ws = null;
            throw new IOException(closed ? "proxy: stopped" : "edge hash timeout");
        }
        ticking();
    }

    // report() in alloha.mjs: false when the socket is not open or the report did not go out.
    private static boolean report(Info s, Socket ws, String type, double pos) {
        if (ws == null) return false;
        try {
            boolean sent = ws.send(Sign.report(type, pos, s.q, s.track, System.currentTimeMillis()));
            if (sent) Log.i(TAG, "alloha: ws> " + type + " " + (Double.isNaN(pos) ? 0 : (long) pos) + " " + s.q);
            return sent;
        } catch (Exception e) {
            return false;
        }
    }

    // What the segment route saw of a segment the CDN served (the /s handler of alloha.mjs): the second it starts at, and
    // the bytes it brings, when it is the viewer's (Place). Only an episode whose socket is open has a session to report.
    void seen(String key, String n, String t, String length) {
        Info live = key == null ? null : infos.get(key);
        if (live == null || live.ws == null || live.edge == null) return;
        if (t == null || n == null) return; // an init map or a key
        try {
            if (!live.place.served(Integer.parseInt(n), Double.parseDouble(t))) return; // not the viewer's: neither his place nor his bytes
        } catch (NumberFormatException e) {
            return;
        }
        try {
            live.bytes.addAndGet(Math.max(0, Long.parseLong(length == null ? "0" : length.trim())));
        } catch (NumberFormatException e) {
            // no length (chunked): nothing to add
        }
    }

    // One thread, started with a socket; it stops when no episode is left and the next connect starts it again.
    private void ticking() {
        if (closed || !ticking.compareAndSet(false, true)) return;
        ScheduledExecutorService made = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "alloha-tick");
            t.setDaemon(true);
            return t;
        });
        ticker = made;
        made.scheduleWithFixedDelay(() -> {
            try {
                tick();
            } catch (Throwable e) { // an Error would end the schedule silently: the reports would stop for good
                Log.w(TAG, "alloha: tick failed, " + e);
            }
            if (infos.isEmpty()) {
                made.shutdown();
                ticking.set(false);
                if (!infos.isEmpty()) ticking(); // an episode came in between
            }
        }, TICK, TICK, TimeUnit.SECONDS);
        if (closed) made.shutdownNow(); // close() came between the check and the start
    }

    // The 30 s interval of alloha.mjs: forget what expired, then every episode reports, is closed idle, or reconnects.
    private void tick() {
        long now = System.currentTimeMillis();
        try {
            sweep(now);
        } catch (RuntimeException e) {
            Log.w(TAG, "alloha: sweep failed, " + e.getMessage());
        }
        for (Info info : infos.values()) {
            try {
                playback(info);
                if (now - info.used > SESSION_TTL) { // idle: nobody played it for ten minutes
                    if (info.ws != null) {
                        synchronized (socket) {
                            close(info);
                        }
                    }
                } else if (info.lost) {
                    reconnect(info);
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "alloha: tick failed, " + e.getMessage());
            }
        }
    }

    /** Whether a kept moment has passed. */
    private interface Old {
        boolean is(long value);
    }

    // Collection.removeIf came with Android 7.
    private static void drop(Map<String, Long> m, Old old) {
        for (Iterator<Long> it = m.values().iterator(); it.hasNext(); ) if (old.is(it.next())) it.remove();
    }

    void sweep(long now) {
        for (Map.Entry<String, Info> e : infos.entrySet()) {
            if (now - e.getValue().used > INFO_TTL && infos.remove(e.getKey(), e.getValue())) {
                synchronized (socket) {
                    close(e.getValue());
                }
            }
        }
        for (Iterator<Info> it = parked.values().iterator(); it.hasNext(); ) if (now - it.next().used > INFO_TTL) it.remove();
        drop(failures, until -> now >= until);
        drop(blocks, until -> now >= until);
        drop(recovered, until -> now - (until - RECOVER_QUIET) > RECOVERED_KEPT);
        drop(refreshes, at -> now - at > REFRESH_EVERY);
        resigned.retainAll(infos.keySet());
        // What belongs to an episode goes with it, never while it resolves, recovers or refreshes. The pages and the asked
        // qualities stay: after a long pause the routes find the page by key to resolve the episode again; they are only capped.
        Sign.cap(pages, KEPT);
        Sign.cap(want, KEPT);
        Sign.cap(voice, KEPT);
        for (Map<String, String> m : Arrays.asList(origins, moves)) {
            for (Iterator<String> it = m.keySet().iterator(); it.hasNext(); ) {
                String k = it.next();
                if (!infos.containsKey(k) && !pending.containsKey(k) && !recoveries.containsKey(k) && !refreshes.containsKey(k)
                    && !parked.containsKey(k)) it.remove();
            }
        }
    }

    // Like the player: playing only while the position moves, one paused when it stops, and resumed before the next
    // playing. The decision is Sign.tick; this carries it out.
    private void playback(Info s) {
        double pos = s.place.at;
        Sign.Tick t = Sign.tick(pos, s.reportedPos, s.paused, type -> report(s, s.ws, type, pos));
        s.paused = t.paused();
        s.reportedPos = t.reportedPos();
        if (t.flush()) {
            postEvents(s, t.played());
        }
    }

    // postEvents() in alloha.mjs: the analytics batch the player posts every 30 s. A failure is only logged.
    private static void postEvents(Info s, double played) {
        try {
            long now = System.currentTimeMillis();
            String q = s.q;
            Sign.Meta m = q == null ? null : s.meta.get(q);
            if (m == null) m = Sign.Meta.NONE;
            long bytes = s.bytes.get();
            boolean first = !s.viewStarted;
            s.viewStarted = true;
            String json = Sign.events(Sign.param(s.src, "token"), Web.encode(PARENT + "/"), s.audio, q, m,
                s.place.at, played, bytes, bytes - s.bytesReported, s.playerInitAt, s.lastFlush, s.clientSessionId,
                randomHex(), first, now);
            s.bytesReported = bytes;
            s.lastFlush = now;
            Map<String, String> h = browser("same-origin", "empty", "cors");
            h.put("Accept", "*/*");
            h.put("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
            h.put("Referer", s.src);
            h.put("Origin", s.origin);
            String form = "token=" + Web.enc(Sign.param(s.src, "token"))
                + "&payload=" + Web.enc(json);
            Got a = post(s.origin + "/events", h, form.getBytes(StandardCharsets.UTF_8));
            Log.i(TAG, "alloha: events " + a.code());
        } catch (Exception e) {
            Log.w(TAG, "alloha: events failed, " + e.getMessage()); // the token is in the body, not here
        }
    }

    // The socket closed on its own: two tries two seconds apart, and then the session id is spent with the episode.
    private void reconnect(Info info) {
        for (int attempt = 0; ; attempt++) {
            try {
                synchronized (socket) {
                    if (info.ws != null || infos.get(Sign.episodeKey(info.src)) != info) return; // reopened, or gone
                    only(info);
                    connect(info);
                }
                return;
            } catch (Exception e) {
                if (attempt == 1) {
                    Log.w(TAG, "alloha: socket lost for good, " + e.getMessage());
                    infos.remove(Sign.episodeKey(info.src), info);
                    synchronized (socket) {
                        close(info);
                    }
                    return;
                }
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private static String randomHex() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        return hex(b);
    }

    // The quality to play: getDefaultQuality's walk from Settings → Player → Default video quality (Alloha unset: 2160, 720
    // on Android 6 to 8), which the app knows; the best listed when no label is on its ladder; null when none is listed.
    String chosen(Map<String, String> qualities) {
        String q = quality(new ArrayList<>(qualities.keySet()));
        return q != null ? q : best(qualities);
    }

    // The best quality the episode lists, null when it lists none.
    private static String best(Map<String, String> qualities) {
        String label = null;
        int top = 0;
        for (Map.Entry<String, String> e : qualities.entrySet()) {
            int n = digits(e.getKey());
            if (n > top) {
                top = n;
                label = e.getKey();
            }
        }
        return label;
    }

    // What Chrome sends out of the player's iframe after its three client hints; the app puts those first (they name its
    // browser's version), adds the user agent and puts the lot in Chrome's order.
    static Map<String, String> browser(String site, String dest, String mode) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Accept-Language", LANG);
        h.put("Sec-Fetch-Site", site);
        h.put("Sec-Fetch-Mode", mode);
        h.put("Sec-Fetch-Dest", dest);
        if ("navigate".equals(mode)) {
            h.put("Upgrade-Insecure-Requests", "1");
            h.put("Sec-Fetch-User", "?1");
            h.put("Priority", "u=0, i");
        } else {
            h.put("Priority", "u=1, i");
        }
        return h;
    }

    static Got get(String url, Map<String, String> headers) throws IOException {
        return fetch(url, "GET", headers, null, TIMEOUT);
    }

    private static Got post(String url, Map<String, String> headers, byte[] body) throws IOException {
        return fetch(url, "POST", headers, body, TIMEOUT);
    }

    static final int TIMEOUT = 20000;

    static Got fetch(String url, String method, Map<String, String> headers, byte[] body, int timeout) throws IOException {
        Answer a = ask(method, url, headers, body, timeout, true);
        try (InputStream in = a.body()) {
            return new Got(a.code(), new String(read(in), StandardCharsets.UTF_8), a.headers());
        }
    }

    private static final int MAX = 8 << 20; // a page or a playlist, never video: more is a wrong answer, not an OOM

    // InputStream.readAllBytes came with Android 13.
    private static byte[] read(InputStream in) throws IOException {
        byte[] b = new byte[16384];
        int n = 0;
        while (true) {
            if (n == b.length) {
                int next = in.read();
                if (next < 0) return b;
                if (b.length >= MAX) throw new IOException("body too large");
                b = Arrays.copyOf(b, b.length * 2);
                b[n++] = (byte) next;
            }
            int r = in.read(b, n, b.length - n);
            if (r < 0) return n == b.length ? b : Arrays.copyOf(b, n);
            n += r;
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) s.append(String.format("%02x", b));
        return s.toString();
    }
}
