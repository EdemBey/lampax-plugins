package local.lampanative;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Map;

/** Alloha's site and CDN as its plugin meets them, for AllohaTest: each answer of the page signs addresses of its own. */
public final class FakeAlloha implements Plugin.App {
    public int pages; // how many times the page's addresses were asked for
    public boolean pageDown, pathDown;
    public int asked; // the page itself
    public int pageCode = 200;
    private int alive; // the oldest addresses the CDN still takes

    public FakeAlloha() {
        Plugin.app = this;
    }

    public void expire() {
        alive = pages + 1;
    }

    @Override
    public Plugin.Answer ask(String method, String url, Map<String, String> headers, byte[] body, int readMs, boolean browser) throws IOException {
        if (url.startsWith("https://cdn.userplay.live/")) {
            String[] path = url.substring(8).split("/");
            if (!"Bearer guard".equals(headers.get("Authorizations"))) return answer(403, "", "origin_mismatch");
            if (Integer.parseInt(path[1]) < alive) return answer(403, "", "token_decrypt");
            if (pathDown && path[2].equals("list.m3u8")) throw new IOException("no network");
            return answer(200, path[2].equals("list.m3u8") ? "#EXTM3U\n#EXTINF:6,\n1.m4s\n" : "video", "");
        }
        if (pageDown) throw new IOException("no network");
        if (url.contains("/?token_movie=")) {
            asked++;
            if (pageCode != 200) return answer(pageCode, "<html>", "");
            return answer(200, "<meta name=\"viewporti\" content=\"abc\">fileList = JSON.parse('{\"active\":{\"id\":5}}');", "");
        }
        if (url.contains("/bnsi/")) {
            return answer(200, "{\"pnr\":\"wss://x/ws\",\"pnk\":\"k\",\"hlsSource\":[{\"label\":\"ru\",\"default\":true,\"quality\":"
                + "{\"720\":\"https://cdn.userplay.live/" + ++pages + "/list.m3u8\"}},{\"label\":\"en\",\"quality\":"
                + "{\"720\":\"https://cdn.userplay.live/" + pages + "/en.m3u8\"}}]}", "");
        }
        return answer(200, "{\"token\":\"guard\"}", ""); // /sarn, /vorf, /events
    }

    private static Plugin.Answer answer(int code, String body, String vd) {
        return new Plugin.Answer(code, Map.of("x-vd", vd), new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }

    @Override
    public Plugin.Socket socket(String url, Map<String, String> headers, Plugin.Heard to) {
        to.text(null, "{\"type\":\"config_update\",\"edge_hash\":\"e\"}");
        return new Plugin.Socket() {
            @Override
            public boolean send(String text) {
                return true;
            }

            @Override
            public void close() {
            }

            @Override
            public void cancel() {
            }
        };
    }

    @Override
    public String players(String query) {
        return "";
    }

    @Override
    public String quality(String source, Collection<String> labels) {
        return null;
    }

    @Override
    public String local(String plugin, String path) {
        return "http://127.0.0.1:1" + path;
    }
}
