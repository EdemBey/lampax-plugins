package lampax.sync;

import local.lampanative.SyncPlugin;

/**
 * The rules by which the device's data, the file in the user's Drive and the last sync's copy become one file (the app's DriveRows.merge,
 * in Java). The app asks first and takes the answer only if its own guard lets it through (nothing lost that the caps don't cut, nothing
 * made up, no count of writes down); else, and when this plugin is off, down or slow, its own copy of these rules answers, so a fault
 * found in them is mended here, by an update. Only the app's own plugins are ever asked: what was watched is not for another one.
 */
public final class Sync extends SyncPlugin {
    @Override
    public String merge(String base, String safe, String local, String remote, String device, long now) throws Exception {
        return Merge.merge(base, safe, local, remote, device, now);
    }
}
