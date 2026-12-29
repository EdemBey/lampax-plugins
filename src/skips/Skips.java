package lampax.skips;

import local.lampanative.SkipPlugin;

/**
 * The skip marks that come from outside, as the app's own code gives them (online_mod.js animeSkip.prepare): AniSkip for an anime's
 * MAL id, the Kodik upload's timings from YummyAnime, TheIntroDB and IntroDB for a series. The app asks first and falls back to its
 * own copy of this when the plugin is off, down, slow or answers what the player doesn't read, so a service that changes is mended
 * here, by an update. The work is in Rows, which has no app class but the question.
 */
public final class Skips extends SkipPlugin {
    @Override
    public String skips(Ask ask) throws Exception {
        return Rows.skips(ask, this::yummy);
    }
}
