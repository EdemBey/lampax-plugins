package lampax.alloha;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What is decided without a network: Alloha's addresses and allowed hosts, its search's questions and answers, what is read of a
 * player page and of bnsi, and the bodies of alloha.mjs's routes. No android.*.
 */
final class Api {
    private Api() {}

    private static final Pattern IFRAME_HOST = Pattern.compile("(.+\\.)?(stravers\\.live|standoffyc\\.com)", Pattern.CASE_INSENSITIVE);
    // A public host's name: no address of the device or of its network (127.0.0.1, localhost).
    private static final Pattern PUBLIC_HOST = Pattern.compile("([a-z0-9-]+\\.)+[a-z]{2,}", Pattern.CASE_INSENSITIVE);
    static final int NAMED = 8;

    // https on a public name, no port, no user.
    private static boolean open(Web.Url x) {
        return x != null && x.scheme().equals("https") && x.port().isEmpty() && x.userinfo().isEmpty() && PUBLIC_HOST.matcher(x.host()).matches();
    }

    // The hosts the search's own answers named, a line each, with this player page's: Alloha moves (standoffyc.com in December
    // 2026), and the API names the new address before any list here does. The last NAMED of them; the same text when nothing is new.
    static String named(String hosts, String page) {
        if (page == null || isAllowedIframe(page, hosts) || !open(Web.parse(page))) return hosts;
        List<String> all = new ArrayList<>(Arrays.asList((hosts + "\n" + Web.parse(page).host()).trim().split("\n")));
        while (all.size() > NAMED) all.remove(0);
        return String.join("\n", all);
    }

    // isAllowedIframe(): https on Alloha's own domains, or on a host its search named (named()), that very one.
    static boolean isAllowedIframe(String u, String hosts) {
        Web.Url x = u == null ? null : Web.parse(u);
        return x != null && x.scheme().equals("https")
            && (IFRAME_HOST.matcher(x.host()).matches() || open(x) && Arrays.asList(hosts.split("\n")).contains(x.host()));
    }

    // What /sub.vtt may fetch: any public https address, as it is the one Alloha's signed answer gives for the episode's track,
    // never the caller's. alloha.mjs allows userplay.live alone, which would end with that domain.
    static boolean isSubtitleHost(String u) {
        return u != null && open(Web.parse(u));
    }

    private static Iterator<String> keys(JSONObject o) {
        return o == null ? Collections.<String>emptyIterator() : o.keys();
    }

    // The plugin's filter (alloha, l.16245): a serial's seasons, their episodes and each episode's voices (translation ids) as
    // the player page's fileList.all lists them (all[season][episode]["t<id>"]), ascending. A season comes as an object
    // keyed by episode, or as an array (PHP's 0..n keys) whose index is the episode. Empty for a film or a page without it.
    static Map<Integer, Map<Integer, Set<Integer>>> seasons(JSONObject fileList) {
        Map<Integer, Map<Integer, Set<Integer>>> out = new TreeMap<>();
        JSONObject all = fileList == null || !"serial".equals(fileList.optString("type")) ? null : fileList.optJSONObject("all");
        for (Iterator<String> s = keys(all); s.hasNext(); ) {
            String sk = s.next();
            if (!sk.matches("\\d+")) continue;
            Map<Integer, Set<Integer>> eps = new TreeMap<>();
            for (Map.Entry<String, JSONObject> e : children(all, sk).entrySet()) {
                if (e.getKey().matches("\\d+")) episode(eps, Integer.parseInt(e.getKey()), e.getValue());
            }
            if (!eps.isEmpty()) out.put(Integer.parseInt(sk), eps);
        }
        return out;
    }

    // o[key]'s own objects by key: PHP writes keys 0..n (a season with an episode 0) as an array, whose index is the key.
    private static Map<String, JSONObject> children(JSONObject o, String key) {
        Map<String, JSONObject> out = new LinkedHashMap<>();
        JSONObject byKey = o.optJSONObject(key);
        JSONArray byIndex = o.optJSONArray(key);
        for (Iterator<String> k = keys(byKey); k.hasNext(); ) {
            String name = k.next();
            out.put(name, byKey.optJSONObject(name));
        }
        for (int i = 0; byIndex != null && i < byIndex.length(); i++) out.put(String.valueOf(i), byIndex.optJSONObject(i));
        return out;
    }

    // The uhd marks of fileList.all by episodeKey: serial all[season][episode][voice id], film all[type][voice name][quality],
    // each a media with id_translation and the mark. src: the page the list was read from.
    static Map<String, Boolean> uhdMarks(JSONObject fileList, String src) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        JSONObject all = fileList.optJSONObject("all");
        boolean serial = "serial".equals(fileList.optString("type"));
        String base = src.replaceAll("&(translation|season|episode|audio)=[^&]*", "");
        for (Iterator<String> a = keys(all); a.hasNext(); ) {
            String top = a.next();
            for (Map.Entry<String, JSONObject> b : children(all, top).entrySet()) {
                JSONObject leaf = b.getValue();
                if (leaf == null) continue;
                for (Iterator<String> c = leaf.keys(); c.hasNext(); ) {
                    JSONObject media = leaf.optJSONObject(c.next());
                    if (media == null) continue;
                    Object mark = media.opt("uhd");
                    boolean uhd = truthy(mark) && !"0".equals(mark) && !"false".equals(mark);
                    String key = Sign.episodeKey(base + "&translation=" + media.optString("id_translation")
                        + (serial ? "&season=" + top + "&episode=" + b.getKey() : ""));
                    out.put(key, uhd || Boolean.TRUE.equals(out.get(key)));
                }
            }
        }
        return out;
    }

    private static void episode(Map<Integer, Set<Integer>> eps, int n, JSONObject voices) {
        Set<Integer> ids = new TreeSet<>();
        for (Iterator<String> v = keys(voices); v.hasNext(); ) {
            String vk = v.next();
            if (vk.matches("t\\d+")) ids.add(Integer.parseInt(vk.substring(1)));
        }
        if (!ids.isEmpty()) eps.put(n, ids);
    }

    // online_mod.js alloha filtred(): (media.uhd ? '360p ~ 2160p' : …) + ' / ' + media.quality. A voice the player page's list
    // marks uhd says 2160p before it plays; one without the mark keeps the list's own quality text.
    static String listQuality(String quality, boolean uhd) {
        String q = quality == null ? "" : quality;
        return uhd ? "360p ~ 2160p" + (q.isEmpty() ? "" : " / " + q) : q;
    }

    // The translations whose page's translation id is among voices; one without an id stays (nothing to tell it by).
    static List<String[]> voicedIn(List<String[]> found, Set<Integer> voices) {
        List<String[]> out = new ArrayList<>();
        for (String[] t : found) {
            String id = Sign.param(t[2], "translation");
            if (!id.matches("\\d+") || voices.contains(Integer.parseInt(id))) out.add(t);
        }
        return out;
    }

    private static boolean truthy(Object v) {
        if (v == null || v == JSONObject.NULL) return false;
        if (v instanceof String s) return !s.isEmpty();
        if (v instanceof Number n) return n.doubleValue() != 0;
        if (v instanceof Boolean b) return b;
        return true;
    }

    // bnsi.hlsSource as resolveInfo() of alloha.mjs reads it: the first link of each quality, and only tracks that have one.
    static List<Sign.Source> sources(JSONArray hlsSource) {
        List<Sign.Source> out = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>(); // Alloha's own labels, how many times each came
        for (int i = 0; hlsSource != null && i < hlsSource.length(); i++) {
            JSONObject x = hlsSource.optJSONObject(i);
            if (x == null) continue;
            Map<String, String> qualities = new LinkedHashMap<>();
            JSONObject q = x.optJSONObject("quality");
            List<String> labels = new ArrayList<>();
            for (Iterator<String> it = keys(q); it.hasNext(); ) labels.add(it.next());
            for (String label : labels) {
                String link = "";
                for (String part : String.valueOf(q.opt(label)).split(" or ", -1)) {
                    if (!part.isEmpty()) {
                        link = part;
                        break;
                    }
                }
                if (!link.isEmpty()) qualities.put(label, link);
            }
            if (qualities.isEmpty()) continue;
            String label = truthy(x.opt("label")) ? String.valueOf(x.opt("label")) : null;
            // Two tracks of one name (Goliath S3: "TVShows" English and Russian) would always pick the first: the later
            // ones get " 2", " 3" as Alloha numbers its own; bare() still matches them to the name in another episode.
            // shortcut: the first keeps the plain name because the socket reports the default's label; a default that
            // is not the first of its name would be reported numbered, fix if Alloha refuses that.
            int n = 1;
            if (label != null) {
                Integer came = seen.get(label);
                n = came == null ? 1 : came + 1;
                seen.put(label, n);
            }
            if (n > 1) label = label + " " + n;
            Object id = x.opt("audioId");
            out.add(new Sign.Source(label, id == null || id == JSONObject.NULL ? null : String.valueOf(id),
                truthy(x.opt("default")), qualities));
        }
        return out;
    }

    // bnsi.tracks: the subtitle tracks that have a link and a label.
    static List<Sign.Subtitle> subtitles(JSONArray tracks) {
        List<Sign.Subtitle> out = new ArrayList<>();
        for (int i = 0; tracks != null && i < tracks.length(); i++) {
            JSONObject x = tracks.optJSONObject(i);
            if (x == null || !truthy(x.opt("src")) || !truthy(x.opt("label"))) continue;
            out.add(new Sign.Subtitle(String.valueOf(x.opt("label")), truthy(x.opt("default")), String.valueOf(x.opt("src"))));
        }
        return out;
    }

    // Alloha's own API, with the user's own token (Settings → Alloha token) when kinobox has nothing.
    static final String SEARCH = "https://api.alloha.tv/";
    // Not in the plugin (the owner's call, 2026-12-09): Alloha's mirror of its API, the same answers by the same token,
    // asked when api.alloha.tv is blocked on the user's network (a provider's or an ad filter's block by name).
    static final String MIRROR = "https://api.apbugall.org/";

    // The search's query as the plugin's alloha search asks it: the Kinopoisk id, else the IMDb id; "" with neither.
    static String query(int kp, String imdb) {
        return kp > 0 ? "kinopoisk=" + kp : imdb == null || imdb.isEmpty() ? "" : "imdb=" + Web.enc(imdb);
    }

    // The second ask: only after a Kinopoisk answer with no player, and only when an IMDb id (not the same number) exists.
    static String again(int kp, String imdb) {
        return kp > 0 && imdb != null && !imdb.isEmpty() && !imdb.equals(String.valueOf(kp)) ? "imdb=" + Web.enc(imdb) : "";
    }

    // The kinobox Alloha iframe carries the account token in its url (…?token_movie=…&token=…): it is the same token
    // Alloha's own API takes, so it is kept once and used for every later film. token_movie (a per-film value) is skipped.
    private static final Pattern TOKEN = Pattern.compile("[?&]token=([0-9a-f]+)");

    static String token(String playersBody) {
        Matcher m = TOKEN.matcher(playersBody);
        return m.find() ? m.group(1) : "";
    }

    // The players list's Alloha voices: {name, quality, player page} each; none when it has no Alloha player, or isn't the JSON.
    static List<String[]> listed(String body) {
        List<String[]> out = new ArrayList<>();
        try {
            JSONArray data = new JSONObject(body).optJSONArray("data");
            for (int i = 0; data != null && i < data.length(); i++) {
                JSONObject player = data.optJSONObject(i);
                if (player == null || !"Alloha".equals(player.optString("type"))) continue;
                JSONArray ts = player.optJSONArray("translations");
                for (int j = 0; ts != null && j < ts.length(); j++) {
                    JSONObject t = ts.optJSONObject(j);
                    String page = t == null ? "" : t.optString("iframeUrl");
                    if (page.startsWith("http")) out.add(new String[] {t.optString("name"), t.optString("quality"), page});
                }
            }
        } catch (JSONException e) {
            // an answer that isn't the JSON ("Offline") is nothing
        }
        return out;
    }

    // Alloha's own API: kp= for the Kinopoisk id
    static String searchUrl(String host, String token, String query) {
        String q = query.startsWith("kinopoisk=") ? "kp=" + query.substring("kinopoisk=".length()) : query;
        return host + "?token=" + Web.enc(token) + "&" + q;
    }

    // Alloha's own answer: data.translation_iframe, {name, quality, player page} each, in its order; none on an error or junk.
    static List<String[]> translations(String body) {
        List<String[]> out = new ArrayList<>();
        try {
            JSONObject j = new JSONObject(body);
            JSONObject data = "success".equals(j.optString("status")) ? j.optJSONObject("data") : null;
            JSONObject ts = data == null ? null : data.optJSONObject("translation_iframe");
            for (Iterator<String> it = keys(ts); it.hasNext(); ) {
                JSONObject t = ts.optJSONObject(it.next());
                String page = t == null ? "" : t.optString("iframe");
                if (page.startsWith("http")) out.add(new String[] {t.optString("name"), t.optString("quality"), page});
            }
        } catch (JSONException e) {
            // an answer that isn't the JSON is nothing
        }
        return out;
    }

    // ---- the plugin's own-server routes (alloha.mjs), served to Lampa itself by LampaX Mobile -----------------------

    static final List<String> QUALITIES = List.of("360", "480", "720", "1080", "1440", "2160"); // alloha-sign.mjs

    // /qualities: each label as this server's /play.m3u8, in QUALITIES' order (written by hand: the order is the answer's).
    static String qualitiesAnswer(String base, String src, List<String> labels) {
        StringBuilder b = new StringBuilder("{");
        for (String label : labels) {
            if (b.length() > 1) b.append(',');
            b.append(JSONObject.quote(label + "p")).append(':')
                .append(JSONObject.quote(base + "/play.m3u8?q=" + label + "&url=" + Web.enc(src)));
        }
        return b.append('}').toString();
    }

    // /qualities?real=1: the labels the chosen track really has.
    static List<String> real(Map<String, String> qualities) {
        List<String> out = new ArrayList<>();
        for (String label : QUALITIES) if (qualities.containsKey(label)) out.add(label);
        return out;
    }

    // /audios: info.sources as {label, audioId, default}.
    static String audiosAnswer(List<Sign.Source> sources) {
        StringBuilder b = new StringBuilder("[");
        for (Sign.Source x : sources) {
            if (b.length() > 1) b.append(',');
            b.append("{\"label\":").append(JSONObject.quote(x.label())).append(",\"audioId\":")
                .append(JSONObject.quote(x.audioId())).append(",\"default\":").append(x.isDefault()).append('}');
        }
        return b.append(']').toString();
    }

    // /subs: info.subtitles as {label, default}.
    static String subsAnswer(List<Sign.Subtitle> subtitles) {
        StringBuilder b = new StringBuilder("[");
        for (Sign.Subtitle x : subtitles) {
            if (b.length() > 1) b.append(',');
            b.append("{\"label\":").append(JSONObject.quote(x.label())).append(",\"default\":").append(x.isDefault()).append('}');
        }
        return b.append(']').toString();
    }
}
