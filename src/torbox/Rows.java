package lampax.torbox;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import local.lampanative.Debrid;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** What the plugin reads of TorBox's answers, apart from the network. No android.*: tested on the Mac (TorBoxTest). */
final class Rows {
    private Rows() {}

    private static final String[] PLANS = {"Free", "Essential", "Pro", "Standard"};

    static String text(JSONObject o, String name) { // "" for none (Android's optString says "null" for JSON null)
        return o == null || o.isNull(name) ? "" : o.optString(name, "");
    }

    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e); // UTF-8 is always there
        }
    }

    // A line safe to log: the key is in requestdl's query
    static String redact(String s, String key) {
        return key.isEmpty() ? s : s.replace(key, "***").replace(enc(key), "***");
    }

    // An answer's text; one over 16 MB is no answer of TorBox's
    static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) >= 0; ) {
            out.write(b, 0, n);
            if (out.size() > 16 << 20) throw new IOException("body too large");
        }
        return out.toString("UTF-8");
    }

    // What createtorrent is sent: the release with opentrackr, as the peers of a release are not always in the DHT
    static String magnet(String hash) {
        return "magnet:?xt=urn:btih:" + hash + "&tr=" + enc("http://tracker.opentrackr.org:1337/announce");
    }

    // A torrent's files as mylist and checkcached list them
    static List<Debrid.File> files(JSONArray fs) throws JSONException {
        List<Debrid.File> files = new ArrayList<>();
        for (int i = 0; fs != null && i < fs.length(); i++) {
            JSONObject f = fs.getJSONObject(i);
            files.add(new Debrid.File(f.optInt("id", -1), text(f, "name"), text(f, "short_name"), f.optLong("size")));
        }
        return files;
    }

    // user/me's plan as a name; one TorBox adds later, as its number
    static String plan(JSONObject me) {
        int plan = me.optInt("plan", -1);
        return plan >= 0 && plan < PLANS.length ? PLANS[plan] : String.valueOf(plan);
    }

    // createtorrent's or mylist's torrent as the app takes it: not ready, how much of it TorBox has
    static Debrid.Torrent torrent(int id, JSONObject t) throws JSONException {
        if (!t.optBoolean("download_present")) return new Debrid.Torrent(id, false, (int) Math.round(t.optDouble("progress", 0) * 100), List.<Debrid.File>of());
        return new Debrid.Torrent(id, true, 100, files(t.optJSONArray("files")));
    }
}
