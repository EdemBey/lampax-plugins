package lampax.anilibriatop;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import local.lampanative.Plugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * AniLibria.top, the plugin's active AniLibria balancer: its public API names the release and its episodes with HLS links, no key,
 * no sign-in. An item is an episode's quality; its url is the HLS link itself.
 */
public final class AniLibriaTop extends Plugin {
    /** What the plugin keeps after its search: the release with all its episodes (getRelease), or the candidates left; a find for another episode only picks the episode from it. */
    private record Held(JSONObject release, List<Choice> choices, String problem) {}

    private final Kept<Held> held = new Kept<>();
    // Each item's episode qualities (by the item's url), for the player's menu; one film's items replace the last.
    private final Map<String, List<Track>> kept = new ConcurrentHashMap<>();

    public AniLibriaTop() {}

    @Override
    public void forget(Title title) {
        held.clear(); // a chosen title is another page: every one of the card goes
    }

    @Override
    public List<Item> find(Title title) throws Problem {
        Held h = held.get(title);
        return answer(title, h == null ? load(title) : h);
    }

    private List<Item> answer(Title title, Held h) throws Problem {
        if (!h.choices.isEmpty()) title.choices(h.choices, false); // the list to choose from, nothing else
        List<Item> items = new ArrayList<>();
        JSONObject ep = h.release == null ? null : Rows.episode(h.release, title.season, title.episode);
        if (ep != null) {
            items = Rows.items(ep);
            kept.clear();
            for (Item i : items) kept.put(i.url(), Rows.qualities(ep));
        }
        if (items.isEmpty() && h.problem != null) throw new Problem(h.problem);
        return items;
    }

    // pick: a title chosen from the list the search left (getRelease of the chosen); none: search for it.
    private Held load(Title title) {
        try {
            int id;
            if (!title.picked().isEmpty()) {
                id = Integer.parseInt(title.picked());
            } else {
                int year = 0;
                try {
                    year = Integer.parseInt(title.year.trim());
                } catch (RuntimeException e) {
                    // no year
                }
                // The plugin searches by the Russian title (select_title) and matches orig_titles: all alternative titles + originals.
                String shown = title.name();
                List<String> originals = title.originals();
                Found f = release(shown, originals, shown, year);
                // Only when no Russian title was obtained (TMDB unreachable: shown is the English name) and the search found
                // nothing, the original title is asked once more.
                if (f.found.length() == 0 && shown.equals(title.card) && !originals.isEmpty() && !originals.get(0).equals(title.card)) {
                    f = release(originals.get(0), originals, title.card, year);
                }
                if (f.hit == null) {
                    // display(): the whole answer is the list to choose from (component.similars)
                    return remember(title, new Held(null, Rows.choices(f.found), null));
                }
                id = f.hit.optInt("id");
            }
            JSONObject release = get(Rows.releaseUrl(id));
            return remember(title, new Held(release, List.of(), Rows.blocked(release))); // the notice shows even when the release has no episodes
        } catch (IOException | JSONException e) {
            return remember(title, new Held(null, List.of(), Rows.DOWN));
        }
    }

    private Held remember(Title title, Held h) {
        held.put(title, h, h.release != null || !h.choices.isEmpty());
        return h;
    }

    private record Found(JSONObject hit, JSONArray found) {}

    private static Found release(String query, List<String> originals, String title, int year) throws IOException, JSONException {
        Reply a = fetch(Rows.searchUrl(query), Rows.HEADERS, null, 15);
        if (a.code() >= 400) throw new IOException("HTTP " + a.code());
        JSONArray found = new JSONArray(a.body());
        return new Found(Rows.pick(found, originals, title, year), found);
    }

    private static JSONObject get(String url) throws IOException, JSONException {
        Reply a = fetch(url, Rows.HEADERS, null, 15);
        if (a.code() >= 400) throw new IOException("HTTP " + a.code());
        return new JSONObject(a.body());
    }

    // The HLS link itself: the CDN asks for nothing else.
    @Override
    public Stream open(Item item) {
        if (!item.url().startsWith("https://")) return null;
        List<Track> q = kept.get(item.url());
        return new Stream(item.url(), Map.of(), q == null ? List.of() : q, List.of());
    }
}
