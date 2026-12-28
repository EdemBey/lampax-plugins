package lampax.hdrezka;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import local.lampanative.Plugin;

/**
 * The pure part of HDrezka: the cases RezkaSiteTest had in the app, against the plugin's Site, and those of what Rezka parsed (the
 * playlist, the voices, the junk in the CDN's base64).
 */
final class HdrezkaTest {
    private static final String S = Site.SITE;

    // The search page's href is third-party text: only https rezka.ag (and hdrezka.ag), no port, subdomains too.
    private static void testPageHostGuards() {
        assert Site.page(S, "https://rezka.evil.com/x") == null;
        assert Site.page(S, "https://evil.com/") == null;
        assert Site.page(S, "//evil.com/x") == null;
        assert Site.page(S, "http://rezka.ag/x") == null;
        assert Site.page(S, "https://rezka.ag:8080/x") == null;
        assert Site.page(S, "https://rezka.ag@evil.com/x") == null;
        assert Site.page(S, "https://xrezka.ag/x") == null;
        assert Site.page(S, "https://hdrezka.ag/x") != null;
        assert Site.page(S, "https://m.rezka.ag/x") != null;
    }

    // The bug: an absolute href got the site put in front of it a second time. Absolute or relative, one site only.
    private static void testPageIsOneAbsoluteUrl() {
        assert "https://rezka.ag/films/1-a.html".equals(Site.page(S, "/films/1-a.html"));
        assert "https://rezka.ag/films/1-a.html".equals(Site.page(S, "https://rezka.ag/films/1-a.html"));
    }

    private static void testLoginForm() {
        assert "login_name=a+b&login_password=p%26w%3D%2B+%D0%BF&login_not_save=0".equals(Site.loginForm("a b", "p&w=+ \u043f"));
    }

    private static void testLoginAnswer() {
        assert Site.login("{\"success\":true}").ok();
        Site.Login no = Site.login("{\"success\":false,\"message\":\"Wrong\"}");
        assert !no.ok() && "Wrong".equals(no.message());
        assert !Site.login("<html>").ok();
    }

    private static void testCookieValues() {
        List<String> h = List.of("PHPSESSID=x; path=/", "dle_user_id=deleted; expires=Thu, 01-Jan-1970", "dle_user_id=77; path=/; HttpOnly",
            "dle_password=abc123; Max-Age=999", "other=dle_user_id=9");
        assert "77".equals(Site.cookieValue(h, "dle_user_id"));
        assert "abc123".equals(Site.cookieValue(h, "dle_password"));
        assert Site.cookieValue(List.of("dle_password=deleted"), "dle_password") == null;
        assert Site.cookieValue(h, "nope") == null;
    }

    private static void testAlreadySignedInIsSuccess() {
        assert Site.login("{\"success\":false,\"message\":\"\u0423\u0436\u0435 \u0430\u0432\u0442\u043e\u0440\u0438\u0437\u043e\u0432\u0430\u043d \u043d\u0430 \u0441\u0430\u0439\u0442\u0435. \u041d\u0435\u043e\u0431\u0445\u043e\u0434\u0438\u043c\u043e \u043e\u0431\u043d\u043e\u0432\u0438\u0442\u044c \u0441\u0442\u0440\u0430\u043d\u0438\u0446\u0443!\"}").ok();
    }

    private static void testMergeCookies() {
        // every name kept, PHPSESSID out, attributes ignored, order stable, a changed value stays in place
        String jar = Site.mergeCookies("", List.of("PHPSESSID=s; path=/", "a=1; path=/; HttpOnly", "b=2", "junk"));
        assert "a=1; b=2".equals(jar);
        jar = Site.mergeCookies(jar, List.of("c=3", "a=9; Max-Age=5"));
        assert "a=9; b=2; c=3".equals(jar);
        // "deleted" removes; removing what isn't there is harmless
        assert "a=9; c=3".equals(Site.mergeCookies(jar, List.of("b=deleted; expires=Thu", "zz=deleted")));
        assert Site.mergeCookies(null, List.of()).isEmpty();
        assert Site.mergeCookies("x=1", List.of("x=deleted")).isEmpty();
    }

    private static void testCookieHeader() {
        assert "PHPSESSID=s; a=1; b=2".equals(Site.cookieHeader("s", "a=1; b=2"));
        assert "a=1".equals(Site.cookieHeader(null, "a=1"));
        assert "PHPSESSID=s".equals(Site.cookieHeader("s", null));
        assert Site.cookieHeader(null, "") == null;
    }

    private static void testSessionId() {
        String id = Site.sessionId(new java.util.Random(1));
        assert id.length() == 26 && id.matches("[0-9a-z]+");
    }

    private static void testProblemMarkers() {
        assert Site.LOGIN_NEEDED.equals(Site.problem("<form id=\"check-form\" class=\"check-form\" method=\"post\" action=\"/ajax/login/\">"));
        assert Site.LOGIN_NEEDED.equals(Site.problem("x<form id=\"loginForm\" action=\"/ajax/login/\" y"));
        String err = Site.problem("<div class=\"error-code\">Error <div>403</div> </div>\n<div class=\"error-title\">Forbidden</div>");
        assert err != null && err.contains("403") && err.contains("Forbidden");
        String anubis = Site.problem("<script id=\"anubis_challenge\" type=\"application/json\">");
        assert anubis != null && anubis.contains("Anubis");
        String blocked = Site.problem("<div class=\"b-player__restricted__block_message\">");
        assert Site.BLOCKED.equals(blocked) && !Site.blocked("<p>");
        assert Site.problem("<html>fine</html>") == null && Site.problem(null) == null;
    }

    private static void testVideoKey() {
        assert "/1/5/x.mp4".equals(Site.videoKey("https://h.ex/a:b:c/1/5/x.mp4"));
        assert "/p/v".equals(Site.videoKey("https://h.ex/a:b:c/p/v:hls:manifest.m3u8"));
        // no signed part: the link itself is the key
        assert "https://h.ex/p/v.mp4".equals(Site.videoKey("https://h.ex/p/v.mp4"));
    }

    private static String[] q(String label, String url) {
        return new String[] {label, url};
    }

    private static void testDropPremiumStubs() {
        List<String[]> in = List.of(
            q("360p", "https://h.ex/a:b:c/1/5/3/6/4/2/4/x.mp4"), // placeholder directory
            q("480p", "https://h.ex/a:b:c/v/real480.mp4"),
            q("720p", "https://h.ex/a:b:c/v/zrkms.MP4"), // placeholder file
            q("1080p", "https://h.ex/a:b:c/v/same.mp4"), q("1080p Ultra", "https://h.ex/a:b:c/v/same.mp4"), // one url, two labels
            q("1440p", "https://h.ex/a:b:c/v/ok1440.mp4"));
        List<String[]> out = Site.dropPremiumStubs(in);
        assert out.size() == 2 && out.get(0)[0].equals("480p") && out.get(1)[0].equals("1440p");
        // the same label twice on one url is not two labels
        assert Site.dropPremiumStubs(List.of(q("720p", "https://h.ex/a:b:c/v/r.mp4"), q("720p", "https://h.ex/a:b:c/v/r.mp4"))).size() == 2;
        // a link without a key is kept
        assert Site.dropPremiumStubs(new java.util.ArrayList<>(java.util.Collections.singleton(q("720p", "")))).size() == 1;
        assert Site.dropPremiumStubs(List.of()).isEmpty();
    }

    private static void testSubtitleList() {
        List<Plugin.Track> t = Site.subtitles("[Русский]https://a/ru.vtt,[English]//b/en.vtt or https://c/en.vtt,[x]http://insecure/x.vtt", false);
        assert t.size() == 3 && t.get(2).url().equals("https://insecure/x.vtt") && // 'full': http goes back to https
             t.get(0).label().equals("Русский") && t.get(1).url().equals("https://b/en.vtt") : t;
        assert Site.subtitles("false", false).isEmpty() && Site.subtitles(null, false).isEmpty();
        // prefer HTTP: the links go out as http://
        assert Site.subtitles("[A]//a/x.vtt,[B]https://b/y.vtt", true).get(1).url().equals("http://b/y.vtt");
    }

    private static void testRowRange() {
        assert Site.range(false, 0, 0, false).equals("360p ~ 1080p");
        assert Site.range(true, 0, 0, false).equals("360p ~ 1080p"); // the title's best not seen: the plain range
        assert Site.range(true, 2160, 0, false).equals("360p ~ 720p") && Site.range(true, 2160, 0, true).equals("360p ~ 1080p");
        assert Site.range(true, 2160, 1080, false).equals("360p ~ 1080p") && Site.range(true, 2160, 2160, false).equals("360p ~ 2160p");
        assert Site.range(true, 720, 2160, false).equals("360p ~ 720p");
        assert Site.accountBest(List.of("360p", "720p"), 2) == 0; // nothing dropped: says nothing
        assert Site.accountBest(List.of("360p", "720p"), 4) == 720;
        assert Site.accountBest(List.of("720p", "1080p Ultra"), 3) == 1080;
        assert Site.accountBest(List.of("720p", "4K"), 3) == 2160;
    }

    private static void testCookiesGoToRezkaAgOnly() {
        assert Site.own(S, "https://rezka.ag/films/x.html") && Site.own(S, "https://m.rezka.ag/a");
        assert !Site.own(S, "https://hdrezka.ag/a") && !Site.own(S, "https://evilrezka.ag/a")
            && !Site.own(S, "https://rezka.ag.evil.com/a") && !Site.own(S, "x y");
    }

    private static String live(String link, String title, String orig, int year) {
        return "<li><a href=\"https://rezka.ag/films/" + link + ".html\"><span class=\"enty\">" + title + "</span> (" + orig
            + (orig.isEmpty() ? "" : ", ") + year + ") <span class=\"rating\"><i class=\"b-icon\"></i>6.1</span></a></li>";
    }

    private static void testLiveCardsAreParsed() {
        List<Site.Card> c = Site.liveCards(S, live("a-1", "Street Fighter", "Street Fighter", 1994) + "\n<li><a href=\"https://evil.com/x\">x</a></li>");
        assert c.size() == 1 && c.get(0).title().equals("Street Fighter") && c.get(0).orig().equals("Street Fighter") && c.get(0).year() == 1994 : c;
        List<Site.Card> f = Site.fullCards(S, "<div class=\"b-content__inline_item-link\"><a href=\"/films/b-2.html\">Street Fighter</a><div>2026, USA, action</div></div>");
        assert f.size() == 1 && f.get(0).year() == 2026 && f.get(0).link().equals("https://rezka.ag/films/b-2.html");
    }

    // The bug: two films of one name, the card is the 2026 one.
    private static void testNarrowTakesTheCardsYear() {
        List<Site.Card> c = Site.liveCards(S, live("a-1", "Street Fighter", "Street Fighter", 1994) + live("b-2", "Street Fighter", "Street Fighter", 2026));
        Site.Narrowed n = Site.narrow(c, List.of("Street Fighter"), "Street Fighter", 2026);
        assert n.taken() != null && n.taken().year() == 2026 : n;
        // only the old film, no id proof: not sure, so the ids decide (and none: no page)
        Site.Narrowed old = Site.narrow(c.subList(0, 1), List.of("Street Fighter"), "Street Fighter", 2026);
        assert old.taken() == null && old.cards().size() == 1;
        // no year on the card: two stay, none taken
        assert Site.narrow(c, List.of("Street Fighter"), "Street Fighter", 0).taken() == null;
        // a name that only contains the title is not equal: not sure
        assert Site.narrow(Site.liveCards(S, live("c-3", "Street Fighter II", "", 2026)), List.of(), "Street Fighter", 2026).taken() == null;
    }

    private static void testPageIdsAndMatch() {
        String kp = Base64.getEncoder().encodeToString("https%3A%2F%2Fwww.kinopoisk.ru%2Ffilm%2F4300%2F".getBytes(StandardCharsets.UTF_8));
        String im = Base64.getEncoder().encodeToString("https%3A%2F%2Fwww.imdb.com%2Ftitle%2Ftt123%2F".getBytes(StandardCharsets.UTF_8));
        Site.Ids ids = Site.pageIds("<a href=\"/help/" + kp + "/\">k</a><a href=\"/help/" + im + "/\">i</a>");
        assert ids.kp().equals("4300") && ids.imdb().equals("tt123") : ids;
        assert Site.sameIds(ids, "", "4300") && Site.sameIds(ids, "tt123", "") && !Site.sameIds(ids, "tt9", "5") && !Site.sameIds(ids, "", "");
        assert Site.near(List.of(new Site.Card("l", "t", "", 1994), new Site.Card("m", "t", "", 2027)), 2026).size() == 1;
    }

    // A card named like an alternative title, not like the single original, is taken.
    private static void testNarrowByAnAlternativeTitle() {
        List<Site.Card> c = Site.liveCards(S, live("a-1", "Вымысел", "Made Up", 2010));
        assert Site.narrow(c, List.of("Nope"), "Нет", 2010).taken() == null;
        assert Site.narrow(c, List.of("Nope", "Made Up"), "Нет", 2010).taken() != null;
    }

    // dddKey: a series' episode and a film key as the plugin joins them, from the CDN call the row holds.
    private static void testItemKey() {
        String base = "https://rezka.ag/ajax/get_cdn_series/?id=1234&translator_id=56";
        assert Site.itemKey(base + "&season=2&episode=7&favs=x&action=get_stream").equals("rezka:1234:56:2:7");
        assert Site.itemKey(base + "&is_camrip=0&is_ads=0&is_director=1&favs=x&action=get_movie").equals("rezka:1234:56:1");
        assert Site.itemKey(base + "&is_camrip=0&is_director=&action=get_movie").equals("rezka:1234:56:0");
        assert Site.itemKey("https://rezka.ag/").isEmpty() && Site.itemKey(null).isEmpty();
    }

    // The list the plugin shows when no page is sure: a line a card (the link is the key), "Show more" while the site has a next page.
    private static void testCandidatesAndNextPage() {
        List<Site.Card> c = List.of(new Site.Card("https://rezka.ag/films/a-1.html", "Фильм", "Film", 2014), new Site.Card("https://rezka.ag/films/b-2.html", "Другой", "", 0));
        List<Plugin.Choice> l = Site.candidates(c);
        assert l.size() == 2 && l.get(0).id().equals("https://rezka.ag/films/a-1.html") && l.get(0).title().equals("Фильм")
            && l.get(0).original().equals("Film") && l.get(0).year().equals("2014") && l.get(1).year().isEmpty();
        assert Site.haveNext("<div><a href=\"/search/?page=2\">\n <span class=\"b-navigation__next\"></span></a></div>");
        assert !Site.haveNext("<div><a href=\"/x\"><span class=\"b-navigation__prev\"></span></a></div>");
    }

    // A voice's own tabs carry its own ids; a voice without the season's episode is not offered.
    private static void testVoiceTabs() {
        List<Site.Tab> own = Site.tabs("<ul><li class=\"b-simple_episode__item active\" data-id=\"7\" data-season_id=\"1\" data-episode_id=\"151\">Серия 151</li>"
            + "<li class=\"b-simple_episode__item\" data-season_id=\"2\" data-episode_id=\"3\">Серия 3</li><li class=\"b-simple_episode__item\" data-season_id=\"1\" data-episode_id=\"\">Серия 9</li></ul>");
        assert own.size() == 2 && own.get(0).episode().equals("151") && own.get(0).number().equals("151");
        assert Site.tab(own, "1", "151").episode().equals("151") && Site.tab(own, "2", "3").season().equals("2");
        assert Site.tab(own, "1", "1") == null && Site.tab(own, "1", "9") == null && Site.tab(null, "1", "151") == null;
        assert Site.tabs(null).isEmpty();
    }

    private static void testMirror() {
        assert Site.mirror("").equals(Site.SITE) && Site.mirror("a.kvk.zone").equals(Site.SITE);
        assert Site.mirror("mirror.example/").equals("https://mirror.example") && Site.mirror("http://m.example").equals("http://m.example");
    }

    private static void testTitleBestKeepsTheNewest300() {
        String all = "";
        for (int i = 1; i <= 301; i++) all = Site.saveTitle(all, String.valueOf(i), 1080);
        assert Site.titleBest(all, "1") == 0 && Site.titleBest(all, "301") == 1080 && Site.titleBest(all, "2") == 1080;
        assert Site.saveTitle(all, "5", 0).equals(all) && Site.saveTitle(all, "301", 1080).equals(all);
        assert Site.offered(List.of("360p", "<span>1080p Ultra<img></span>", "4K")) == 2160 && Site.offered(List.of("2K", "720p")) == 1440;
    }

    private static void testProxyStream() {
        String u = "https://stream.voidboost.cc/a/b.m3u8";
        assert Site.proxyStream(u, true, false, "prx2-ams.ukrtelcdn.net").equals("https://prx2-ams.ukrtelcdn.net/a/b.m3u8");
        assert Site.proxyStream(u, false, true, "x").equals("https://femeretes.org/a/b.m3u8");
        assert Site.proxyStream(u, false, false, "x").equals(u) && Site.proxyStream("https://other.org/a", true, true, "x").equals("https://other.org/a");
    }

    private static void testParts() {
        String page = "<div class=\"b-post__partcontent_item\" data-url=\"https://rezka.ag/a.html\"><div class=\"td num\">2</div><div class=\"td title\"><a href=\"x\">Part &amp; Two</a></div></div>"
            + "<div class=\"b-post__partcontent_item current\"><div class=\"td num\">1</div><div class=\"td title\">Part One</div><div class=\"td rating\">8</div></div>";
        List<Site.Part> p = Site.parts(page);
        assert p.size() == 2 && p.get(0).num() == 1 && p.get(0).current() && p.get(0).link().isEmpty() && p.get(1).title().equals("Part & Two")
            && p.get(1).link().equals("https://rezka.ag/a.html") : p;
        assert Site.seasonIds("<ul id=\"simple-seasons-tabs\"><li class=\"b-simple_season__item\" data-tab_id=\"3\">S</li></ul>", "9").equals(List.of("3"));
        assert Site.seasonIds("<p>", "9").equals(List.of("9"));
    }

    // The challenge page's data, and a nonce whose hash starts with the asked zeros (checked by hashing it again).
    private static void testAnubisChallenge() throws Exception {
        String html = "<script id=\"anubis_challenge\" type=\"application/json\">{\"rules\":{\"difficulty\":3},\"challenge\":{\"id\":\"abc\",\"randomData\":\"xyz\"}}</script>"
            + "<script id=\"anubis_base_prefix\" type=\"application/json\">\"/pre\"</script>";
        Site.Challenge c = Site.challenge(html);
        assert c != null && c.id().equals("abc") && c.difficulty() == 3 && c.basePrefix().equals("/pre");
        assert Site.challenge("<html>") == null && Site.challenge("anubis_challenge") == null;
        Site.Solved s = Site.solve(c);
        byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(("xyz" + s.nonce()).getBytes(StandardCharsets.US_ASCII));
        StringBuilder hex = new StringBuilder();
        for (byte b : h) hex.append(String.format("%02x", b & 0xff));
        assert hex.toString().equals(s.hash()) && s.hash().startsWith("000");
        String url = Site.passUrl("https://rezka.ag/films/x.html", c, s);
        assert url.startsWith("https://rezka.ag/pre/.within.website/x/cmd/anubis/api/pass-challenge?id=abc&response=000") && url.contains("&redir=https%3A%2F%2Frezka.ag%2Ffilms%2Fx.html");
        assert Site.cookieFrom(List.of("techaro.lol-anubis-auth=;Max-Age=0", "techaro.lol-anubis-auth=t1; path=/"), "techaro.lol-anubis-auth").equals("techaro.lol-anubis-auth=t1");
        assert Site.storeAnubis("a=1; techaro.lol-anubis-auth-x=old", "techaro.lol-anubis-auth=new").equals("a=1; techaro.lol-anubis-auth=new");
    }

    // The CDN's base64 hides the playlist under junk: two characters off, the junk out, base64 of the text.
    private static void testDecode() {
        String list = "[360p]https://s.ex/a/360.mp4 or https://s.ex/a/360.m3u8,[1080p Ultra]https://s.ex/a/1080.mp4";
        String junk = "//_//" + Site.TRASH.get(0) + "//_//" + Site.TRASH.get(3);
        String b64 = Base64.getEncoder().encodeToString(list.getBytes(StandardCharsets.UTF_8));
        String hidden = "#h" + b64.substring(0, 10) + junk + b64.substring(10, 20) + "//_//" + Site.TRASH.get(4) + b64.substring(20);
        assert Site.decode(hidden).equals(list) : Site.decode(hidden);
        assert Site.decode("https://plain/url").equals("https://plain/url") && Site.decode(null) == null;
        assert Site.decode("#h!!!not base64").isEmpty() && Site.decode("#hA").isEmpty();
        // the junk is the base64 of its encodeURIComponent, as the app computed it
        String[] trash = {"$$!!@$$@^!@#$$@", "@@@@@!##!^^^", "####^!!##!@@", "^^^!@##!!##", "$$#!!@#!@##"};
        for (int i = 0; i < trash.length; i++) {
            StringBuilder out = new StringBuilder();
            for (byte b : trash[i].getBytes(StandardCharsets.UTF_8)) {
                int c = b & 0xff;
                if (Character.isLetterOrDigit(c) || "-_.!~*'()".indexOf(c) >= 0) out.append((char) c);
                else out.append(String.format("%%%02X", c));
            }
            assert Base64.getEncoder().encodeToString(out.toString().getBytes(StandardCharsets.ISO_8859_1)).equals(Site.TRASH.get(i)) : i;
        }
    }

    // base64 as java.util.Base64's strict decoder takes it, padding or not.
    private static void testBase64MatchesJava() {
        for (String s : new String[] {"", "a", "ab", "abc", "abcd", "Привет, мир!", "x".repeat(100), "\u0000\u00ff"}) {
            String e = Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
            assert new String(Site.base64(e), StandardCharsets.UTF_8).equals(s) : s;
            assert new String(Site.base64(e.replace("=", "")), StandardCharsets.UTF_8).equals(s) : s;
        }
        for (String bad : new String[] {"A", "AAAAA", "ab-d", "ab_d", "a b", "ab=d", "====", "A==="}) {
            boolean java;
            try {
                Base64.getDecoder().decode(bad.length() % 4 == 0 ? bad : bad + "=".repeat(4 - bad.length() % 4));
                java = true;
            } catch (IllegalArgumentException e) {
                java = false;
            }
            assert (Site.base64(bad) != null) == java : bad;
        }
    }

    private static void testPlaylistEntries() {
        String list = "[360p]https://s.ex/360.mp4 or https://s.ex/360.m3u8,[1080p Ultra]//s.ex/1080.mp4,[<i>4K</i>]ftp://x,junk,[720p]http://s.ex/720.m3u8";
        List<String[]> m3u8 = Site.entries(list, false, false);
        assert m3u8.size() == 3 && m3u8.get(0)[1].equals("https://s.ex/360.m3u8") && m3u8.get(1)[1].equals("https://s.ex/1080.mp4") : m3u8.size(); // ftp: and junk dropped
        assert m3u8.get(2)[1].equals("https://s.ex/720.m3u8"); // http goes back to https when HTTP is not preferred
        assert Site.entries(list, true, false).get(0)[1].equals("https://s.ex/360.mp4");
        assert Site.entries(list, false, true).get(1)[1].equals("http://s.ex/1080.mp4");
        assert Site.best(m3u8).equals("https://s.ex/1080.mp4") : Site.best(m3u8);
        assert Site.best(List.of()) == null;
        // an m3u8 before an mp4 of one quality
        assert Site.best(List.of(new String[] {"720p", "https://a/x.mp4"}, new String[] {"720p", "https://a/x.m3u8"})).endsWith(".m3u8");
        assert Site.quality("1080p Ultra") == 1080 && Site.quality("4K") == 4000 && Site.quality("x") == 0;
    }

    // Premium voices are marked on any copy of a voice and left out unless the setting shows them.
    private static void testVoices() {
        String page = "<ul id=\"translators-list\"><li title=\"Дубляж\" data-translator_id=\"1\" data-camrip=\"0\" data-ads=\"1\" data-director=\"0\">Дубляж</li>"
            + "<li data-translator_id=\"2\" class=\"b-prem_translator\">Premium <b>voice</b></li><li title=\"Дубляж\" data-translator_id=\"1\">Дубляж</li>"
            + "<li data-translator_id=\"3\">  Lostfilm \n</li></ul>";
        List<Site.Voice> v = Site.voices(page, false);
        assert v.size() == 2 && v.get(0).id().equals("1") && v.get(0).ads().equals("1") && v.get(1).name().equals("Lostfilm") : v;
        assert Site.voices(page, true).size() == 3 && Site.voices("<p>", false).isEmpty();
        assert Site.SERIES.matcher(".initCDNSeriesEvents(101, 2, 3, 4, {").find() && Site.MOVIE.matcher(".initCDNMoviesEvents(1, 2, 0, 1, 0, {").find();
    }

    // The answer's Set-Cookie lines, one a line, and the session, the account and Anubis' cookies read out of them.
    private static void testSetCookieLines() {
        List<String> c = Site.setCookies("PHPSESSID=s1; path=/\ndle_user_id=5; expires=Wed, 21 Oct 2026 07:28:00 GMT; Max-Age=99\n\ntecharo.lol-anubis-auth=t; path=/");
        assert c.size() == 3 && Site.cookieValue(c, "PHPSESSID").equals("s1") && Site.mergeCookies("", c).equals("dle_user_id=5; techaro.lol-anubis-auth=t") : c;
        assert Site.setCookies(null).isEmpty() && Site.setCookies("").isEmpty();
    }

    public static void main(String[] args) throws Exception {
        testPageHostGuards();
        testPageIsOneAbsoluteUrl();
        testLoginForm();
        testLoginAnswer();
        testCookieValues();
        testAlreadySignedInIsSuccess();
        testMergeCookies();
        testCookieHeader();
        testSessionId();
        testProblemMarkers();
        testVideoKey();
        testDropPremiumStubs();
        testSubtitleList();
        testRowRange();
        testCookiesGoToRezkaAgOnly();
        testLiveCardsAreParsed();
        testNarrowTakesTheCardsYear();
        testPageIdsAndMatch();
        testNarrowByAnAlternativeTitle();
        testItemKey();
        testCandidatesAndNextPage();
        testVoiceTabs();
        testMirror();
        testTitleBestKeepsTheNewest300();
        testProxyStream();
        testParts();
        testAnubisChallenge();
        testDecode();
        testBase64MatchesJava();
        testPlaylistEntries();
        testVoices();
        testSetCookieLines();
        System.out.println("HdrezkaTest passed: 32 tests");
    }
}
