package lampax.omdb;

import java.util.List;
import local.lampanative.RatingPlugin;

public class OmdbTest {
    public static void main(String[] a) throws Exception {
        // the answer as rating_omdb.js reads it
        List<RatingPlugin.Score> got = Rows.scores("{\"Title\":\"Iron Man\",\"Ratings\":[{\"Source\":\"Internet Movie Database\",\"Value\":\"7.9/10\"},"
            + "{\"Source\":\"Rotten Tomatoes\",\"Value\":\"94%\"},{\"Source\":\"Metacritic\",\"Value\":\"79/100\"}],\"Response\":\"True\"}");
        assert got.equals(List.of(new RatingPlugin.Score("RT", "94", 94), new RatingPlugin.Score("MC", "79", 79))) : got;
        // one of the two, "N/A", nonsense, more than 100
        assert Rows.scores("{\"Response\":\"True\",\"Ratings\":[{\"Source\":\"Metacritic\",\"Value\":\"N/A\"},{\"Source\":\"Rotten Tomatoes\",\"Value\":\"100%\"}]}")
            .equals(List.of(new RatingPlugin.Score("RT", "100", 100)));
        assert Rows.scores("{\"Response\":\"True\",\"Ratings\":[{\"Source\":\"Rotten Tomatoes\",\"Value\":\"940%\"},null,5]}").isEmpty();
        assert Rows.scores("{\"Response\":\"True\"}").isEmpty();
        // a title OMDb doesn't have is no scores; a key that doesn't work is an error
        assert Rows.scores("{\"Response\":\"False\",\"Error\":\"Incorrect IMDb ID.\"}").isEmpty();
        for (String why : new String[] {"Invalid API key!", "No API key provided.", "Request limit reached!"}) {
            try {
                Rows.scores("{\"Response\":\"False\",\"Error\":\"" + why + "\"}");
                assert false : why;
            } catch (IllegalStateException expected) {
                // not an answer
            }
        }
        assert Rows.url("a b&c", "tt0371746").equals("https://www.omdbapi.com/?apikey=a+b%26c&i=tt0371746");
    }
}
