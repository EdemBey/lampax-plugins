package lampax.torrents;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import local.lampanative.Releases;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What the plugin reads apart from the network: Torrentio's, Comet's and the parsers' answers as rows (the worker's sources()
 * and torbox-lampa-plugin.js normalizeParserResults), a release's name (its episodes, its chips), and one release's other
 * episodes. Moved here from the app's TorBoxRows with the torrent search. No android.*: tested on the Mac (TorrentsTest).
 */
final class Rows {
    private Rows() {}

    private static final Pattern SECRET = Pattern.compile("((?:[a-z]+|token)=)[^&/\\s]+");

    // A line safe to log: the key hidden, in a Torrentio path ("torbox=…/") and wherever else it stands.
    static String redact(String s, String key) {
        return SECRET.matcher(key.isEmpty() ? s : s.replace(key, "***")).replaceAll("$1***");
    }

    static String text(JSONObject o, String name) { // "" for none (Android's optString says "null" for JSON null)
        return o == null || o.isNull(name) ? "" : o.optString(name, "");
    }

    // An answer's text; one over 16 MB is no list of releases
    static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) >= 0; ) {
            out.write(b, 0, n);
            if (out.size() > 16 << 20) throw new IOException("body too large");
        }
        return out.toString("UTF-8");
    }

    /** raw: Torrentio's whole title for the tags; extra: a parser row's own fields as JSON, "" none. direct: Torrentio's own link of the row (it holds the key). */
    record Entry(String hash, int fileIdx, String title, List<String> badges, String size, int seeders, String tracker,
                 List<String> languages, double bytes, boolean disc, String filename, String direct, String raw, String extra) {}

    // Torrentio's "TB error" stream (no hash): its text, else null.
    static String tbError(JSONArray streams) {
        for (int i = 0; i < streams.length(); i++) {
            JSONObject s = streams.optJSONObject(i);
            if (s != null && !s.has("infoHash") && text(s, "name").matches("(?is).*TB error.*")) {
                String t = text(s, "title");
                return t.isEmpty() ? "TB error" : t;
            }
        }
        return null;
    }

    private static final Pattern HEX = Pattern.compile("[0-9a-f]{40}");
    private static final Pattern BINGE = Pattern.compile("(?:torrentio|comet\\|[a-z]+)\\|([a-f0-9]{40})", Pattern.CASE_INSENSITIVE);
    private static final Pattern RESOLVE = Pattern.compile("/resolve/[^/]+/[^/]*/([a-f0-9]{40})", Pattern.CASE_INSENSITIVE);

    // With a service's key Torrentio strips infoHash: it is in the bingeGroup, or in the resolve URL. "" when none.
    static String hashOf(JSONObject st) {
        Matcher binge = BINGE.matcher(text(st.optJSONObject("behaviorHints"), "bingeGroup"));
        Matcher resolve = RESOLVE.matcher(text(st, "url"));
        String[] found = {text(st, "infoHash"), binge.find() ? binge.group(1) : "", resolve.find() ? resolve.group(1) : ""};
        for (String h : found) {
            String low = h.toLowerCase(Locale.ROOT);
            if (HEX.matcher(low).matches()) return low;
        }
        return "";
    }

    // One badge per group, the first that matches (the worker's BADGES): resolution, Dolby Vision, HDR, REMUX, codec, audio.
    private static final String[][][] BADGES = {
        {{"4K", "\\b(2160p|4k|uhd)\\b"}, {"1080p", "\\b1080p\\b"}, {"720p", "\\b720p\\b"}},
        {{"DV", "\\b(dv|dovi|dolby[ .]?vision)\\b"}},
        {{"HDR10+", "hdr10(\\+|plus)"}, {"HDR", "\\bhdr(10)?\\b"}},
        {{"REMUX", "remux"}},
        {{"HEVC", "\\b(hevc|[xh]\\.?265)\\b"}, {"AV1", "\\bav1\\b"}},
        {{"Atmos", "atmos"}},
        {{"TrueHD", "truehd"}},
        {{"DTS", "\\bdts"}},
        {{"DD+", "\\b(ddp|dd\\+|e-?ac-?3)"}, {"DD", "\\b(ac-?3|dd[ .]?[257]\\.[01])\\b"}},
    };

    private static boolean has(String re, String text) {
        return Pattern.compile(re, Pattern.CASE_INSENSITIVE).matcher(text).find();
    }

    // Whole Blu-ray discs don't play in DDD: listed last, badged "Disc" (the worker's isDisc: names only).
    static boolean isDisc(String text, double bytes, String filename) {
        if (has("\\.(mkv|mp4|avi|webm|mov)$", filename)) return false;
        return has("blu-?ray[ ._-]?disc|full[ ._-]?blu-?ray|complete[ ._-]+(uhd[ ._-]+)?blu-?ray|\\bbdmv\\b|\\bbd(25|50|66|100)\\b|\\.iso\\b", text)
            || bytes >= 15e9 && has("\\bblu-?ray\\b", text) && has("\\b(avc|hevc|vc-?1|mpeg-?2)\\b", text)
            && !has("remux|x26[45]|\\bweb|rip\\b", text);
    }

    static List<String> badges(String all, boolean disc) {
        List<String> badges = new ArrayList<>();
        if (disc) badges.add("Disc");
        for (String[][] group : BADGES) {
            for (String[] b : group) {
                if (has(b[1], all)) {
                    badges.add(b[0]);
                    break;
                }
            }
        }
        return badges;
    }

    // Torrentio marks audio languages with country flags (🇬🇧 for English); no flags = an English release.
    static List<String> languagesOf(String line) {
        Set<String> codes = new LinkedHashSet<>();
        int[] cp = new int[line.codePointCount(0, line.length())]; // not codePoints(): Android 6 has no String streams
        for (int i = 0, j = 0; j < cp.length; i += Character.charCount(cp[j++])) cp[j] = line.codePointAt(i);
        for (int i = 0; i + 1 < cp.length; i++) {
            if (cp[i] < 0x1F1E6 || cp[i] > 0x1F1FF || cp[i + 1] < 0x1F1E6 || cp[i + 1] > 0x1F1FF) continue;
            String code = "" + (char) (cp[i] - 0x1F1A5) + (char) (cp[i + 1] - 0x1F1A5);
            codes.add(code.equals("GB") ? "EN" : code);
            i++;
        }
        return codes.isEmpty() ? List.of("EN") : new ArrayList<>(codes);
    }

    private static final Pattern SIZE = Pattern.compile("💾\\s*(([\\d.]+)\\s*([KMGT])B)");
    private static final Pattern SEEDERS = Pattern.compile("👤\\s*(\\d+)");
    private static final Pattern TRACKER = Pattern.compile("⚙️?\\s*(.+)");

    // Torrentio's streams as the worker's rows (sources(), minus zamunda): title is "<torrent name>\n[<file>\n]👤 <seeders>
    // 💾 <size> ⚙️ <tracker>[\n<language flags>]". Each release once.
    static List<Entry> entries(JSONArray streams) {
        Map<String, Entry> out = new LinkedHashMap<>();
        for (int i = 0; i < streams.length(); i++) {
            JSONObject st = streams.optJSONObject(i);
            if (st == null) continue;
            String url = text(st, "url");
            if (!url.startsWith("http")) url = "";
            String hash = hashOf(st);
            if (hash.isEmpty()) continue; // the plugin drops what has no hash
            String[] lines = text(st, "title").split("\n", -1);
            int at = -1;
            for (int j = 0; j < lines.length && at < 0; j++) if (lines[j].contains("👤")) at = j;
            String stats = at >= 0 ? lines[at] : "";
            Matcher size = SIZE.matcher(stats), seeders = SEEDERS.matcher(stats), tracker = TRACKER.matcher(stats);
            String filename = text(st.optJSONObject("behaviorHints"), "filename");
            int idx = st.optInt("fileIdx", -1);
            Entry had = out.get(hash);
            if (had != null) { // a pack in several streams: the first keeps its own, later ones only fill what it lacks
                out.put(hash, new Entry(hash, had.fileIdx() >= 0 ? had.fileIdx() : idx, had.title(), had.badges(), had.size(),
                    had.seeders(), had.tracker(), had.languages(), had.bytes(), had.disc(),
                    had.filename().isEmpty() ? filename : had.filename(), had.direct().isEmpty() ? url : had.direct(), had.raw(), had.extra()));
                continue;
            }
            String all = text(st, "name") + " " + lines[0] + " " + filename;
            double bytes = 0;
            if (size.find()) {
                try {
                    bytes = Double.parseDouble(size.group(2)) * Math.pow(1000, "KMGT".indexOf(size.group(3)) + 1);
                } catch (NumberFormatException e) {
                    bytes = 0;
                }
            }
            boolean disc = isDisc(all, bytes, filename);
            List<String> badges = badges(all, disc);
            List<String> langs = new ArrayList<>(languagesOf(at >= 0 && at + 1 < lines.length ? lines[at + 1] : ""));
            langs.remove("BG"); // only zamunda's mean Bulgarian audio (the worker's flagged)
            int seeds = 0;
            if (seeders.find()) {
                try {
                    seeds = Integer.parseInt(seeders.group(1));
                } catch (NumberFormatException e) {
                    seeds = 0;
                }
            }
            out.put(hash, new Entry(hash, idx, lines[0], badges,
                size.reset().find() ? size.group(1) : "", seeds, tracker.find() ? tracker.group(1).trim() : "", langs, bytes, disc, filename, url, text(st, "title").isEmpty() ? text(st, "name") : text(st, "title"), ""));
        }
        return new ArrayList<>(out.values());
    }

    // Comet (a Stremio addon like Torrentio; the owner's call, 2026-12-09: the plugin doesn't ask it) takes its settings
    // as a base64 JSON config in its path: the user's key of his service, or none ("": plain torrents with infoHash, played
    // as a magnet, as Torrentio's without a key). As the owner's own Comet link has them, but 50 releases a resolution:
    // unbounded, a film is ~1500 releases (2 MB of JSON) on a 1.7 GB stick.
    static String cometConfig(String service, String key) {
        try {
            JSONArray debrid = key.isEmpty() ? new JSONArray()
                : new JSONArray().put(new JSONObject().put("service", service).put("apiKey", key));
            JSONObject c = new JSONObject().put("maxResultsPerResolution", 50).put("maxSize", 0).put("cachedOnly", false)
                .put("removeTrash", true).put("deduplicateStreams", true).put("enableTorrent", key.isEmpty())
                .put("debridServices", debrid)
                .put("languages", new JSONObject().put("required", new JSONArray()).put("allowed", new JSONArray().put("en").put("ru"))
                    .put("exclude", new JSONArray()).put("preferred", new JSONArray().put("ru")));
            return base64(c.toString().getBytes("UTF-8"));
        } catch (JSONException | IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // java.util.Base64 came with Android 8, and android.util's is not on the Mac for the tests
    static String base64(byte[] b) {
        String abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < b.length; i += 3) {
            int n = (b[i] & 255) << 16 | (i + 1 < b.length ? (b[i + 1] & 255) << 8 : 0) | (i + 2 < b.length ? b[i + 2] & 255 : 0);
            out.append(abc.charAt(n >> 18)).append(abc.charAt(n >> 12 & 63))
                .append(i + 1 < b.length ? abc.charAt(n >> 6 & 63) : '=').append(i + 2 < b.length ? abc.charAt(n & 63) : '=');
        }
        return out.toString();
    }

    private static final Pattern VIDEO = Pattern.compile("\\.(mkv|mp4|m4v|avi|mov|webm|ts|m2ts|wmv)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMET_STATS = Pattern.compile("💾\\s*([\\d.]+\\s*[KMGT]B)(?:\\s*🔎\\s*(.*))?");

    // Comet's streams as Torrentio's for entries(): its description "📄 <file>\n[📹 …\n⭐ …\n]💾 <size> 🔎 <tracker>[\n<flags>]"
    // becomes "<file>\n👤 0 💾 <size> ⚙️ <tracker>\n<flags>\n<the rest>" (Comet gives no seeders). An uncached release
    // ([TB⬇️]) loses its link: the service's own check and download play it, as a parser's row.
    static List<Entry> cometEntries(JSONArray streams) throws JSONException {
        for (int i = 0; i < streams.length(); i++) {
            JSONObject st = streams.optJSONObject(i);
            if (st == null) continue;
            String[] d = text(st, "description").split("\n");
            String size = "", tracker = "", flags = "", rest = "";
            for (int j = 1; j < d.length; j++) {
                Matcher m = COMET_STATS.matcher(d[j]);
                if (m.find()) {
                    size = m.group(1);
                    tracker = m.group(2) == null ? "" : m.group(2).trim();
                } else if (d[j].startsWith("📹") || d[j].startsWith("⭐")) rest += "\n" + d[j];
                else flags = d[j];
            }
            st.put("title", d[0].replaceFirst("^📄\\s*", "")
                + "\n👤 0 💾 " + size + " ⚙️ " + tracker + "\n" + flags + rest);
            if (text(st, "name").contains("⬇")) st.remove("url");
            // without a key its "filename" is the release's title: no file's name, and over Torrentio's real one it made
            // DDD's start address match nothing, so a pack began at its first episode
            JSONObject hints = st.optJSONObject("behaviorHints");
            if (hints != null && !VIDEO.matcher(text(hints, "filename")).find()) hints.remove("filename");
        }
        return entries(streams);
    }

    // ---- the parsers (the plugin's searchParsers/normalizeParserResults, ~1003 and ~1200)

    private static final Pattern BTIH = Pattern.compile("(?i)xt=urn:btih:([^&]+)");

    // The plugin's Utils.btihFromMagnetOrFields: the hash field (hex or base32), else the magnet's btih. "" when none.
    static String btih(JSONObject o) {
        for (String f : new String[] {"InfoHash", "infoHash", "Hash", "hash"}) {
            String h = norm(text(o, f));
            if (!h.isEmpty()) return h;
        }
        for (String f : new String[] {"MagnetUri", "magnet", "magnetUri"}) {
            Matcher m = BTIH.matcher(text(o, f).replace("%3A", ":"));
            if (m.find()) {
                String h = norm(m.group(1));
                if (!h.isEmpty()) return h;
            }
        }
        return "";
    }

    private static String norm(String raw) {
        String s = raw.trim();
        if (HEX.matcher(s.toLowerCase(Locale.ROOT)).matches()) return s.toLowerCase(Locale.ROOT);
        String up = s.toUpperCase(Locale.ROOT);
        if (!up.matches("[A-Z2-7]{32}")) return "";
        StringBuilder bits = new StringBuilder(), hex = new StringBuilder();
        for (char c : up.toCharArray()) bits.append(String.format("%5s", Integer.toBinaryString("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c))).replace(' ', '0'));
        for (int i = 0; i + 4 <= bits.length(); i += 4) hex.append(Integer.toHexString(Integer.parseInt(bits.substring(i, i + 4), 2)));
        return hex.substring(0, 40);
    }

    // The plugin's Utils.formatBytes.
    static String bytes(double b) {
        if (b <= 0) return "0 B";
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        int i = Math.min((int) Math.floor(Math.log(b) / Math.log(1024)), units.length - 1);
        return String.format(Locale.ROOT, "%.2f %s", b / Math.pow(1024, i), units[i]);
    }

    // What a parser row keeps for the list: bytes, peers, publish date, info.quality/videotype/voices and the ffprobe fields
    // the tags read. "" never: a row of a parser always has it.
    private static String extra(JSONObject o, double bytes) throws JSONException {
        JSONObject info = o.optJSONObject("info");
        JSONArray probe = new JSONArray(), src = o.optJSONArray("ffprobe");
        for (int i = 0; src != null && i < src.length(); i++) {
            JSONObject s = src.optJSONObject(i);
            if (s == null) continue;
            JSONObject t = new JSONObject();
            for (String k : new String[] {"codec_type", "codec_name", "channels", "width", "height", "pix_fmt"}) if (s.has(k) && !s.isNull(k)) t.put(k, s.get(k));
            JSONObject tags = s.optJSONObject("tags");
            String lang = tags == null ? "" : text(tags, "language").isEmpty() ? text(tags, "LANGUAGE") : text(tags, "language");
            if (!lang.isEmpty()) t.put("tags", new JSONObject().put("language", lang));
            probe.put(t);
        }
        JSONArray voices = new JSONArray();
        JSONArray vs = info == null ? null : info.optJSONArray("voices");
        for (int i = 0; vs != null && i < vs.length(); i++) if (!vs.isNull(i)) voices.put(vs.optString(i));
        return new JSONObject().put("bytes", bytes).put("peers", Math.max(o.optInt("Peers"), o.optInt("Leechers"))) // plugin: Peers || Leechers
            .put("date", text(o, "PublishDate")).put("quality", text(info, "quality")).put("type", text(info, "videotype"))
            .put("voices", voices).put("probe", probe).toString();
    }

    // A parser's Results as rows: each hash once (the first), the ones with no hash dropped. Plugin: Title is shown as is.
    static List<Entry> parserEntries(JSONArray results) throws JSONException {
        return parserEntries(results, List.<String>of(), 0);
    }

    // names: the title's own names (TMDB's original and English; none: every row kept); season: an episode's (0: a film).
    static List<Entry> parserEntries(JSONArray results, List<String> names, int season) throws JSONException {
        Map<String, Entry> out = new LinkedHashMap<>();
        for (int i = 0; i < results.length(); i++) {
            JSONObject o = results.optJSONObject(i);
            if (o != null && !ofThis(o, names, season)) continue;
            String hash = o == null ? "" : btih(o);
            if (hash.isEmpty() || out.containsKey(hash)) continue;
            String title = text(o, "Title");
            double bytes = o.optDouble("Size", 0);
            if (Double.isNaN(bytes)) bytes = 0;
            boolean disc = isDisc(title, bytes, "");
            out.put(hash, new Entry(hash, -1, title.isEmpty() ? "No title" : title, badges(title, disc), bytes(bytes), o.optInt("Seeders", 0),
                text(o, "Tracker"), List.<String>of(), bytes, disc, "", "", title, extra(o, bytes)));
        }
        return new ArrayList<>(out.values());
    }

    // A parser row of this title and season. MaxVol answers an IMDb id with a search by its Russian name (New Girl's
    // brought "Новенькая" of 2019 and 2026, and every season), which the plugin shows as it comes: kept only when its
    // name holds one of the title's names (as words), and when it says its seasons (info.seasons), the one asked for.
    static boolean ofThis(JSONObject o, List<String> names, int season) {
        JSONObject info = o.optJSONObject("info");
        JSONArray seasons = info == null ? null : info.optJSONArray("seasons");
        if (season > 0 && seasons != null && seasons.length() > 0) {
            boolean has = false;
            for (int i = 0; i < seasons.length(); i++) has |= seasons.optInt(i) == season;
            if (!has) return false;
        }
        if (names.isEmpty()) return true;
        String title = " " + words(text(o, "Title") + " " + (info == null ? "" : text(info, "originalname"))) + " ";
        for (String n : names) if (!words(n).isEmpty() && title.contains(" " + words(n) + " ")) return true;
        return false;
    }

    // lower case, accents dropped, anything but letters and digits one space (the worker's latinWords, any script)
    static String words(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
            .replaceAll("['’]", "").replace("&", " and ").replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    // The plugin's searchPublicTrackers merge: the parser's rows, Torrentio's added; on a hash both have, the parser's row
    // takes Torrentio's link, file index and file name (the only one that can play at once).
    static List<Entry> merge(List<Entry> parser, List<Entry> tio) {
        Map<String, Entry> out = new LinkedHashMap<>();
        for (Entry e : parser) out.put(e.hash(), e);
        for (Entry t : tio) {
            Entry p = out.get(t.hash());
            out.put(t.hash(), p == null ? t : new Entry(p.hash(), t.fileIdx() >= 0 ? t.fileIdx() : p.fileIdx(), p.title(), p.badges(),
                p.size(), p.seeders(), p.tracker(), p.languages(), p.bytes(), p.disc(), t.filename().isEmpty() ? p.filename() : t.filename(),
                t.direct().isEmpty() ? p.direct() : t.direct(), p.raw(), p.extra()));
        }
        return new ArrayList<>(out.values());
    }

    // One row per release (the owner's call, 2026-12-09): the same file and size under another hash (Torrentio's and
    // Comet's copies of it from other trackers) is a duplicate; the one with a link to play at once is kept, else the first.
    static List<Entry> dedupe(List<Entry> all) {
        Map<String, Entry> out = new LinkedHashMap<>();
        for (Entry e : all) {
            String name = (e.filename().isEmpty() ? e.title() : e.filename()).toLowerCase(Locale.ROOT);
            String k = e.bytes() > 0 ? name + "|" + Math.round(e.bytes() / 1e8) : e.hash(); // 0.1 GB: Comet rounds to it
            Entry had = out.get(k);
            if (had == null || had.direct().isEmpty() && !e.direct().isEmpty()) out.put(k, e);
        }
        return new ArrayList<>(out.values());
    }

    // The parsers' Query: the IMDb id when there is one, else "<name> <year>" (searchParsers' qsCommon).
    static String parserQuery(String imdb, String name, String year) {
        return imdb.startsWith("tt") ? imdb : (name + " " + year).trim();
    }

    // ---- what the list shows of a row

    // A row for the app: what its name, and a parser's own fields, say of it, as the plugin's toViewItem (~2245) computes them
    // (the app's SourceFilter.row before the search was a plugin). episode: the one asked for, 0 a film's.
    static Releases.Release shown(Entry e, int episode) {
        JSONObject x;
        try {
            x = e.extra().isEmpty() ? new JSONObject() : new JSONObject(e.extra());
        } catch (JSONException bad) {
            x = new JSONObject();
        }
        JSONArray probe = x.optJSONArray("probe") == null ? new JSONArray() : x.optJSONArray("probe");
        List<String> voices = new ArrayList<>();
        JSONArray vs = x.optJSONArray("voices");
        for (int i = 0; vs != null && i < vs.length(); i++) if (!vs.optString(i).isEmpty()) voices.add(vs.optString(i));
        // what the tags are read from: the plugin reads Torrentio's title, else the name the row shows
        String tagged = !e.raw().isEmpty() ? e.raw() : e.filename().isEmpty() ? e.title() : e.filename();
        ReleaseTags.Tags t = ReleaseTags.parse(tagged, probe, x.optString("type", ""), voices);
        List<String> audioCodecs = new ArrayList<>();
        String videoCodec = t.codec();
        for (int i = 0; i < probe.length(); i++) {
            JSONObject st = probe.optJSONObject(i);
            if (st == null) continue;
            if (st.optString("codec_type").equals("audio") && !st.optString("codec_name").isEmpty()) {
                String c = st.optString("codec_name").toUpperCase(Locale.ROOT);
                if (!audioCodecs.contains(c)) audioCodecs.add(c);
            }
        }
        for (int i = 0; i < probe.length(); i++) { // plugin: video_codec = ffprobe's codec_name || the tag's
            JSONObject st = probe.optJSONObject(i);
            if (st != null && st.optString("codec_type").equals("video")) {
                if (!st.optString("codec_name").isEmpty()) videoCodec = st.optString("codec_name");
                break;
            }
        }
        Releases.Tags tags = new Releases.Tags(ReleaseTags.quality(tagged, x.optString("quality", "")), t.res(), t.hdr(), t.codec(), t.bit10(),
            t.source(), x.optString("type", "").toLowerCase(Locale.ROOT), t.audio(), t.voice(), t.sound(), t.subs(), t.studios(), videoCodec, audioCodecs,
            ReleaseTags.isPack(tagged));
        // bytes: a parser's are exact; Torrentio's are its "4.5 GB", which the app reads itself
        return new Releases.Release(e.hash(), e.fileIdx(), e.filename(), e.title(), e.size(), x.has("bytes") ? x.optDouble("bytes", 0) : 0, e.seeders(),
            x.optInt("peers", 0), e.tracker(), x.optString("date", ""), e.languages(), e.badges(), tags, lacksEpisode(e.title(), episode), !e.direct().isEmpty());
    }

    // ---- a release's name and the episodes it has

    private static final int ANY_CASE = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern NEXT_SEASON = Pattern.compile("s\\d{1,2}[\\s._]?e\\d{1,3}\\s*[-–]\\s*s\\d", ANY_CASE);
    private static final Pattern OTHER = Pattern.compile("(?:сезон|season|диск|disc|dvd|част)[a-zа-яё]*\\s*:?\\s*$", ANY_CASE); // «Сезоны: 1-3 из 5»
    private static final Pattern OTHER_AFTER = Pattern.compile("\\d*\\s*(?:сезон|season|диск|disc|dvd|част)", ANY_CASE);
    private static final Pattern[] RANGES = { // group 1 the first episode (may be empty), group 2 the last
        Pattern.compile("s\\d{1,2}[\\s._]?e(\\d{1,3})(?:\\s*[-–]\\s*e|[-–])(\\d{1,3})(?![\\da-zа-яё])", ANY_CASE),
        Pattern.compile("(\\d{1,3})\\s*[-–]\\s*(\\d{1,3})\\s*(?:сери[яий]\\s*)?(?:из|of)\\s*(?=\\d)", ANY_CASE),
        Pattern.compile("(?:серии|серия|эпизоды)\\s*:?\\s*(\\d{1,3})\\s*[-–]\\s*(\\d{1,3})(?!\\d)\\s*", ANY_CASE),
        Pattern.compile("\\[\\s*\\+()\\s*(\\d{1,3})\\s*серия\\s*\\]", ANY_CASE),
    };
    private static final Pattern SXXEYY = Pattern.compile("s\\d{1,2}[\\s._]?e(\\d{1,3})", ANY_CASE);
    private static final Pattern SECOND = Pattern.compile("[\\s._+&,-]*e\\d|\\s*[+&,]\\s*\\d{1,3}(?!\\d)", ANY_CASE);

    // The release's own name says it ends before this episode or is another single one (the plugin's lacksEpisode).
    // Anything unclear is not said: a release wrongly hidden is worse than one that fails to open.
    static boolean lacksEpisode(String name, int episode) {
        String title = name.split("\n", 2)[0];
        if (episode < 1 || NEXT_SEASON.matcher(title).find()) return false;
        int last = 0;
        for (Pattern range : RANGES) {
            Matcher m = range.matcher(title);
            while (m.find()) {
                if (OTHER.matcher(title.substring(0, m.start())).find() || OTHER_AFTER.matcher(title.substring(m.end())).lookingAt()) continue;
                int from = m.group(1).isEmpty() ? 0 : Integer.parseInt(m.group(1)), to = Integer.parseInt(m.group(2));
                if (to >= from) last = Math.max(last, to);
            }
        }
        if (last > 0) return last < episode;
        Matcher one = SXXEYY.matcher(title);
        if (!one.find()) return false;
        int only = Integer.parseInt(one.group(1)), end = one.end();
        return !one.find() && !SECOND.matcher(title.substring(end)).lookingAt() && only != episode;
    }

    // ---- one release's next episodes (the owner's call, 2026-12-16; the plugin has none): a group that puts each episode
    // out as its own torrent names them all alike but for the number, "[Cytox] … S03E09 1080p … x265" then "S03E10"

    private static final Pattern EPISODE_AT = Pattern.compile("(?i)\\bS(\\d{1,2})E\\d{1,4}\\b");

    // A release's name without its episode: the number, and an episode's own title up to the resolution
    // ("S03E09.Problems.Accumulate.1080p"), dropped, the season kept, separators folded; "" when it names no episode.
    static String release(String title) {
        Matcher m = EPISODE_AT.matcher(title);
        if (!m.find()) return "";
        String rest = title.substring(m.end()).replaceFirst("(?i)^.*?(?=\\b\\d{3,4}p\\b)", "");
        return (title.substring(0, m.start()) + " s" + Integer.parseInt(m.group(1)) + "e " + rest)
            .toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    // Among another episode's rows, the one of the same release as title; the most seeded of several; null when none.
    // Not by tracker: Cytox's S03E07 is on nekoBT, E08 and E09 on NyaaSi.
    static Entry sameRelease(List<Entry> rows, String title) {
        String want = release(title);
        if (want.isEmpty()) return null;
        Entry best = null;
        for (Entry e : rows) {
            if (release(e.title()).equals(want) && (best == null || e.seeders() > best.seeders())) best = e;
        }
        return best;
    }

    // Found releases are kept for the run by this: a repeat play asks only the episodes not found yet.
    static String memoryKey(String imdb, int season, String title) {
        return imdb + "|" + season + "|" + release(title);
    }

    /** An episode's row of the release, or null: it has none, or did not answer in time. */
    interface At {
        Entry at(int episode);
    }

    // One side's episodes from the chosen one out, in the order of `order`: while `at` finds the release. The chosen torrent's
    // own hash ends a side too (a two-episode release listed under its second).
    static Map<Integer, Entry> side(List<Integer> order, At at, String chosenHash) {
        Map<Integer, Entry> out = new LinkedHashMap<>();
        for (int n : order) {
            Entry e = at.at(n);
            if (e == null || e.hash().equalsIgnoreCase(chosenHash)) break;
            out.put(n, e);
        }
        return out;
    }

    // The episodes of `order` not in memory yet: the only ones Torrentio is asked about
    static List<Integer> unknown(List<Integer> order, Map<Integer, Entry> memory) {
        List<Integer> out = new ArrayList<>();
        for (int n : order) if (memory == null || !memory.containsKey(n)) out.add(n);
        return out;
    }

    // The episodes before this one, nearest first
    static List<Integer> before(int episode) {
        List<Integer> out = new ArrayList<>();
        for (int n = episode - 1; n >= 1; n--) out.add(n);
        return out;
    }

    // The episodes after this one up to the last aired
    static List<Integer> after(int episode, int lastAired) {
        List<Integer> out = new ArrayList<>();
        for (int n = episode + 1; n <= lastAired; n++) out.add(n);
        return out;
    }
}
