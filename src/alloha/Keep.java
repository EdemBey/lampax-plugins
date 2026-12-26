package lampax.alloha;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What is kept of a title between finds, as the plugin of Lampa keeps its search while the page is open and as the app's own
 * sources do: ten minutes, the last eight titles. Nothing found and a failure are never put here. No android.*.
 */
final class Keep<T> {
    static final long LIFE = 10 * 60_000;
    static final int MAX = 8;

    private final Map<String, Object[]> map = new LinkedHashMap<>(); // key -> {until, value}

    @SuppressWarnings("unchecked")
    synchronized T get(String key, long now) {
        Object[] e = map.get(key);
        if (e != null && (Long) e[0] <= now) {
            map.remove(key);
            e = null;
        }
        return e == null ? null : (T) e[1];
    }

    synchronized void put(String key, T value, long now) {
        map.remove(key);
        map.put(key, new Object[] {now + LIFE, value});
        while (map.size() > MAX) map.remove(map.keySet().iterator().next());
    }

    synchronized void forget(String key) {
        map.remove(key);
    }
}
