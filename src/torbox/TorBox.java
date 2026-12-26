package lampax.torbox;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import local.lampanative.Debrid;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * TorBox with the user's own key, as the Lampa TorBox plugin's native mode calls its API (torbox-lampa-plugin.js checkCached
 * ~2145, onTorrentClick ~4380): which torrents it has cached, a torrent taken into the account, a file's link, the account's
 * plan. Moved here from the app's TorBoxDirect (the owner's call, 2026-12-27). The key is kept where the app always kept it,
 * and never goes in a log line or in what is thrown (Rows.redact).
 */
public final class TorBox extends Debrid {
    static final String KEY = "torbox_key"; // the app's own name of it from before TorBox was a plugin: the user's key stays (PluginStore.old)
    private static final String API = "https://api.torbox.app/v1/api/";

    public TorBox() {}

    @Override
    public String service() {
        return "torbox";
    }

    @Override
    public String key() {
        return option(KEY);
    }

    // ---- its row in Settings

    @Override
    public List<Option> options() {
        return List.of(new Option(KEY, "TorBox key", "Your own TorBox API key: torrents play straight from Torrentio and TorBox. Without it DDD gets the "
            + "torrent's magnet. OK enters it; empty forgets it.", ACTION, List.of("*"))); // one hidden field with no name of its own
    }

    @Override
    public String shown(String key) {
        return key.equals(KEY) ? option(KEY).isEmpty() ? "Not specified" : "Set" : null;
    }

    // The key typed, checked once with TorBox (as set-torbox-key.sh) and kept; empty forgets it.
    @Override
    public Done act(String key, Map<String, String> entered) {
        if (!key.equals(KEY)) return null;
        String k = entered.get("") == null ? "" : entered.get("").trim();
        if (k.isEmpty()) {
            option(KEY, "");
            return new Done("TorBox key forgotten", 0);
        }
        try {
            if (api(k, "user/me", null).optJSONObject("data") == null) return new Done("TorBox refused the key.", 0);
        } catch (IOException | JSONException e) {
            return new Done("TorBox didn't answer.", 0);
        }
        option(KEY, k);
        return new Done("TorBox key saved", 0);
    }

    // ---- HTTP

    // TorBox's JSON, an error's too (its 4xx carry {detail}); form: a POST's urlencoded body (the plugin's native mode sends
    // FormData that way). A 5xx or a page that isn't JSON is thrown. The key goes in the header: no redirect is followed.
    private static JSONObject api(String key, String path, String form) throws IOException, JSONException {
        try {
            Map<String, String> headers = new HashMap<>();
            headers.put("Authorization", "Bearer " + key);
            if (form != null) headers.put("Content-Type", "application/x-www-form-urlencoded");
            Answer a = ask(form == null ? "GET" : "POST", API + path, headers, form == null ? null : form.getBytes("UTF-8"), 20000, false);
            String body;
            try (InputStream in = a.body()) {
                body = Rows.read(in);
            }
            if (a.code() >= 500) throw new IOException("TorBox " + a.code());
            return new JSONObject(body.isEmpty() && a.code() >= 400 ? "{}" : body);
        } catch (IOException e) {
            throw new IOException(Rows.redact(String.valueOf(e), key)); // what the app logs of it
        } catch (JSONException e) {
            throw new JSONException(Rows.redact(String.valueOf(e.getMessage()), key));
        }
    }

    private static String joined(List<String> hashes) {
        StringBuilder b = new StringBuilder();
        for (String h : hashes) b.append(b.length() == 0 ? "" : ",").append(h);
        return b.toString();
    }

    // ---- what it has cached

    // TorBox takes 100 hashes a call (plugin checkCached). With files the answer is large: when it fails, at least what is cached.
    @Override
    public Map<String, List<File>> cached(List<String> hashes, boolean files) {
        String key = key();
        if (key.isEmpty() || !files && hashes.isEmpty()) return null;
        Map<String, List<File>> has = new HashMap<>();
        try {
            for (int i = 0; i < hashes.size(); i += 100) {
                JSONObject o = api(key, "torrents/checkcached?hash=" + joined(hashes.subList(i, Math.min(hashes.size(), i + 100)))
                    + "&format=list&list_files=" + files, null);
                JSONArray data = o.optJSONArray("data");
                if (data == null) return files ? cached(hashes, false) : null;
                for (int j = 0; j < data.length(); j++) {
                    JSONObject t = data.optJSONObject(j);
                    has.put(Rows.text(t, "hash").toLowerCase(Locale.ROOT), files ? Rows.files(t == null ? null : t.optJSONArray("files")) : List.<File>of());
                }
            }
            return has;
        } catch (IOException | JSONException e) {
            return files ? cached(hashes, false) : null;
        }
    }

    // ---- a torrent and its link

    // The torrent into the account (one already there is found in the list). details=true: createtorrent answers with the
    // torrent as mylist does (files, download_present) so the extra mylist call goes; an answer without them is read the old way.
    @Override
    public Torrent add(String hash, boolean cachedOnly) throws IOException, JSONException, Problem {
        String key = key();
        JSONObject made = api(key, "torrents/createtorrent", "magnet=" + Rows.enc(Rows.magnet(hash)) + "&details=true"
            + (cachedOnly ? "&add_only_if_cached=true" : ""));
        JSONObject d = made.optJSONObject("data");
        int id = d == null ? -1 : d.has("torrent_id") ? d.optInt("torrent_id", -1) : d.optInt("id", -1);
        JSONArray given = d == null ? null : d.optJSONArray("files");
        JSONObject t = id >= 0 && given != null && given.length() > 0 && d.has("download_present") ? d : null;
        if (id < 0) { // already in the account (or refused): look for it there
            JSONArray all = api(key, "torrents/mylist?bypass_cache=true", null).optJSONArray("data");
            for (int i = 0; all != null && i < all.length(); i++) {
                if (Rows.text(all.optJSONObject(i), "hash").equalsIgnoreCase(hash)) id = all.getJSONObject(i).optInt("id", -1);
            }
        }
        if (id < 0) {
            String why = !Rows.text(made, "detail").isEmpty() ? Rows.text(made, "detail") : Rows.text(made, "error");
            throw new Problem(why.isEmpty() ? "TorBox refused it." : why);
        }
        if (t == null) t = api(key, "torrents/mylist?id=" + id + "&bypass_cache=true", null).optJSONObject("data");
        if (t == null) throw new Problem("TorBox lost it.");
        return Rows.torrent(id, t);
    }

    // requestdl takes the key as a query parameter (it is built for browser redirects); the answer is read here only.
    @Override
    public String link(Torrent torrent, File file) throws IOException, JSONException {
        String key = key();
        JSONObject dl = api(key, "torrents/requestdl?token=" + Rows.enc(key) + "&torrent_id=" + torrent.id() + "&file_id=" + file.id(), null);
        return dl.opt("data") instanceof String ? (String) dl.opt("data") : null;
    }

    // ---- the account

    @Override
    public Account account() throws IOException, JSONException {
        String key = key();
        JSONObject me = api(key, "user/me", null).optJSONObject("data");
        if (me == null) throw new IOException("no account");
        JSONArray list = api(key, "torrents/mylist?bypass_cache=true", null).optJSONArray("data");
        return new Account(Rows.plan(me), list == null ? 0 : list.length());
    }
}
