package lampax.filmix;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Filmix, the plugin's balancer on the Filmix app's API (no key): a search names the post, the post's player_links hold the voices
 * and the qualities an account's tier allows. Without an account the plugin plays as the free tier (480p). The account is the
 * plugin's device code: the user types a code on the site, the plugin then holds a token. An item is a voice, its url the link with
 * its slot for the quality and the qualities there are.
 */
public final class Filmix extends Plugin {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String TOKEN = "filmix_token", STATUS = "filmix_status", DEVICE = "filmix_device", ADD = "filmix_token_add", OUT = "filmix_sign_out";
    private static final String HINT = "For example: nxjekeb57385b.."; // the field's name, and the hint it shows
    private static final long LIFE = 5 * 60_000L; // the post's links are the stream's own paths and the plugin asks for them afresh whenever its page opens
    private static final long POLL = 30_000; // a call this soon after the last of the device code's is one of its polls

    /** What the plugin keeps after its search while the component is open: the post (every season and voice of it), or the list left to choose from. token: the account it was asked with. */
    private record Held(String token, JSONObject post, List<Choice> choices, String problem, long at) {}

    private final Kept<Held> held = new Kept<>();
    private final String devId = randomHex(8); // one device for a sign-in's request and its polls (line 8705)
    private volatile int cap = Rows.FREE; // the ceiling the profile of capToken gave
    private volatile String capToken = "";
    private volatile String pending; // the token a device request handed out, until the site accepts it
    private volatile String deviceText = ""; // what the user is told while it waits
    private volatile long lastDevice; // when the device code's act() last answered

    public Filmix() {}

    private static String randomHex(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    private String token() {
        return option(TOKEN);
    }

    @Override
    public void forget(Title title) {
        held.clear(); // a chosen title is another page: every one of the card goes
    }

    // The kept post serves every episode and season without a request (the plugin filters the one post it has).
    @Override
    public List<Item> find(Title title) throws Problem {
        Held h = held.get(title);
        if (h == null || !h.token.equals(token()) || h.post != null && System.currentTimeMillis() - h.at > LIFE) h = load(title); // another account sees other qualities
        if (!h.choices.isEmpty()) title.choices(h.choices, false); // the list to choose from, nothing else
        List<Item> items = h.post == null ? new ArrayList<Item>() : Rows.items(h.post, ceiling(h.token), title.season, title.episode, title.card, http());
        if (items.isEmpty() && h.choices.isEmpty() && h.problem != null) throw new Problem(h.problem);
        return items;
    }

    // The search and the post: the title-level requests, made once per card.
    private Held load(Title title) {
        String token = token();
        try {
            int year = 0;
            try {
                year = Integer.parseInt(title.year.trim());
            } catch (RuntimeException e) {
                // no year
            }
            String dev = randomHex(8);
            // online_mod.js filmix: select_title is the Russian title, orig_titles every alternative title + the originals
            int id;
            if (!title.picked().isEmpty()) {
                id = Integer.parseInt(title.picked());
            } else {
                String shown = title.name();
                JSONArray found = search(dev, token, Rows.cleanTitle(shown, year));
                id = Rows.pick(found, title.originals(), shown, year);
                if (id == 0) {
                    // display(): the whole answer is the list to choose from (component.similars); nothing found is nothing
                    return remember(title, new Held(token, null, Rows.choices(found), found.length() == 0 ? null : NO_MATCH, 0));
                }
            }
            Reply a = fetch(Rows.postUrl(dev, token, id), app(), null, 15);
            if (a.code() >= 400) throw new IOException("HTTP " + a.code());
            JSONObject post = new JSONObject(a.body());
            return remember(title, new Held(token, post, List.of(), Rows.blocked(post) ? Rows.BLOCKED : null, System.currentTimeMillis()));
        } catch (IOException | JSONException e) {
            return remember(title, new Held(token, null, List.of(), Rows.DOWN, 0)); // the page says so
        }
    }

    private static final String NO_MATCH = "Filmix: no title there is the same as this one";

    private Held remember(Title title, Held h) {
        held.put(title, h, h.post != null && h.post.optJSONObject("player_links") != null || !h.choices.isEmpty());
        return h;
    }

    private static Map<String, String> app() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", Rows.APP_UA);
        return h;
    }

    // The app API first; when it errs or has nothing, the site's own suggestions (the plugin's siteSearch).
    private static JSONArray search(String dev, String token, String clean) throws IOException, JSONException {
        try {
            Reply a = fetch(Rows.searchUrl(dev, token, clean), app(), null, 15);
            if (a.code() < 400 && a.body().trim().startsWith("[")) {
                JSONArray list = new JSONArray(a.body());
                if (list.length() > 0) return list;
            }
        } catch (IOException | JSONException e) {
            // falls to the site
        }
        Map<String, String> site = new LinkedHashMap<>(); // what the plugin sends to the site on Android
        site.put("User-Agent", Rows.SITE_UA);
        site.put("Origin", Rows.SITE);
        site.put("Referer", Rows.SITE + "/");
        site.put("X-Requested-With", "XMLHttpRequest");
        Reply a = fetch(Rows.siteSearchUrl(clean), site, null, 15);
        if (a.code() >= 400) throw new IOException("HTTP " + a.code());
        JSONArray posts = new JSONObject(a.body()).optJSONArray("posts");
        return posts == null ? new JSONArray() : posts;
    }

    // The account's ceiling: asked once per token (the plugin once per start), the free one's with none or on an error.
    private int ceiling(String token) {
        if (token.isEmpty()) return Rows.FREE;
        if (token.equals(capToken)) return cap;
        try {
            Reply a = fetch(Rows.profileUrl(randomHex(8), token), app(), null, 15);
            JSONObject u = Rows.userData(a.body());
            if (u != null) {
                cap = Rows.cap(new JSONObject().put("user_data", u));
                capToken = token;
                return cap;
            }
        } catch (IOException | JSONException e) {
            // the free tier, as the plugin
        }
        return Rows.FREE;
    }

    // Its best quality's link; one the player is not to be given (plain http, unless the user prefers it) is none.
    @Override
    public Stream open(Item item) {
        String link = Rows.link(item.url());
        if (!(link.startsWith("https://") || http() && link.startsWith("http://"))) return null;
        return new Stream(link, Collections.<String, String>emptyMap(), Rows.qualities(item.url()), List.of());
    }

    // ---- the account (settings: "Add Device to Filmix", "Add TOKEN from Filmix") ----

    @Override
    public List<Option> options() {
        return List.of(
            new Option(STATUS, "Filmix", "The Filmix account its sources play with; without one they play at 480p. The token is sent without encryption: the service only speaks plain http. "
                + "OK adds a device by a code, or a token, or signs out.", ACTION, List.of()),
            new Option(DEVICE, "Add Device to Filmix", "", ACTION, List.of()),
            new Option(ADD, "Add TOKEN from Filmix", "Add a TOKEN to connect a subscription", ACTION, List.of("*" + HINT)),
            new Option(OUT, "Sign out", "", ACTION, List.of()));
    }

    // The settings page's status line: the profile as it was kept with the token.
    @Override
    public String shown(String key) {
        return key.equals(STATUS) ? status() : null;
    }

    private String status() {
        String kept = option(STATUS);
        try {
            return Rows.status(kept.isEmpty() ? null : new JSONObject(kept), word("to"), word("Device not authorized"));
        } catch (JSONException e) {
            return word("Device not authorized");
        }
    }

    // The two words the status line is made of, in the user's language (the app translates what it is given whole, not these).
    private static String word(String english) {
        String l = lang();
        if (english.equals("to")) return l.equals("ru") || l.equals("uk") ? "до" : l.equals("be") ? "да" : "to";
        return l.equals("ru") ? "Устройство не авторизовано" : l.equals("uk") ? "Пристрій не авторизований" : l.equals("be") ? "Прылада не аўтарызавана" : english;
    }

    @Override
    public Done act(String key, Map<String, String> entered) throws Exception {
        switch (key) {
            case STATUS:
                return new Done("Filmix: " + status(), 0);
            case DEVICE:
                return device();
            case ADD:
                return add(entered.containsKey(HINT) ? entered.get(HINT).trim() : "");
            case OUT:
                signOut();
                return new Done("", 0);
            default:
                return null;
        }
    }

    // Starts the device flow: the code the user types at the site; then, called again every 10 s (as the plugin polls), until
    // the site accepts it. A call soon after the last is a poll; a later one starts anew (the dialog was closed).
    private Done device() throws IOException, Problem {
        long now = System.currentTimeMillis();
        String t = pending;
        if (t != null && now - lastDevice < POLL) {
            if (!accept(t, true)) {
                lastDevice = System.currentTimeMillis();
                return new Done(deviceText, 10);
            }
            pending = null;
            return new Done("Signed in to Filmix", 0);
        }
        pending = null;
        Reply a = fetch(Rows.tokenRequestUrl(devId), app(), null, 15);
        Rows.Device d = Rows.device(a.body());
        if (d == null) throw new Problem(Rows.REFUSED);
        pending = d.token();
        deviceText = d.userCode() + "\n" + Rows.DEVICE_TEXT; // the app puts each line in the user's language
        lastDevice = System.currentTimeMillis();
        return new Done(deviceText, 10);
    }

    // The token typed by hand (the plugin keeps it as typed, then checks the profile). An empty one is the same as signing out.
    private Done add(String token) throws IOException, Problem {
        if (token.isEmpty()) {
            signOut();
        } else if (!accept(token, false)) {
            throw new Problem(Rows.REFUSED);
        }
        return new Done("Filmix: " + status(), 0);
    }

    private void signOut() {
        pending = null;
        capToken = "";
        option(TOKEN, "");
        option(STATUS, "");
    }

    // The profile for this token: kept (with the token) when it names a user. quiet: a poll, which goes on when the site doesn't answer.
    private boolean accept(String token, boolean quiet) throws IOException {
        JSONObject u;
        try {
            u = Rows.userData(fetch(Rows.profileUrl(devId, token), app(), null, 15).body());
        } catch (IOException e) {
            if (quiet) return false;
            throw e;
        }
        if (u == null) return false;
        option(TOKEN, token);
        option(STATUS, u.toString());
        capToken = "";
        return true;
    }
}
