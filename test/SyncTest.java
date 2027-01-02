package local.lampanative;

import org.json.JSONObject;

/**
 * This plugin's copy of the merge against the app's own (DriveRows.merge), over the inputs the app's tests make (SyncFixtures): the same file for
 * the same inputs, and a file the app's guard takes. The copies are written twice on purpose, and this is what says when they part. In the
 * app's package: DriveRows and SyncGuard have no other door.
 */
public class SyncTest {
    // the time of the first read of a file without runs (runsAt) is the one thing that differs between two runs of the same merge
    private static String same(String file) throws Exception {
        return DriveRows.canon(new JSONObject(file).put("runsAt", 0));
    }

    private static void both(long seed, int cards, int listed, int points) throws Exception {
        String[] in = SyncFixtures.inputs(seed, cards, listed, points);
        long now = Long.parseLong(in[5]);
        String app = DriveRows.merge(in[0], in[1], in[2], in[3], in[4], now);
        String plugin = new lampax.sync.Sync().merge(in[0], in[1], in[2], in[3], in[4], now);
        assert same(app).equals(same(plugin)) : "seed " + seed + " differs:\napp    " + app + "\nplugin " + plugin;
        assert SyncGuard.check(in[0], in[2], in[3], plugin) == null : "seed " + seed + ": " + SyncGuard.check(in[0], in[2], in[3], plugin);
    }

    public static void main(String[] args) throws Exception {
        for (long seed = 1; seed <= 400; seed++) both(seed, 60 + (int) seed % 90, 40 + (int) seed % 120, 5 + (int) seed % 30);
        // where the caps cut: history 100, the bookmarks 500, the points 2000
        for (long seed = 1000; seed < 1006; seed++) both(seed, 1500, 1500, 40);
        both(2000, 900, 10, 2600);
        both(2001, 900, 10, 3300);
        System.out.println("SyncTest passed");
    }
}
