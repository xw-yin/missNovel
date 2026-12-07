package dev.novelinlay;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** Z-Library EAPI client modeled after heartleo/zlib. */
final class ZlibSource {
    static final String DEFAULT_DOMAIN = "https://z-lib.gd";
    static final List<String> BUILTIN_DOMAINS = List.of(
            "https://z-lib.gd",
            "https://z-lib.gl",
            "https://z-library.ec",
            "https://z-lib.by",
            "https://z-library.qa",
            "https://z-library.website",
            "https://zlib.bz",
            "https://article.sk",
            "https://articles.sk",
            "https://z-library.sk",
            "https://z-lib.sk",
            "https://z-library.im",
            "https://z-lib.fm",
            "https://1lib.sk"
    );
    static final long MAX_DOWNLOAD_BYTES = 50L * 1024 * 1024;
    private static final int MAX_EAPI_BYTES = 8 * 1024 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final long TOTAL_DEADLINE_NS = 180_000_000_000L;

    record Session(String domain, String userId, String userKey) {
        boolean isAuthenticated() {
            return domain != null && !domain.isBlank()
                    && userId != null && !userId.isBlank()
                    && userKey != null && !userKey.isBlank();
        }
    }

    record Profile(String userId, String name, String email, int downloadsToday, int downloadsLimit) {
        String displayAccount() {
            if (email != null && !email.isBlank()) return email;
            if (name != null && !name.isBlank()) return name;
            return "UID " + userId;
        }

        String quotaText() {
            if (downloadsLimit > 0) return "今日下载配额：" + downloadsToday + " / " + downloadsLimit;
            return "账号已验证（UID " + userId + "）";
        }
    }

    record SearchResult(String id, String hash, String title, String author, String year,
                        String extension, String filesizeString, String language) {
        @Override public String toString() {
            var meta = new ArrayList<String>();
            if (!extension.isEmpty()) meta.add(extension.toUpperCase(Locale.ROOT));
            if (!filesizeString.isEmpty()) meta.add(filesizeString);
            if (!year.isEmpty()) meta.add(year);
            if (!language.isEmpty()) meta.add(language);
            String suffix = meta.isEmpty() ? "" : " [" + String.join(" · ", meta) + "]";
            String writer = author.isEmpty() ? "作者未知" : author;
            return "《" + title + "》 · " + writer + suffix;
        }
    }

    record Download(NovelBook book, String title, String extension) { }

    @FunctionalInterface
    interface ConnectionOpener {
        HttpURLConnection open(URI uri) throws IOException;
    }

    private record RawResponse(int status, byte[] bytes, String contentType, String contentDisposition,
                               Map<String, List<String>> headers) { }

    static String normalizeDomain(String raw) {
        return normalizeDomain(raw, false);
    }

    static String normalizeDomain(String raw, boolean allowLocalTest) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("请输入 Z-Library 域名，例如 https://z-lib.gd");
        }
        String value = raw.strip();
        if (!value.contains("://")) value = "https://" + value;
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("域名格式无效，请输入有效的 HTTPS 域名。");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (allowLocalTest && "http".equals(scheme) && ("127.0.0.1".equals(host) || "localhost".equals(host))
                && uri.getPort() > 0 && uri.getUserInfo() == null && uri.getRawQuery() == null
                && uri.getFragment() == null && (uri.getPath() == null || uri.getPath().isEmpty() || uri.getPath().equals("/"))) {
            return "http://" + host + ":" + uri.getPort();
        }
        if (!"https".equals(scheme) || host.isEmpty()) {
            throw new IllegalArgumentException("Z-Library 域名必须使用 HTTPS，例如 https://z-lib.gd");
        }
        if (uri.getUserInfo() != null || uri.getPort() != -1 || uri.getRawQuery() != null
                || uri.getFragment() != null || (uri.getPath() != null && !uri.getPath().isEmpty() && !uri.getPath().equals("/"))) {
            throw new IllegalArgumentException("请只填写根域名（不要包含端口、路径、参数或账号信息）。");
        }
        if (isIpLiteral(host) || !host.contains(".")) {
            throw new IllegalArgumentException("请输入合法的域名（不支持 IP 或单段主机名）。");
        }
        for (String label : host.split("\\.", -1)) {
            if (label.isEmpty() || label.startsWith("-") || label.endsWith("-")
                    || !label.matches("[a-z0-9-]+")) {
                throw new IllegalArgumentException("域名格式无效：" + host);
            }
        }
        return "https://" + host;
    }

    private static boolean isIpLiteral(String host) {
        return host.contains(":") || host.matches("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+");
    }

    static Map<String, String> parseCookies(String raw) {
        if (raw == null || raw.isBlank()) throw new IllegalArgumentException("请粘贴 Cookie 内容或 Netscape cookies.txt。");
        var found = new LinkedHashMap<String, String>();
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || (trimmed.startsWith("#") && !trimmed.startsWith("#HttpOnly_"))) continue;
            if (trimmed.contains("\t")) {
                String[] cols = trimmed.split("\t", -1);
                if (cols.length >= 7) {
                    String name = cols[5].strip();
                    String val = cols[6].strip();
                    if (("remix_userid".equals(name) || "remix_userkey".equals(name)) && !val.isEmpty()) {
                        found.put(name, val);
                    }
                    continue;
                }
            }
            if (trimmed.regionMatches(true, 0, "cookie:", 0, 7)) {
                trimmed = trimmed.substring(7).strip();
            }
            for (String pair : trimmed.split(";")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String name = pair.substring(0, eq).strip();
                String val = pair.substring(eq + 1).strip();
                if (("remix_userid".equals(name) || "remix_userkey".equals(name)) && !val.isEmpty()) {
                    found.put(name, val);
                }
            }
        }
        if (!found.containsKey("remix_userid") || !found.containsKey("remix_userkey")) {
            throw new IllegalArgumentException("未在粘贴内容中找到 remix_userid 和 remix_userkey。");
        }
        return Map.copyOf(found);
    }

    static Session login(String domain, String email, String password, Runnable checkCanceled) throws IOException {
        return login(domain, email, password, checkCanceled, ZlibCredentials::openConnection, false);
    }

    static Session login(String domain, String email, String password, Runnable checkCanceled,
                         ConnectionOpener opener, boolean allowLocalTest) throws IOException {
        String normalizedDomain = normalizeDomain(domain, allowLocalTest);
        if (email == null || email.isBlank() || password == null || password.isEmpty()) {
            throw new IllegalArgumentException("请输入邮箱和密码。");
        }
        String form = "email=" + encodeForm(email.strip()) + "&password=" + encodeForm(password);
        byte[] body = form.getBytes(StandardCharsets.UTF_8);
        var resp = sendEapi(normalizedDomain + "/eapi/user/login", "POST", body, null, checkCanceled, opener);
        var root = parseEapiJson(resp);
        if (SimpleJson.asInt(root.get("success"), 0) != 1) {
            String err = SimpleJson.asString(root.get("error"));
            if (err.isBlank()) err = "登录被服务器拒绝";
            throw new IOException(err + "。如账号被限制密码接口登录，请切换到“凭据 / Cookie 登录”标签页。");
        }
        var user = SimpleJson.asObject(root.get("user"));
        if (user == null) throw new IOException("登录响应缺少用户信息。");
        String userId = SimpleJson.asString(user.get("id")).strip();
        String userKey = SimpleJson.asString(user.get("remix_userkey")).strip();
        if (userKey.isEmpty()) userKey = SimpleJson.asString(user.get("remix_user_key")).strip();
        if (userId.isEmpty() || userKey.isEmpty()) {
            throw new IOException("登录响应缺少 remix_userid 或 remix_userkey。");
        }
        return new Session(normalizedDomain, userId, userKey);
    }

    static Profile verifySession(Session session, Runnable checkCanceled) throws IOException {
        return verifySession(session, checkCanceled, ZlibCredentials::openConnection, false);
    }

    static Profile verifySession(Session session, Runnable checkCanceled,
                                 ConnectionOpener opener, boolean allowLocalTest) throws IOException {
        Session valid = requireSession(session, allowLocalTest);
        var resp = sendEapi(valid.domain() + "/eapi/user/profile", "GET", null, valid, checkCanceled, opener);
        var root = parseEapiJson(resp);
        if (SimpleJson.asInt(root.get("success"), 0) != 1) {
            String err = SimpleJson.asString(root.get("error"));
            throw new IOException(err.isBlank() ? "账号校验失败，请重新登录。" : err);
        }
        var user = SimpleJson.asObject(root.get("user"));
        if (user == null) throw new IOException("账号校验失败：未返回用户资料。");
        String uid = SimpleJson.asString(user.get("id")).strip();
        if (uid.isEmpty()) uid = valid.userId();
        String name = SimpleJson.asString(user.get("name")).strip();
        String email = SimpleJson.asString(user.get("email")).strip();
        int today = SimpleJson.asInt(user.get("downloads_today"),
                SimpleJson.asInt(user.get("dailyDownloadsCount"), 0));
        int limit = SimpleJson.asInt(user.get("downloads_limit"),
                SimpleJson.asInt(user.get("dailyDownloadLimit"), 0));
        return new Profile(uid, name, email, today, limit);
    }

    static void validateSearchQuery(String query) {
        String q = query == null ? "" : query.strip();
        if (q.isEmpty() || q.codePointCount(0, q.length()) > 100
                || q.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请输入 1–100 字的搜索关键词（书名、作者或 ISBN）。");
        }
    }

    static List<SearchResult> search(Session session, String query, List<String> extensions, int limit,
                                     Runnable checkCanceled) throws IOException {
        return search(session, query, extensions, limit, checkCanceled, ZlibCredentials::openConnection, false);
    }

    static List<SearchResult> search(Session session, String query, List<String> extensions, int limit,
                                     Runnable checkCanceled, ConnectionOpener opener, boolean allowLocalTest)
            throws IOException {
        Session valid = requireSession(session, allowLocalTest);
        validateSearchQuery(query);
        int boundedLimit = Math.max(1, Math.min(limit, 50));
        var form = new StringBuilder();
        form.append("message=").append(encodeForm(query.strip()));
        form.append("&page=1&limit=").append(boundedLimit);
        List<String> targetExts = (extensions == null || extensions.isEmpty()) ? BookImporter.ZLIB_FORMATS : extensions;
        for (String ext : targetExts) {
            String normalized = BookImporter.normalizeFormat(ext);
            if (!normalized.isEmpty()) {
                form.append("&extensions%5B%5D=").append(encodeForm(normalized));
            }
        }
        var resp = sendEapi(valid.domain() + "/eapi/book/search", "POST",
                form.toString().getBytes(StandardCharsets.UTF_8), valid, checkCanceled, opener);
        var root = parseEapiJson(resp);
        if (SimpleJson.asInt(root.get("success"), 0) != 1) {
            String err = SimpleJson.asString(root.get("error"));
            throw new IOException(err.isBlank() ? "Z-Library 搜索失败，请检查登录状态或更换镜像域名。" : err);
        }
        var books = SimpleJson.asArray(root.get("books"));
        if (books == null) return List.of();
        var results = new LinkedHashMap<String, SearchResult>();
        for (Object itemObj : books) {
            var item = SimpleJson.asObject(itemObj);
            if (item == null) continue;
            String id = SimpleJson.asString(item.get("id")).strip();
            String hash = SimpleJson.asString(item.get("hash")).strip();
            String title = cleanField(SimpleJson.asString(item.get("title")));
            String rawExt = SimpleJson.asString(item.get("extension")).strip();
            String normalizedExt = BookImporter.normalizeFormat(rawExt);
            if (id.isEmpty() || hash.isEmpty() || title.isEmpty() || normalizedExt.isEmpty()) continue;
            String key = id + ":" + hash;
            String author = cleanField(SimpleJson.asString(item.get("author")));
            String year = cleanField(SimpleJson.asString(item.get("year")));
            if ("0".equals(year)) year = "";
            String sizeStr = cleanField(SimpleJson.asString(item.get("filesizeString")));
            if (sizeStr.isEmpty()) {
                long bytes = SimpleJson.asLong(item.get("filesize"), 0L);
                if (bytes > 0) sizeStr = formatBytes(bytes);
            }
            String language = cleanField(SimpleJson.asString(item.get("language")));
            String shownExt = rawExt.isEmpty() ? normalizedExt : rawExt.toUpperCase(Locale.ROOT);
            results.putIfAbsent(key, new SearchResult(id, hash, title, author, year, shownExt, sizeStr, language));
        }
        return List.copyOf(results.values());
    }

    static Download download(Session session, SearchResult book, Runnable checkCanceled) throws IOException {
        return download(session, book, checkCanceled, ZlibCredentials::openConnection, false);
    }

    static Download download(Session session, SearchResult book, Runnable checkCanceled,
                             ConnectionOpener opener, boolean allowLocalTest) throws IOException {
        Session valid = requireSession(session, allowLocalTest);
        if (book == null || book.id().isBlank() || book.hash().isBlank()) {
            throw new IllegalArgumentException("书籍引用无效。");
        }
        String fileEndpoint = valid.domain() + "/eapi/book/" + encodePath(book.id()) + "/" + encodePath(book.hash()) + "/file";
        var metaResp = sendEapi(fileEndpoint, "GET", null, valid, checkCanceled, opener);
        var root = parseEapiJson(metaResp);
        if (SimpleJson.asInt(root.get("success"), 0) != 1) {
            String err = SimpleJson.asString(root.get("error"));
            if (err.isBlank()) {
                throw new IOException("获取下载链接失败，可能已达到今日下载上限或登录已失效。");
            }
            String lower = err.toLowerCase(Locale.ROOT);
            if (lower.contains("credential") || lower.contains("auth") || lower.contains("unauthorized")) {
                throw new IOException(err + "（请通过 Tools → Novel Inlay → Z-Library 账号登录… 重新登录并校验）");
            }
            throw new IOException(err);
        }
        String downloadLink = "";
        var fileObj = SimpleJson.asObject(root.get("file"));
        if (fileObj != null) downloadLink = SimpleJson.asString(fileObj.get("downloadLink")).strip();
        if (downloadLink.isEmpty()) downloadLink = SimpleJson.asString(root.get("downloadLink")).strip();
        if (downloadLink.isEmpty()) downloadLink = SimpleJson.asString(root.get("url")).strip();
        if (downloadLink.isEmpty()) downloadLink = SimpleJson.asString(root.get("link")).strip();
        if (downloadLink.isEmpty()) throw new IOException("服务器未返回有效的书籍下载链接。");

        URI target = URI.create(valid.domain()).resolve(downloadLink);
        RawResponse fileResp = downloadFileWithRedirects(target, valid, checkCanceled, opener, allowLocalTest);

        String cdFilename = filenameFromDisposition(fileResp.contentDisposition());
        String format = BookImporter.normalizeFormat(book.extension());
        if (format.isEmpty()) format = BookImporter.normalizeFormat(cdFilename);
        if (format.isEmpty()) format = BookImporter.normalizeFormat(target.getPath());
        if (format.isEmpty()) {
            throw new IOException("不支持的下载格式：" + book.extension());
        }
        if (looksLikeWebPage(fileResp.contentType(), fileResp.bytes())) {
            throw new IOException("网站返回了网页或错误提示而非书籍文件（可能已达今日下载限额或登录已过期）。");
        }
        String fallbackTitle = !book.title().isBlank() ? book.title() : (cdFilename.isBlank() ? "zlib-" + book.id() : cdFilename);
        var imported = BookImporter.readBytes(fileResp.bytes(), format, fallbackTitle, checkCanceled);
        String finalTitle = !book.title().isBlank() ? book.title() : imported.title();
        return new Download(imported.book(), finalTitle, format);
    }

    private static Session requireSession(Session session, boolean allowLocalTest) {
        if (session == null || !session.isAuthenticated()) {
            throw new IllegalArgumentException("请先登录 Z-Library 账号。");
        }
        String normalizedDomain = normalizeDomain(session.domain(), allowLocalTest);
        return new Session(normalizedDomain, session.userId().strip(), session.userKey().strip());
    }

    private static RawResponse sendEapi(String endpoint, String method, byte[] body, Session session,
                                        Runnable checkCanceled, ConnectionOpener opener) throws IOException {
        URI current = URI.create(endpoint);
        URI origin = current;
        long deadline = System.nanoTime() + TOTAL_DEADLINE_NS;
        for (int redirects = 0; redirects <= 4; redirects++) {
            checkCanceled.run();
            if (System.nanoTime() > deadline) throw new IOException("请求超时，请稍后重试。");
            HttpURLConnection conn = opener.open(current);
            try {
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("source", "android");
                conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                if (session != null && sameOrigin(origin, current)) {
                    conn.setRequestProperty("remix-userid", session.userId());
                    conn.setRequestProperty("remix-userkey", session.userKey());
                    conn.setRequestProperty("Cookie", "remix_userid=" + session.userId() + "; remix_userkey=" + session.userKey());
                }
                if (body != null && "POST".equals(method)) {
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                    try (OutputStream out = conn.getOutputStream()) { out.write(body); }
                } else {
                    conn.setRequestMethod(method);
                }
                int status = conn.getResponseCode();
                if (status >= 300 && status <= 399) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.isBlank()) throw new IOException("服务器重定向缺少目标地址。");
                    URI next = current.resolve(location);
                    if (!sameOrigin(origin, next)) {
                        throw new IOException("登录或接口重定向到了外部地址，请检查当前域名是否可用。");
                    }
                    if (status == 301 || status == 302 || status == 303) {
                        method = "GET";
                        body = null;
                    }
                    current = next;
                    continue;
                }
                byte[] respBytes = readStream(status >= 400 ? conn.getErrorStream() : conn.getInputStream(),
                        MAX_EAPI_BYTES, "Z-Library 接口响应过大。", deadline, checkCanceled);
                return new RawResponse(status, respBytes, conn.getContentType(),
                        conn.getHeaderField("Content-Disposition"), conn.getHeaderFields());
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("Z-Library 请求重定向次数过多，该域名可能启用了浏览器验证（DiamWall），请尝试更换域名。");
    }

    private static RawResponse downloadFileWithRedirects(URI initial, Session session, Runnable checkCanceled,
                                                         ConnectionOpener opener, boolean allowLocalTest) throws IOException {
        URI origin = URI.create(session.domain());
        URI current = initial;
        long deadline = System.nanoTime() + TOTAL_DEADLINE_NS;
        for (int redirects = 0; redirects <= 5; redirects++) {
            checkCanceled.run();
            if (System.nanoTime() > deadline) throw new IOException("下载超时，请稍后重试。");
            String scheme = current.getScheme() == null ? "" : current.getScheme().toLowerCase(Locale.ROOT);
            if (!"https".equals(scheme) && !(allowLocalTest && "http".equals(scheme))) {
                throw new IOException("拒绝非 HTTPS 下载链接。");
            }
            HttpURLConnection conn = opener.open(current);
            try {
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("Accept", "*/*");
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                // Only attach account credentials to the Z-Library origin, never to external CDNs.
                if (sameOrigin(origin, current)) {
                    conn.setRequestProperty("remix-userid", session.userId());
                    conn.setRequestProperty("remix-userkey", session.userKey());
                    conn.setRequestProperty("Cookie", "remix_userid=" + session.userId() + "; remix_userkey=" + session.userKey());
                }
                int status = conn.getResponseCode();
                if (status >= 300 && status <= 399) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.isBlank()) throw new IOException("下载重定向缺少目标地址。");
                    URI next = current.resolve(location);
                    String nextScheme = next.getScheme() == null ? "" : next.getScheme().toLowerCase(Locale.ROOT);
                    if ("https".equals(scheme) && !"https".equals(nextScheme)) {
                        throw new IOException("拒绝降级为明文 HTTP 的下载重定向。");
                    }
                    current = next;
                    continue;
                }
                if (status == 401 || status == 403) {
                    throw new IOException("Z-Library 登录凭据已过期或无权限下载（HTTP " + status + "），请重新登录。");
                }
                if (status != 200) {
                    throw new IOException("书籍下载失败（HTTP " + status + "），请稍后重试。");
                }
                if (conn.getContentLengthLong() > MAX_DOWNLOAD_BYTES) {
                    throw new IOException("书籍文件超过 50 MiB 限制，暂不支持导入。");
                }
                byte[] bytes = readStream(conn.getInputStream(), (int) MAX_DOWNLOAD_BYTES,
                        "书籍文件超过 50 MiB 限制，暂不支持导入。", deadline, checkCanceled);
                return new RawResponse(status, bytes, conn.getContentType(),
                        conn.getHeaderField("Content-Disposition"), conn.getHeaderFields());
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("下载重定向次数过多，请稍后重试。");
    }

    private static Map<String, Object> parseEapiJson(RawResponse resp) throws IOException {
        String text = new String(resp.bytes(), StandardCharsets.UTF_8);
        String trimmed = text.stripLeading();
        if (!trimmed.startsWith("{")) {
            if (resp.status() == 401 || resp.status() == 403) {
                throw new IOException("Z-Library 账号认证失败（HTTP " + resp.status() + "），请重新登录。");
            }
            throw new IOException("域名未返回 JSON（HTTP " + resp.status() + "），可能触发了验证页或域名不可用，请更换域名或检查代理。");
        }
        Object parsed = SimpleJson.parse(trimmed);
        var root = SimpleJson.asObject(parsed);
        if (root == null) throw new IOException("Z-Library 返回了格式异常的 JSON。");
        if (resp.status() == 401 || resp.status() == 403) {
            String err = SimpleJson.asString(root.get("error"));
            throw new IOException(err.isBlank() ? "Z-Library 账号认证失败（HTTP " + resp.status() + "）。" : err);
        }
        return root;
    }

    private static byte[] readStream(InputStream in, int limit, String oversizedMsg, long deadline, Runnable checkCanceled)
            throws IOException {
        if (in == null) return new byte[0];
        var out = new ByteArrayOutputStream();
        try (in) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) != -1;) {
                checkCanceled.run();
                if (System.nanoTime() > deadline) throw new IOException("网络传输超时，请稍后重试。");
                if (out.size() + n > limit) throw new IOException(oversizedMsg);
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    private static boolean sameOrigin(URI a, URI b) {
        if (a == null || b == null) return false;
        String sa = a.getScheme() == null ? "" : a.getScheme().toLowerCase(Locale.ROOT);
        String sb = b.getScheme() == null ? "" : b.getScheme().toLowerCase(Locale.ROOT);
        String ha = a.getHost() == null ? "" : a.getHost().toLowerCase(Locale.ROOT);
        String hb = b.getHost() == null ? "" : b.getHost().toLowerCase(Locale.ROOT);
        return sa.equals(sb) && ha.equals(hb) && effectivePort(a, sa) == effectivePort(b, sb);
    }

    private static int effectivePort(URI uri, String scheme) {
        if (uri.getPort() != -1) return uri.getPort();
        return "https".equals(scheme) ? 443 : "http".equals(scheme) ? 80 : -1;
    }

    private static boolean looksLikeWebPage(String contentType, byte[] bytes) {
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (ct.contains("text/html") || ct.contains("application/json")) return true;
        int len = Math.min(bytes.length, 512);
        String head = new String(bytes, 0, len, StandardCharsets.UTF_8).stripLeading().toLowerCase(Locale.ROOT);
        return head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("{\"success\":0");
    }

    private static String filenameFromDisposition(String disposition) {
        if (disposition == null || disposition.isBlank()) return "";
        var match = Pattern.compile("(?i)filename\\s*=\\s*\"?([^\";]+)").matcher(disposition);
        if (!match.find()) return "";
        String name = match.group(1).strip().replaceAll("[\\p{Cntrl}/\\\\]", "_");
        return name;
    }

    private static String encodeForm(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String encodePath(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String cleanField(String s) {
        return s == null ? "" : s.replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").strip();
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
