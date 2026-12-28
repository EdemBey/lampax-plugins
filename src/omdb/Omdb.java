package lampax.omdb;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import local.lampanative.Plugin;
import local.lampanative.RatingPlugin;

/**
 * Rotten Tomatoes and Metacritic from OMDb (omdbapi.com), by the title's IMDb id, with the user's own key (the free one is 1,000 a
 * day): the app asks once a title a day and keeps the answer. No key, no scores. The key is the user's, kept in this plugin's page of
 * Settings; there is none in this repository.
 */
public final class Omdb extends RatingPlugin {
    @Override
    public List<Score> rate(Plugin.Title title) throws Exception {
        String key = option("key").trim();
        if (key.isEmpty() || title.imdb.isEmpty() || !title.imdb.matches("tt\\d{6,10}")) return List.of();
        Plugin.Reply r = fetch(Rows.url(key, title.imdb), Map.of());
        if (r.code() == 401) throw new IllegalStateException("OMDb: the key is refused");
        if (r.code() >= 400) throw new IOException("OMDb: HTTP " + r.code());
        return Rows.scores(r.body());
    }

    @Override
    public List<Plugin.Option> options() {
        String l = lang();
        return List.of(new Plugin.Option("key", l.equals("ru") ? "Ключ OMDb" : l.equals("uk") ? "Ключ OMDb" : l.equals("be") ? "Ключ OMDb" : "OMDb key",
            l.equals("ru") ? "Ваш ключ с omdbapi.com (бесплатный даёт 1000 запросов в день). Без него оценок не будет."
                : l.equals("uk") ? "Ваш ключ з omdbapi.com (безкоштовний дає 1000 запитів на день). Без нього оцінок не буде."
                : l.equals("be") ? "Ваш ключ з omdbapi.com (бясплатны дае 1000 запытаў у дзень). Без яго адзнак не будзе."
                : "Your own key from omdbapi.com (the free one allows 1,000 requests a day). Without it there are no scores."));
    }
}
