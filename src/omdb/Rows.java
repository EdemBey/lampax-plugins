package lampax.omdb;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import local.lampanative.RatingPlugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What OMDb asks and answers, no Android in it (OmdbTest). The request is OMDb's documented one: omdbapi.com/?apikey=&i=<IMDb id>.
 * The answer's shape - {"Response":"True","Ratings":[{"Source":"Rotten Tomatoes","Value":"94%"},{"Source":"Metacritic","Value":"79/100"}]},
 * {"Response":"False","Error":"…"} - is the one the owner's rating_omdb.js reads (extractRating, fetchOmdbRatings); OMDb's own page
 * does not describe it, and no answer of the real service was seen when this was written.
 */
final class Rows {
    private Rows() {}

    static String url(String key, String imdb) {
        return "https://www.omdbapi.com/?apikey=" + enc(key) + "&i=" + enc(imdb);
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8"); // the Charset overload is Android 13's
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e); // every Java has UTF-8
        }
    }

    /** A title with no such page on OMDb is no scores; a key that doesn't work, or one that has run out, is an error: the plugin isn't asked on. */
    static List<RatingPlugin.Score> scores(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        if (!"True".equals(o.optString("Response"))) {
            String why = o.optString("Error");
            if (why.toLowerCase(java.util.Locale.ROOT).matches(".*(api key|limit).*")) throw new IllegalStateException(why);
            return new ArrayList<>();
        }
        List<RatingPlugin.Score> out = new ArrayList<>();
        JSONArray a = o.optJSONArray("Ratings");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject r = a.optJSONObject(i);
            if (r == null) continue;
            String source = r.optString("Source");
            RatingPlugin.Score s = source.equals("Rotten Tomatoes") ? score("RT", r.optString("Value"), "%")
                : source.equals("Metacritic") ? score("MC", r.optString("Value"), "/") : null;
            if (s != null) out.add(s);
        }
        return out;
    }

    // "94%" and "79/100": the number before the sign, 0 to 100; anything else ("N/A") is no score.
    private static RatingPlugin.Score score(String label, String value, String sign) {
        String v = value.trim();
        int at = v.indexOf(sign);
        String n = at < 0 ? v : v.substring(0, at).trim();
        if (!n.matches("\\d{1,3}")) return null;
        int x = Integer.parseInt(n);
        return x > 100 ? null : new RatingPlugin.Score(label, n, x);
    }
}
