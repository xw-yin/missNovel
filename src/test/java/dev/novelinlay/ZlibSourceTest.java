package dev.novelinlay;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class ZlibSourceTest {
    private static void check(boolean value, String label) { NovelBookTest.check(value, label); }

    public static void main(String[] args) throws Exception {
        // SimpleJson tests
        var parsed = SimpleJson.asObject(SimpleJson.parse("{\"id\":115066162,\"ok\":true,\"name\":\"测试\\u4e66\\u7c4d\",\"arr\":[1,\"a\",null]}"));
        check(parsed != null && SimpleJson.asString(parsed.get("id")).equals("115066162")
                && SimpleJson.asBool(parsed.get("ok"))
                && SimpleJson.asString(parsed.get("name")).equals("测试书籍")
                && SimpleJson.asArray(parsed.get("arr")).size() == 3, "SimpleJson parses objects, large ints, unicode, arrays");
        NovelBookTest.expectFailure(() -> SimpleJson.parse("{\"broken\":"));
        NovelBookTest.expectFailure(() -> SimpleJson.parse("[".repeat(80) + "]".repeat(80)));

        // Domain normalization & cookie parsing
        check(ZlibSource.normalizeDomain(" Z-LIB.GD/ ").equals("https://z-lib.gd"), "domain normalization adds https and lowercases");
        for (String invalid : new String[]{"", "http://z-lib.gd", "https://z-lib.gd:8443", "https://user@z-lib.gd",
                "https://z-lib.gd/path", "https://127.0.0.1", "https://localhost"}) {
            try { ZlibSource.normalizeDomain(invalid); throw new AssertionError("Accepted invalid domain: " + invalid); }
            catch (IllegalArgumentException expected) { }
        }
        var c1 = ZlibSource.parseCookies("Cookie: foo=bar; remix_userid=12345; remix_userkey=secretKey99");
        check(c1.get("remix_userid").equals("12345") && c1.get("remix_userkey").equals("secretKey99"),
                "parseCookies supports Cookie header string");
        var c2 = ZlibSource.parseCookies("# Netscape HTTP Cookie File\n.z-lib.gd\tTRUE\t/\tTRUE\t0\tremix_userid\t777\n.z-lib.gd\tTRUE\t/\tTRUE\t0\tremix_userkey\tnetKey");
        check(c2.get("remix_userid").equals("777") && c2.get("remix_userkey").equals("netKey"),
                "parseCookies supports Netscape cookies.txt format");
        try { ZlibSource.parseCookies("remix_userid=123"); throw new AssertionError("Accepted incomplete cookies"); }
        catch (IllegalArgumentException expected) { }

        String payload = ZlibCredentials.encodePayload("7591158", "key-xyz:part");
        var decodedSession = ZlibCredentials.decodePayload("https://z-lib.gd", payload);
        check(decodedSession != null && decodedSession.userId().equals("7591158")
                && decodedSession.userKey().equals("key-xyz:part")
                && decodedSession.domain().equals("https://z-lib.gd"),
                "ZlibCredentials roundtrips userId and userKey inside payload");
        for (String legacy : new String[]{null, "", "   ", "key-only-without-colon", ":key", "123:"}) {
            check(ZlibCredentials.decodePayload("https://z-lib.gd", legacy) == null,
                    "ZlibCredentials rejects legacy/incomplete payload: " + legacy);
        }

        // Local mock EAPI server + separate-origin mock CDN server
        HttpServer cdn = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> cdnCookieSeen = new AtomicReference<>();
        AtomicReference<String> cdnHeaderKeySeen = new AtomicReference<>();
        byte[] epubBytes = createEpubBytes();
        byte[] fb2Bytes = BookFormatsTest.buildFb2ZipBytes();
        byte[] mobiBytes = BookFormatsTest.buildMobiBytes(true, true, false, false, 0, 0);
        byte[] rtfBytes = BookFormatsTest.buildRtfBytes();
        byte[] txtBytes = "第一章 天空之城\n云层之上的微光正在闪烁。".getBytes(StandardCharsets.UTF_8);

        cdn.createContext("/cdn/epub", ex -> {
            cdnCookieSeen.set(ex.getRequestHeaders().getFirst("Cookie"));
            cdnHeaderKeySeen.set(ex.getRequestHeaders().getFirst("remix-userkey"));
            ex.getResponseHeaders().add("Content-Type", "application/epub+zip");
            ex.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"test-book.epub\"");
            ex.sendResponseHeaders(200, epubBytes.length);
            ex.getResponseBody().write(epubBytes);
            ex.close();
        });
        cdn.createContext("/cdn/txt", ex -> {
            ex.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
            ex.sendResponseHeaders(200, txtBytes.length);
            ex.getResponseBody().write(txtBytes);
            ex.close();
        });
        cdn.createContext("/cdn/fb2", ex -> {
            ex.getResponseHeaders().add("Content-Type", "application/zip");
            ex.sendResponseHeaders(200, fb2Bytes.length);
            ex.getResponseBody().write(fb2Bytes);
            ex.close();
        });
        cdn.createContext("/cdn/mobi", ex -> {
            ex.getResponseHeaders().add("Content-Type", "application/x-mobipocket-ebook");
            ex.sendResponseHeaders(200, mobiBytes.length);
            ex.getResponseBody().write(mobiBytes);
            ex.close();
        });
        cdn.createContext("/cdn/rtf", ex -> {
            ex.getResponseHeaders().add("Content-Type", "application/rtf");
            ex.sendResponseHeaders(200, rtfBytes.length);
            ex.getResponseBody().write(rtfBytes);
            ex.close();
        });
        cdn.createContext("/cdn/html", ex -> {
            byte[] html = "<html><body>Daily limit reached</body></html>".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/html");
            ex.sendResponseHeaders(200, html.length);
            ex.getResponseBody().write(html);
            ex.close();
        });
        cdn.createContext("/cdn/huge", ex -> {
            ex.sendResponseHeaders(200, ZlibSource.MAX_DOWNLOAD_BYTES + 1L);
            ex.close();
        });
        cdn.start();
        String cdnBase = "http://127.0.0.1:" + cdn.getAddress().getPort();

        HttpServer api = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        api.createContext("/eapi/user/login", ex -> {
            String source = ex.getRequestHeaders().getFirst("source");
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!"android".equals(source)) {
                sendJson(ex, 400, "{\"success\":0,\"error\":\"Access denied\"}");
            } else if (body.contains("email=user%40example.com") && body.contains("password=pass123")) {
                sendJson(ex, 200, "{\"success\":1,\"user\":{\"id\":9001,\"remix_userkey\":\"key-xyz\"}}");
            } else {
                sendJson(ex, 200, "{\"success\":0,\"error\":\"Incorrect email or password\"}");
            }
        });
        api.createContext("/eapi/user/profile", ex -> {
            String uid = ex.getRequestHeaders().getFirst("remix-userid");
            String key = ex.getRequestHeaders().getFirst("remix-userkey");
            String cookie = ex.getRequestHeaders().getFirst("Cookie");
            if ("9001".equals(uid) && "key-xyz".equals(key) && cookie != null && cookie.contains("remix_userkey=key-xyz")) {
                sendJson(ex, 200, "{\"success\":1,\"user\":{\"id\":9001,\"name\":\"Reader\",\"email\":\"user@example.com\",\"downloads_today\":2,\"downloads_limit\":10}}");
            } else {
                sendJson(ex, 401, "{\"success\":0,\"error\":\"Unauthorized\"}");
            }
        });
        api.createContext("/eapi/book/search", ex -> {
            if (!"android".equals(ex.getRequestHeaders().getFirst("source"))) {
                sendJson(ex, 400, "{\"success\":0,\"error\":\"Access denied\"}");
                return;
            }
            if (!"key-xyz".equals(ex.getRequestHeaders().getFirst("remix-userkey"))) {
                sendJson(ex, 401, "{\"success\":0,\"error\":\"Unauthorized\"}");
                return;
            }
            String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!req.contains("message=")) {
                sendJson(ex, 400, "{\"success\":0,\"error\":\"Missing query\"}");
                return;
            }
            sendJson(ex, 200, """
                    {"success":1,"books":[
                      {"id":101,"hash":"h1","title":"三体","author":"刘慈欣","year":"2008","extension":"epub","filesizeString":"1.2 MB","language":"chinese"},
                      {"id":101,"hash":"h1","title":"三体","author":"刘慈欣","year":"2008","extension":"epub","filesizeString":"1.2 MB","language":"chinese"},
                      {"id":102,"hash":"h2","title":"PDF版本","author":"刘慈欣","year":"2008","extension":"pdf","filesize":2048000,"language":"chinese"},
                      {"id":103,"hash":"h3","title":"纯文本版","author":"测试","year":0,"extension":"txt","filesize":2048,"language":"chinese"}
                    ]}""");
        });
        api.createContext("/eapi/book/", ex -> {
            if (!"key-xyz".equals(ex.getRequestHeaders().getFirst("remix-userkey"))) {
                sendJson(ex, 401, "{\"success\":0,\"error\":\"Unauthorized\"}");
                return;
            }
            String path = ex.getRequestURI().getPath();
            String link = switch (path) {
                case "/eapi/book/101/h1/file" -> cdnBase + "/cdn/epub";
                case "/eapi/book/103/h3/file" -> cdnBase + "/cdn/txt";
                case "/eapi/book/104/h4/file" -> cdnBase + "/cdn/fb2";
                case "/eapi/book/105/h5/file" -> cdnBase + "/cdn/mobi";
                case "/eapi/book/106/h6/file" -> cdnBase + "/cdn/rtf";
                case "/eapi/book/107/h7/file" -> cdnBase + "/cdn/html";
                case "/eapi/book/108/h8/file" -> cdnBase + "/cdn/huge";
                default -> "";
            };
            if (link.isEmpty()) sendJson(ex, 200, "{\"success\":0,\"error\":\"Daily limit reached\"}");
            else sendJson(ex, 200, "{\"success\":1,\"file\":{\"downloadLink\":\"" + link + "\"}}");
        });
        api.start();

        ZlibSource.ConnectionOpener opener = uri -> (HttpURLConnection) uri.toURL().openConnection();
        try {
            String domain = "http://127.0.0.1:" + api.getAddress().getPort();
            var session = ZlibSource.login(domain, "user@example.com", "pass123", () -> {}, opener, true);
            check(session.userId().equals("9001") && session.userKey().equals("key-xyz"), "EAPI login returns remix credentials");
            NovelBookTest.expectFailure(() -> ZlibSource.login(domain, "user@example.com", "wrong", () -> {}, opener, true));

            var profile = ZlibSource.verifySession(session, () -> {}, opener, true);
            check(profile.displayAccount().equals("user@example.com") && profile.downloadsToday() == 2
                    && profile.downloadsLimit() == 10, "EAPI verifySession reads account & quota");
            NovelBookTest.expectFailure(() -> ZlibSource.verifySession(
                    new ZlibSource.Session(domain, "9001", "bad"), () -> {}, opener, true));

            var results = ZlibSource.search(session, "三体", BookImporter.ZLIB_FORMATS, 20, () -> {}, opener, true);
            check(results.size() == 2 && results.get(0).id().equals("101") && results.get(1).filesizeString().equals("2.0 KB"),
                    "EAPI search deduplicates, filters unsupported PDF, and formats filesize");

            var epubDl = ZlibSource.download(session, results.get(0), () -> {}, opener, true);
            check(epubDl.book().chapters().size() == 2 && epubDl.title().equals("三体"),
                    "EAPI download imports EPUB from external CDN");
            check(cdnCookieSeen.get() == null && cdnHeaderKeySeen.get() == null,
                    "cross-origin CDN download strips Z-Library credentials");

            var txtDl = ZlibSource.download(session, results.get(1), () -> {}, opener, true);
            check(txtDl.book().text().contains("云层之上的微光正在闪烁"), "EAPI download imports TXT");

            var fb2Dl = ZlibSource.download(session, new ZlibSource.SearchResult("104", "h4", "星辰", "", "", "FB2", "", ""),
                    () -> {}, opener, true);
            check(fb2Dl.book().chapters().size() == 2, "EAPI download imports FB2.ZIP");

            var mobiDl = ZlibSource.download(session, new ZlibSource.SearchResult("105", "h5", "山海", "", "", "MOBI", "", ""),
                    () -> {}, opener, true);
            check(mobiDl.book().chapters().size() == 2, "EAPI download imports MOBI");

            var rtfDl = ZlibSource.download(session, new ZlibSource.SearchResult("106", "h6", "幽谷", "", "", "RTF", "", ""),
                    () -> {}, opener, true);
            check(rtfDl.book().text().contains("中文GBK测试"), "EAPI download imports RTF");

            NovelBookTest.expectFailure(() -> ZlibSource.download(session,
                    new ZlibSource.SearchResult("107", "h7", "HTML", "", "", "EPUB", "", ""), () -> {}, opener, true));
            NovelBookTest.expectFailure(() -> ZlibSource.download(session,
                    new ZlibSource.SearchResult("108", "h8", "Huge", "", "", "EPUB", "", ""), () -> {}, opener, true));
            NovelBookTest.expectFailure(() -> ZlibSource.download(session,
                    new ZlibSource.SearchResult("109", "h9", "Limit", "", "", "EPUB", "", ""), () -> {}, opener, true));

            AtomicInteger checks = new AtomicInteger();
            try {
                ZlibSource.download(session, results.get(0), () -> {
                    if (checks.incrementAndGet() == 2) throw new CancellationException();
                }, opener, true);
                throw new AssertionError("ignored cancellation");
            } catch (CancellationException expected) { }
        } finally {
            api.stop(0);
            cdn.stop(0);
        }
        System.out.println("PASS: SimpleJson, domain/cookie validation, Z-Library login/verify/search/download across EPUB/TXT/FB2/MOBI/RTF, CDN credential stripping, errors, cancellation");
    }

    private static byte[] createEpubBytes() throws IOException {
        java.nio.file.Path tmp = java.nio.file.Files.createTempFile("zlib-epub-", ".epub");
        try {
            EpubBookTest.write(tmp, EpubBookTest.fixture(true));
            return java.nio.file.Files.readAllBytes(tmp);
        } finally {
            java.nio.file.Files.deleteIfExists(tmp);
        }
    }

    private static void sendJson(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }
}
