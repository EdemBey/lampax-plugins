package lampax.alloha;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The bits of the WHATWG URL and of JavaScript that alloha.mjs's routes lean on (new URL, encodeURIComponent, Number), so a
 * route decides what Node's did: the app's own Web, the part Alloha uses.
 */
final class Web {
    private Web() {}

    // By charset name: the Charset overloads came with Android 13.
    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e); // UTF-8 is always there
        }
    }

    static String dec(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    // encodeURIComponent: a space is %20, not a plus (a '+' in a signed url is its own).
    static String encode(String s) {
        return enc(s).replace("+", "%20");
    }

    // shortcut: http(s) only and no IDNA/IPv4 forms; every host the helper accepts is a plain ASCII name.
    record Url(String scheme, String userinfo, String host, String port, String path, String search, String hash) {
        // What an href starts with, credentials included.
        String prefix() {
            return scheme + "://" + (userinfo.isEmpty() ? "" : userinfo + "@") + host + (port.isEmpty() ? "" : ":" + port);
        }

        String href() {
            return prefix() + path + search + hash;
        }
    }

    private static final Pattern SCHEME = Pattern.compile("^([A-Za-z][A-Za-z0-9+.-]*):");

    // new URL(s) for an http(s) address; null where it throws (or names another scheme).
    static Url parse(String input) {
        String s = input.strip();
        java.util.regex.Matcher m = SCHEME.matcher(s);
        if (!m.find()) return null;
        String scheme = m.group(1).toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) return null;
        String rest = s.substring(m.end());
        int i = 0;
        while (i < rest.length() && (rest.charAt(i) == '/' || rest.charAt(i) == '\\')) i++;
        rest = rest.substring(i);
        String hash = "";
        int h = rest.indexOf('#');
        if (h >= 0) {
            hash = rest.length() - h > 1 ? rest.substring(h) : "";
            rest = rest.substring(0, h);
        }
        String query = "";
        int q = rest.indexOf('?');
        if (q >= 0) {
            query = rest.substring(q + 1);
            rest = rest.substring(0, q);
        }
        int end = 0;
        while (end < rest.length() && rest.charAt(end) != '/' && rest.charAt(end) != '\\') end++;
        String authority = rest.substring(0, end);
        String path = rest.substring(end).replace('\\', '/');
        int at = authority.lastIndexOf('@');
        String userinfo = at < 0 ? "" : authority.substring(0, at);
        String hostport = authority.substring(at + 1);
        String host = hostport;
        String port = "";
        if (hostport.startsWith("[")) {
            int close = hostport.indexOf(']');
            if (close < 0) return null;
            host = hostport.substring(0, close + 1);
            String after = hostport.substring(close + 1);
            if (!after.isEmpty() && !after.startsWith(":")) return null;
            port = after.isEmpty() ? "" : after.substring(1);
        } else {
            int colon = hostport.lastIndexOf(':');
            if (colon >= 0) {
                host = hostport.substring(0, colon);
                port = hostport.substring(colon + 1);
            }
            String decoded = decodeComponent(host);
            if (decoded == null) return null;
            host = decoded.toLowerCase(Locale.ROOT);
            for (char c : host.toCharArray()) {
                if (c <= ' ' || "#%/:<>?@[\\]^|".indexOf(c) >= 0 || c == 0x7f) return null;
            }
        }
        if (host.isEmpty()) return null;
        if (!port.isEmpty()) {
            if (!port.matches("\\d{1,5}") || Integer.parseInt(port) > 65535) return null;
            port = String.valueOf(Integer.parseInt(port));
            if (port.equals(scheme.equals("https") ? "443" : "80")) port = "";
        }
        return new Url(scheme, userinfo, host, port, encodeSet(dots(path.isEmpty() ? "/" : path), " \"<>`{}"),
            query.isEmpty() ? "" : "?" + encodeSet(query, " \"<>'"), hash);
    }

    // "." and ".." segments, also in their %2e spellings.
    private static String dots(String path) {
        List<String> out = new ArrayList<>();
        String[] parts = path.split("/", -1);
        for (int i = 1; i < parts.length; i++) {
            String p = parts[i].toLowerCase(Locale.ROOT);
            boolean last = i == parts.length - 1;
            if (p.equals(".") || p.equals("%2e")) {
                if (last) out.add("");
            } else if (p.equals("..") || p.equals(".%2e") || p.equals("%2e.") || p.equals("%2e%2e")) {
                if (!out.isEmpty()) out.remove(out.size() - 1);
                if (last) out.add("");
            } else {
                out.add(parts[i]);
            }
        }
        return "/" + String.join("/", out);
    }

    private static String encodeSet(String s, String set) {
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (byte x : s.getBytes(StandardCharsets.UTF_8)) {
            int c = x & 0xff;
            if (c <= 0x20 || c >= 0x7f || set.indexOf(c) >= 0) b.append('%').append(String.format("%02X", c));
            else b.append((char) c);
        }
        return b.toString();
    }

    // decodeURIComponent: null where JavaScript throws (a bad escape, or bytes that are not UTF-8).
    static String decodeComponent(String s) {
        java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                int hi = i + 2 < s.length() ? Character.digit(s.charAt(i + 1), 16) : -1;
                int lo = hi >= 0 ? Character.digit(s.charAt(i + 2), 16) : -1;
                if (hi < 0 || lo < 0) return null;
                raw.write(hi * 16 + lo);
                i += 2;
                continue;
            }
            byte[] bytes = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            if (Character.isHighSurrogate(c) && i + 1 < s.length()) {
                bytes = s.substring(i, i + 2).getBytes(StandardCharsets.UTF_8);
                i++;
            }
            raw.write(bytes, 0, bytes.length);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static final Pattern DECIMAL = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");

    // Number(s): NaN where JavaScript gives it.
    static double number(String s) {
        String t = jsTrim(s);
        if (t.isEmpty()) return 0;
        if (t.matches("0[xX][0-9a-fA-F]+")) return Long.parseLong(t.substring(2), 16);
        if (t.matches("0[bB][01]+")) return Long.parseLong(t.substring(2), 2);
        if (t.matches("0[oO][0-7]+")) return Long.parseLong(t.substring(2), 8);
        if (t.matches("[+-]?Infinity")) return t.startsWith("-") ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        return DECIMAL.matcher(t).matches() ? Double.parseDouble(t) : Double.NaN;
    }

    // String.prototype.trim: white space and line terminators, the no-break space and the BOM among them.
    private static String jsTrim(String s) {
        int a = 0, b = s.length();
        while (a < b && space(s.charAt(a))) a++;
        while (b > a && space(s.charAt(b - 1))) b--;
        return s.substring(a, b);
    }

    private static boolean space(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '﻿';
    }
}
