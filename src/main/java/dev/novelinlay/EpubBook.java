package dev.novelinlay;

import org.w3c.dom.*;
import org.xml.sax.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.*;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.*;

/** Offline EPUB 2/3 text import. Resources are read in place, never extracted or executed. */
final class EpubBook {
    static final long MAX_ARCHIVE_BYTES = 50L * 1024 * 1024;
    static final int MAX_RESOURCE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_TOTAL_BYTES = 40 * 1024 * 1024;
    private static final Pattern XML_ENTITY_DECL = Pattern.compile("(?i)<!ENTITY\\b");
    private static final Pattern NAMED_ENTITY = Pattern.compile("&([A-Za-z][A-Za-z0-9]{1,15});");
    private static final Pattern XML_ENCODING = Pattern.compile("(?i)encoding\\s*=\\s*[\"']([A-Za-z0-9._-]+)[\"']");
    private static final Pattern META_CHARSET = Pattern.compile("(?i)<meta[^>]+charset\\s*=\\s*[\"']?([A-Za-z0-9._-]+)");
    private static final Set<String> TEXT_MEDIA_TYPES = Set.of(
            "application/xhtml+xml", "text/html", "application/html",
            "text/x-oeb1-document", "application/xml", "text/xml"
    );
    private static final Map<String, Integer> HTML_ENTITIES = buildHtmlEntities();

    record Imported(NovelBook book, String title) { }
    private record Item(String path, String mediaType, boolean nav) { }
    private record Target(String path, String fragment) { }
    private static final class XmlParseException extends IOException {
        XmlParseException(String message, Throwable cause) { super(message, cause); }
    }

    static Imported read(Path path, Runnable checkCanceled) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("请选择本地 EPUB 文件。");
        if (Files.size(path) > MAX_ARCHIVE_BYTES) throw new IOException("EPUB 文件不能超过 50 MiB。");
        try (var zip = new ZipFile(path.toFile())) {
            var source = new Source(zip, checkCanceled);
            Document container = source.xml("META-INF/container.xml");
            String opf = null;
            for (Element root : elements(container, "rootfile")) {
                if (root.getAttribute("media-type").equals("application/oebps-package+xml")) {
                    opf = target("", root.getAttribute("full-path")).path();
                    break;
                }
            }
            if (opf == null) throw new IOException("EPUB 缺少有效的 OPF 书籍入口。");
            Document pkg = source.xml(opf);
            String title = elements(pkg, "title").stream().map(e -> label(e.getTextContent()))
                    .filter(s -> !s.isEmpty()).findFirst().orElse(path.getFileName().toString());
            var items = new LinkedHashMap<String, Item>();
            for (Element e : elements(pkg, "item")) {
                String href = e.getAttribute("href");
                if (href.isBlank()) continue;
                Item item = new Item(target(opf, href).path(), normalizeMediaType(e.getAttribute("media-type")),
                        tokens(e.getAttribute("properties")).contains("nav"));
                items.putIfAbsent(e.getAttribute("id"), item);
            }
            Set<String> encrypted = new HashSet<>();
            if (source.hasEntry("META-INF/encryption.xml")) {
                for (Element e : elements(source.xml("META-INF/encryption.xml"), "CipherReference")) {
                    String uri = e.getAttribute("URI");
                    if (!uri.isBlank()) encrypted.add(target("", uri).path());
                }
            }
            List<Element> spines = elements(pkg, "spine");
            if (spines.isEmpty()) throw new IOException("EPUB 缺少阅读顺序（spine）。");
            var toc = new LinkedHashMap<Target, String>();
            for (Item item : items.values()) {
                if (!item.nav()) continue;
                rejectEncrypted(encrypted, item.path());
                try {
                    for (Element nav : elements(source.xml(item.path()), "nav")) {
                        if (!tokens(nav.getAttributeNS("http://www.idpf.org/2007/ops", "type")).contains("toc")
                                && !tokens(nav.getAttribute("epub:type")).contains("toc")) continue;
                        for (Element link : elements(nav, "a")) {
                            try { addToc(toc, item.path(), link.getAttribute("href"), link.getTextContent()); }
                            catch (IOException ignored) { }
                        }
                    }
                } catch (IOException ignored) { }
            }
            if (toc.isEmpty()) {
                Item ncx = items.get(spines.getFirst().getAttribute("toc"));
                if (ncx != null) {
                    rejectEncrypted(encrypted, ncx.path());
                    try {
                        for (Element point : elements(source.xml(ncx.path()), "navPoint")) {
                            Element content = child(point, "content"), label = child(point, "navLabel");
                            if (content != null && label != null) {
                                try { addToc(toc, ncx.path(), content.getAttribute("src"), label.getTextContent()); }
                                catch (IOException ignored) { }
                            }
                        }
                    } catch (IOException ignored) { }
                }
            }
            var text = new Text(checkCanceled);
            Set<String> visited = new HashSet<>();
            for (Element ref : elements(spines.getFirst(), "itemref")) {
                checkCanceled.run();
                if (ref.getAttribute("linear").equalsIgnoreCase("no")) continue;
                Item item = items.get(ref.getAttribute("idref"));
                if (item == null) throw new IOException("EPUB 阅读顺序引用了不存在的资源。");
                if (item.nav() || !visited.add(item.path())) continue;
                rejectEncrypted(encrypted, item.path());
                if (isSkippableSpineMediaType(item.mediaType())) continue;
                if (!item.mediaType().isEmpty() && !TEXT_MEDIA_TYPES.contains(item.mediaType())) {
                    throw new IOException("此 EPUB 含不支持的正文格式：" + item.mediaType() + "。请使用文字型 EPUB。");
                }
                text.flush();
                text.pending = toc.get(new Target(item.path(), ""));
                byte[] raw = source.readBytes(item.path());
                try {
                    Document html = source.parseXmlBytes(item.path(), raw);
                    List<Element> bodies = elements(html, "body");
                    if (bodies.isEmpty()) {
                        Element root = html.getDocumentElement();
                        if (root != null) text.walk(root, item.path(), toc, 0);
                    } else {
                        text.walk(bodies.getFirst(), item.path(), toc, 0);
                    }
                } catch (XmlParseException fallbackNeeded) {
                    String decoded = decodeHtmlBytes(raw);
                    text.walkLenientHtml(decoded, item.path(), toc);
                }
                text.flush();
                text.pending = null;
            }
            if (text.lines.isEmpty()) throw new IOException("EPUB 中没有可阅读的文字，暂不支持纯图片书籍。");
            NovelBook book = NovelBook.fromText(String.join("\n", text.lines), text.headings);
            if (book.chapters().size() > 10000) throw new IOException("EPUB 章节过多（最多 10000 个）。");
            return new Imported(book, title);
        } catch (ZipException e) {
            throw new IOException("EPUB 压缩包损坏或格式无效。", e);
        }
    }

    private static String normalizeMediaType(String mediaType) {
        if (mediaType == null) return "";
        int semi = mediaType.indexOf(';');
        String base = semi >= 0 ? mediaType.substring(0, semi) : mediaType;
        return base.strip().toLowerCase(Locale.ROOT);
    }

    private static boolean isSkippableSpineMediaType(String mediaType) {
        return mediaType.startsWith("image/") || "text/css".equals(mediaType);
    }

    private static void rejectEncrypted(Set<String> paths, String path) throws IOException {
        if (paths.contains(path)) throw new IOException("此 EPUB 的正文或目录已加密，暂不支持 DRM 加密书籍。");
    }

    private static void addToc(Map<Target, String> toc, String base, String href, String title) throws IOException {
        if (!href.isBlank() && !clean(title).isEmpty()) toc.putIfAbsent(target(base, href), label(title));
    }

    // Resolve percent-encoded paths and fragments without permitting access outside the ZIP.
    private static Target target(String base, String href) throws IOException {
        try {
            String safeHref = escapeHref(href.strip());
            URI uri = URI.create(safeHref);
            if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getQuery() != null) throw new IllegalArgumentException();
            String path = uri.getPath();
            if (path == null || path.startsWith("/") || path.contains("\\") || path.indexOf('\0') >= 0) throw new IllegalArgumentException();
            String joined = path.isEmpty() ? base : base.substring(0, Math.max(0, base.lastIndexOf('/') + 1)) + path;
            Deque<String> parts = new ArrayDeque<>();
            for (String part : joined.split("/")) {
                if (part.equals("..")) { if (parts.isEmpty()) throw new IllegalArgumentException(); parts.removeLast(); }
                else if (!part.isEmpty() && !part.equals(".")) parts.addLast(part);
            }
            if (parts.isEmpty()) throw new IllegalArgumentException();
            return new Target(String.join("/", parts), Objects.requireNonNullElse(uri.getFragment(), ""));
        } catch (IllegalArgumentException e) { throw new IOException("EPUB 包含无效或外部资源路径。", e); }
    }

    private static String escapeHref(String href) {
        var sb = new StringBuilder(href.length());
        for (int i = 0; i < href.length();) {
            int cp = href.codePointAt(i);
            i += Character.charCount(cp);
            if (cp > 0x7F || cp == ' ' || cp == '[' || cp == ']' || cp == '{' || cp == '}'
                    || cp == '^' || cp == '`' || cp == '<' || cp == '>' || cp == '"' || cp == '|') {
                for (byte b : new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8)) {
                    sb.append('%');
                    sb.append(Character.toUpperCase(Character.forDigit((b >> 4) & 0xF, 16)));
                    sb.append(Character.toUpperCase(Character.forDigit(b & 0xF, 16)));
                }
            } else {
                sb.appendCodePoint(cp);
            }
        }
        return sb.toString();
    }

    private static Set<String> tokens(String value) { return new HashSet<>(Arrays.asList(value.strip().split("\\s+"))); }
    private static String label(String value) {
        String text = clean(value);
        return text.codePointCount(0, text.length()) > 200
                ? text.substring(0, text.offsetByCodePoints(0, 199)) + "…" : text;
    }
    private static String clean(String value) {
        return value.replace('\u00a0', ' ').replaceAll("[\\p{Cntrl}\\s\\p{Z}]+", " ").strip();
    }
    private static List<Element> elements(Node node, String name) {
        NodeList nodes = node instanceof Document d ? d.getElementsByTagNameNS("*", name)
                : ((Element) node).getElementsByTagNameNS("*", name);
        List<Element> result = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) result.add((Element) nodes.item(i));
        return result;
    }
    private static Element child(Element parent, String name) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling())
            if (n instanceof Element e && name.equals(e.getLocalName())) return e;
        return null;
    }

    private static String decodeHtmlBytes(byte[] raw) throws IOException {
        if (raw.length >= 2) {
            if ((raw[0] & 0xFF) == 0xFE && (raw[1] & 0xFF) == 0xFF) return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16BE);
            if ((raw[0] & 0xFF) == 0xFF && (raw[1] & 0xFF) == 0xFE) return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16LE);
        }
        String asciiHead = new String(raw, 0, Math.min(raw.length, 2048), StandardCharsets.ISO_8859_1);
        Matcher m = META_CHARSET.matcher(asciiHead);
        if (!m.find()) m = XML_ENCODING.matcher(asciiHead);
        if (m.find()) {
            try {
                Charset cs = Charset.forName(m.group(1).strip());
                return new String(raw, cs);
            } catch (Exception ignored) { }
        }
        try {
            return TextEncoding.decode(raw, TextEncoding.AUTO).text();
        } catch (IOException ignored) {
            return new String(raw, StandardCharsets.UTF_8);
        }
    }

    private static final class Source {
        final ZipFile zip;
        final Runnable check;
        final Map<String, ZipEntry> exactEntries = new HashMap<>();
        final Map<String, ZipEntry> decodedEntries = new HashMap<>();
        final Map<String, ZipEntry> lowerEntries = new HashMap<>();
        int total;

        Source(ZipFile zip, Runnable check) throws IOException {
            this.zip = zip; this.check = check;
            if (zip.size() > 10000) throw new IOException("EPUB 内部文件过多（最多 10000 个）。");
            Set<String> names = new HashSet<>();
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                check.run();
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!entry.isDirectory() && !names.add(name)) throw new IOException("EPUB 包含重名资源。");
                if (entry.isDirectory()) continue;
                exactEntries.putIfAbsent(name, entry);
                try { decodedEntries.putIfAbsent(URLDecoder.decode(name, StandardCharsets.UTF_8), entry); }
                catch (IllegalArgumentException ignored) { }
                lowerEntries.putIfAbsent(name.toLowerCase(Locale.ROOT), entry);
            }
        }

        boolean hasEntry(String path) { return resolveEntry(path) != null; }

        private ZipEntry resolveEntry(String path) {
            ZipEntry entry = zip.getEntry(path);
            if (entry != null && !entry.isDirectory()) return entry;
            entry = exactEntries.get(path);
            if (entry != null) return entry;
            entry = decodedEntries.get(path);
            if (entry != null) return entry;
            try {
                String decoded = URLDecoder.decode(path, StandardCharsets.UTF_8);
                entry = exactEntries.get(decoded);
                if (entry != null) return entry;
                entry = decodedEntries.get(decoded);
                if (entry != null) return entry;
                entry = lowerEntries.get(decoded.toLowerCase(Locale.ROOT));
                if (entry != null) return entry;
            } catch (IllegalArgumentException ignored) { }
            return lowerEntries.get(path.toLowerCase(Locale.ROOT));
        }

        byte[] readBytes(String path) throws IOException {
            check.run();
            ZipEntry entry = resolveEntry(path);
            if (entry == null || entry.isDirectory()) throw new IOException("EPUB 缺少资源：" + path);
            if (entry.getSize() > MAX_RESOURCE_BYTES) throw new IOException("EPUB 单个文本资源超过 8 MiB。");
            try (InputStream in = zip.getInputStream(entry); var out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int count; (count = in.read(buffer)) != -1;) {
                    check.run(); total += count;
                    if (out.size() + count > MAX_RESOURCE_BYTES || total > MAX_TOTAL_BYTES)
                        throw new IOException("EPUB 解压文本超过限制（单个 8 MiB，总计 40 MiB）。");
                    out.write(buffer, 0, count);
                }
                return out.toByteArray();
            }
        }

        Document xml(String path) throws IOException {
            return parseXmlBytes(path, readBytes(path));
        }

        Document parseXmlBytes(String path, byte[] bytes) throws IOException {
            byte[] prepared = preprocessXmlBytes(bytes);
            try {
                var factory = DocumentBuilderFactory.newDefaultInstance();
                factory.setNamespaceAware(true);
                factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
                factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
                factory.setAttribute("jdk.xml.maxElementDepth", "128");
                factory.setXIncludeAware(false);
                factory.setExpandEntityReferences(false);
                var builder = factory.newDocumentBuilder();
                builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
                builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
                    @Override public void error(SAXParseException e) throws SAXException { throw e; }
                    @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
                });
                Document doc = builder.parse(new ByteArrayInputStream(prepared));
                if (doc.getDoctype() != null && doc.getDoctype().getInternalSubset() != null
                        && !doc.getDoctype().getInternalSubset().isBlank())
                    throw new IOException("EPUB 不支持自定义 XML 实体。");
                check.run();
                return doc;
            } catch (javax.xml.parsers.ParserConfigurationException | SAXException e) {
                throw new XmlParseException("EPUB XML/XHTML 资源损坏或不受支持：" + path, e);
            }
        }

        private byte[] preprocessXmlBytes(byte[] bytes) throws IOException {
            if (bytes.length >= 2) {
                if ((bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
                    String utf16 = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
                    if (XML_ENTITY_DECL.matcher(utf16).find()) throw new IOException("EPUB 不支持自定义 XML 实体。");
                    return bytes;
                }
                if ((bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
                    String utf16 = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
                    if (XML_ENTITY_DECL.matcher(utf16).find()) throw new IOException("EPUB 不支持自定义 XML 实体。");
                    return bytes;
                }
            }
            int skip = (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) ? 3 : 0;
            String utf8 = new String(bytes, skip, bytes.length - skip, StandardCharsets.UTF_8);
            if (XML_ENTITY_DECL.matcher(utf8).find()) throw new IOException("EPUB 不支持自定义 XML 实体。");
            String stripped = stripInvalidXmlChars(utf8).stripLeading();
            // Only replace HTML entities when input is UTF-8/ASCII (not declared non-UTF-8 encoding).
            Matcher enc = XML_ENCODING.matcher(stripped.substring(0, Math.min(stripped.length(), 256)));
            if (enc.find() && !"utf-8".equalsIgnoreCase(enc.group(1)) && !"utf8".equalsIgnoreCase(enc.group(1))) {
                return bytes;
            }
            String normalized = replaceHtmlNamedEntities(stripped);
            return normalized.getBytes(StandardCharsets.UTF_8);
        }

        private static String stripInvalidXmlChars(String input) {
            var sb = new StringBuilder(input.length());
            for (int i = 0; i < input.length();) {
                int cp = input.codePointAt(i);
                i += Character.charCount(cp);
                if (cp == 0x9 || cp == 0xA || cp == 0xD || (cp >= 0x20 && cp <= 0xD7FF)
                        || (cp >= 0xE000 && cp <= 0xFFFD) || (cp >= 0x10000 && cp <= 0x10FFFF)) {
                    sb.appendCodePoint(cp);
                }
            }
            return sb.toString();
        }
    }

    private static String replaceHtmlNamedEntities(String text) {
        Matcher m = NAMED_ENTITY.matcher(text);
        if (!m.find()) return text;
        var sb = new StringBuilder(text.length());
        do {
            String name = m.group(1);
            if ("amp".equals(name) || "lt".equals(name) || "gt".equals(name) || "quot".equals(name) || "apos".equals(name)) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            } else {
                Integer code = HTML_ENTITIES.get(name);
                if (code != null) {
                    String replacement = code == 0 ? "" : "&#" + code + ";";
                    m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
                } else {
                    m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
                }
            }
        } while (m.find());
        m.appendTail(sb);
        return sb.toString();
    }

    private static final class Text {
        final List<String> lines = new ArrayList<>();
        final Map<Integer, String> headings = new LinkedHashMap<>();
        final StringBuilder line = new StringBuilder();
        final Runnable check;
        int bytes;
        String pending;
        Text(Runnable check) { this.check = check; }
        void flush() throws IOException {
            String s = clean(line.toString()); line.setLength(0);
            if (s.isEmpty()) return;
            bytes += s.getBytes(StandardCharsets.UTF_8).length + 1;
            if (bytes > NovelBook.MAX_BYTES) throw new IOException("EPUB 提取正文超过 20 MiB，请先拆分书籍。");
            if (pending != null && !pending.isBlank()) {
                if (headings.size() >= 10000) throw new IOException("EPUB 章节过多（最多 10000 个）。");
                headings.put(lines.size(), pending); pending = null;
            }
            lines.add(s);
        }
        void walk(Node node, String path, Map<Target, String> toc, int depth) throws IOException {
            check.run();
            if (depth > 128) throw new IOException("EPUB 正文嵌套过深。");
            if (node.getNodeType() == Node.ENTITY_REFERENCE_NODE) {
                // Standard XHTML named entities may refer to its external DTD; never fetch it.
                Integer code = HTML_ENTITIES.get(node.getNodeName());
                if (code == null) throw new IOException("EPUB 含不支持的字符实体：" + node.getNodeName());
                if (code != 0) line.appendCodePoint(code);
                return;
            }
            if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
                line.append(node.getNodeValue()); return;
            }
            if (!(node instanceof Element e)) return;
            String tag = Objects.requireNonNullElse(e.getLocalName(), e.getTagName()).toLowerCase(Locale.ROOT);
            if (Set.of("script", "style", "head", "nav", "svg", "img", "audio", "video", "rt", "rp").contains(tag)
                    || e.hasAttribute("hidden") || e.getAttribute("aria-hidden").equals("true")) return;
            boolean heading = tag.matches("h[1-6]");
            boolean block = heading || Set.of("p", "div", "section", "article", "blockquote", "li", "ul", "ol", "pre", "br", "hr", "tr", "dt", "dd").contains(tag);
            String label = e.hasAttribute("id") ? toc.get(new Target(path, e.getAttribute("id"))) : null;
            if (block || label != null) flush();
            if (label != null) pending = label;
            else if (heading && pending == null) pending = label(e.getTextContent());
            for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) walk(n, path, toc, depth + 1);
            if (block) flush();
            else if (tag.equals("td") || tag.equals("th")) line.append(' ');
        }

        void walkLenientHtml(String html, String path, Map<Target, String> toc) throws IOException {
            int depth = 0;
            int skipDepth = 0;
            String skipTag = "";
            boolean inHeading = false;
            StringBuilder headingBuf = new StringBuilder();
            String headingPending = null;
            Set<String> voidTags = Set.of("br", "hr", "img", "meta", "link", "input", "source", "wbr", "col", "area", "base", "embed", "param", "track");
            Set<String> skipTags = Set.of("script", "style", "head", "nav", "svg", "audio", "video", "rt", "rp");
            Set<String> blockTags = Set.of("p", "div", "section", "article", "blockquote", "li", "ul", "ol", "pre", "br", "hr", "tr", "dt", "dd", "h1", "h2", "h3", "h4", "h5", "h6");

            for (int i = 0; i < html.length();) {
                check.run();
                char ch = html.charAt(i);
                if (ch == '<') {
                    if (html.startsWith("<!--", i)) {
                        int end = html.indexOf("-->", i + 4);
                        i = end < 0 ? html.length() : end + 3;
                        continue;
                    }
                    int close = findTagEnd(html, i + 1);
                    if (close < 0) {
                        if (skipDepth == 0) { line.append(ch); if (inHeading) headingBuf.append(ch); }
                        i++;
                        continue;
                    }
                    String rawTag = html.substring(i + 1, close).strip();
                    i = close + 1;
                    if (rawTag.isEmpty() || rawTag.startsWith("!") || rawTag.startsWith("?")) continue;
                    boolean closing = rawTag.startsWith("/");
                    boolean selfClosing = rawTag.endsWith("/") || voidTags.contains(tagName(closing ? rawTag.substring(1) : rawTag));
                    String name = tagName(closing ? rawTag.substring(1) : rawTag);
                    if (skipDepth > 0) {
                        if (closing && name.equals(skipTag)) skipDepth--;
                        else if (!closing && !selfClosing && name.equals(skipTag)) skipDepth++;
                        continue;
                    }
                    if (!closing) {
                        if (!selfClosing) {
                            depth++;
                            if (depth > 128) throw new IOException("EPUB 正文嵌套过深。");
                        }
                        if (skipTags.contains(name) || hasAttrFlag(rawTag, "hidden") || "true".equalsIgnoreCase(attrValue(rawTag, "aria-hidden"))) {
                            if (!selfClosing) {
                                skipDepth = 1;
                                skipTag = name;
                            }
                            continue;
                        }
                        String id = attrValue(rawTag, "id");
                        String tocLabel = id.isEmpty() ? null : toc.get(new Target(path, id));
                        boolean heading = name.matches("h[1-6]");
                        boolean block = blockTags.contains(name);
                        if (block || tocLabel != null) flush();
                        if (tocLabel != null) pending = tocLabel;
                        if (heading) {
                            inHeading = true;
                            headingBuf.setLength(0);
                            headingPending = tocLabel;
                        }
                    } else {
                        if (depth > 0) depth--;
                        if (inHeading && name.matches("h[1-6]")) {
                            if (pending == null && headingPending == null) {
                                String label = label(headingBuf.toString());
                                if (!label.isEmpty()) pending = label;
                            }
                            inHeading = false;
                            flush();
                        } else if (blockTags.contains(name)) {
                            flush();
                        } else if ("td".equals(name) || "th".equals(name)) {
                            line.append(' ');
                        }
                    }
                    continue;
                }
                if (skipDepth > 0) {
                    i++;
                    continue;
                }
                if (ch == '&') {
                    int semi = html.indexOf(';', i + 1);
                    if (semi > i && semi - i <= 16) {
                        String decoded = decodeHtmlEntity(html.substring(i + 1, semi));
                        if (decoded != null) {
                            line.append(decoded);
                            if (inHeading) headingBuf.append(decoded);
                            i = semi + 1;
                            continue;
                        }
                    }
                }
                line.append(ch);
                if (inHeading) headingBuf.append(ch);
                i++;
            }
        }
    }

    private static int findTagEnd(String html, int from) {
        char quote = 0;
        for (int i = from; i < html.length() && i - from < 8192; i++) {
            char c = html.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i;
            }
        }
        return -1;
    }

    private static String tagName(String raw) {
        int end = 0;
        while (end < raw.length() && !Character.isWhitespace(raw.charAt(end)) && raw.charAt(end) != '/') end++;
        String full = raw.substring(0, end).toLowerCase(Locale.ROOT);
        int colon = full.indexOf(':');
        return colon >= 0 ? full.substring(colon + 1) : full;
    }

    private static String attrValue(String rawTag, String attrName) {
        Matcher m = Pattern.compile("(?i)(?:^|\\s)" + Pattern.quote(attrName) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))").matcher(rawTag);
        if (!m.find()) return "";
        if (m.group(1) != null) return m.group(1);
        if (m.group(2) != null) return m.group(2);
        return Objects.requireNonNullElse(m.group(3), "");
    }

    private static boolean hasAttrFlag(String rawTag, String attrName) {
        return Pattern.compile("(?i)(?:^|\\s)" + Pattern.quote(attrName) + "(?:\\s|=|/|$)").matcher(rawTag).find();
    }

    private static String decodeHtmlEntity(String entity) {
        if (entity.startsWith("#x") || entity.startsWith("#X")) {
            try {
                int cp = Integer.parseInt(entity.substring(2), 16);
                return Character.isValidCodePoint(cp) && !Character.isISOControl(cp) ? new String(Character.toChars(cp)) : " ";
            } catch (NumberFormatException e) { return null; }
        }
        if (entity.startsWith("#")) {
            try {
                int cp = Integer.parseInt(entity.substring(1));
                return Character.isValidCodePoint(cp) && !Character.isISOControl(cp) ? new String(Character.toChars(cp)) : " ";
            } catch (NumberFormatException e) { return null; }
        }
        return switch (entity) {
            case "amp" -> "&";
            case "lt" -> "<";
            case "gt" -> ">";
            case "quot" -> "\"";
            case "apos" -> "'";
            default -> {
                Integer cp = HTML_ENTITIES.get(entity);
                if (cp == null) yield null;
                yield cp == 0 ? "" : new String(Character.toChars(cp));
            }
        };
    }

    private static Map<String, Integer> buildHtmlEntities() {
        Map<String, Integer> map = new HashMap<>();
        map.put("nbsp", 0x00A0); map.put("iexcl", 0x00A1); map.put("cent", 0x00A2); map.put("pound", 0x00A3);
        map.put("curren", 0x00A4); map.put("yen", 0x00A5); map.put("brvbar", 0x00A6); map.put("sect", 0x00A7);
        map.put("uml", 0x00A8); map.put("copy", 0x00A9); map.put("ordf", 0x00AA); map.put("laquo", 0x00AB);
        map.put("not", 0x00AC); map.put("shy", 0); map.put("reg", 0x00AE); map.put("macr", 0x00AF);
        map.put("deg", 0x00B0); map.put("plusmn", 0x00B1); map.put("sup2", 0x00B2); map.put("sup3", 0x00B3);
        map.put("acute", 0x00B4); map.put("micro", 0x00B5); map.put("para", 0x00B6); map.put("middot", 0x00B7);
        map.put("cedil", 0x00B8); map.put("sup1", 0x00B9); map.put("ordm", 0x00BA); map.put("raquo", 0x00BB);
        map.put("frac14", 0x00BC); map.put("frac12", 0x00BD); map.put("frac34", 0x00BE); map.put("iquest", 0x00BF);
        map.put("times", 0x00D7); map.put("divide", 0x00F7);
        map.put("ensp", 0x2002); map.put("emsp", 0x2003); map.put("thinsp", 0x2009);
        map.put("zwnj", 0); map.put("zwj", 0); map.put("lrm", 0); map.put("rlm", 0);
        map.put("ndash", 0x2013); map.put("mdash", 0x2014); map.put("lsquo", 0x2018); map.put("rsquo", 0x2019);
        map.put("sbquo", 0x201A); map.put("ldquo", 0x201C); map.put("rdquo", 0x201D); map.put("bdquo", 0x201E);
        map.put("dagger", 0x2020); map.put("Dagger", 0x2021); map.put("bull", 0x2022); map.put("hellip", 0x2026);
        map.put("permil", 0x2030); map.put("prime", 0x2032); map.put("Prime", 0x2033);
        map.put("lsaquo", 0x2039); map.put("rsaquo", 0x203A); map.put("oline", 0x203E); map.put("frasl", 0x2044);
        map.put("euro", 0x20AC); map.put("trade", 0x2122);
        map.put("larr", 0x2190); map.put("uarr", 0x2191); map.put("rarr", 0x2192); map.put("darr", 0x2193); map.put("harr", 0x2194);
        map.put("minus", 0x2212); map.put("radic", 0x221A); map.put("infin", 0x221E);
        map.put("ne", 0x2260); map.put("equiv", 0x2261); map.put("le", 0x2264); map.put("ge", 0x2265); map.put("approx", 0x2248);
        map.put("spades", 0x2660); map.put("clubs", 0x2663); map.put("hearts", 0x2665); map.put("diams", 0x2666);
        map.put("Agrave", 0x00C0); map.put("Aacute", 0x00C1); map.put("Acirc", 0x00C2); map.put("Atilde", 0x00C3); map.put("Auml", 0x00C4);
        map.put("Egrave", 0x00C8); map.put("Eacute", 0x00C9); map.put("Ecirc", 0x00CA); map.put("Euml", 0x00CB);
        map.put("Igrave", 0x00CC); map.put("Iacute", 0x00CD); map.put("Icirc", 0x00CE); map.put("Iuml", 0x00CF);
        map.put("Ntilde", 0x00D1); map.put("Ograve", 0x00D2); map.put("Oacute", 0x00D3); map.put("Ocirc", 0x00D4); map.put("Ouml", 0x00D6);
        map.put("Ugrave", 0x00D9); map.put("Uacute", 0x00DA); map.put("Ucirc", 0x00DB); map.put("Uuml", 0x00DC);
        map.put("agrave", 0x00E0); map.put("aacute", 0x00E1); map.put("acirc", 0x00E2); map.put("atilde", 0x00E3); map.put("auml", 0x00E4);
        map.put("ccedil", 0x00E7); map.put("egrave", 0x00E8); map.put("eacute", 0x00E9); map.put("ecirc", 0x00EA); map.put("euml", 0x00EB);
        map.put("igrave", 0x00EC); map.put("iacute", 0x00ED); map.put("icirc", 0x00EE); map.put("iuml", 0x00EF);
        map.put("ntilde", 0x00F1); map.put("ograve", 0x00F2); map.put("oacute", 0x00F3); map.put("ocirc", 0x00F4); map.put("ouml", 0x00F6);
        map.put("ugrave", 0x00F9); map.put("uacute", 0x00FA); map.put("ucirc", 0x00FB); map.put("uuml", 0x00FC);
        map.put("alpha", 0x03B1); map.put("beta", 0x03B2); map.put("gamma", 0x03B3); map.put("delta", 0x03B4);
        map.put("theta", 0x03B8); map.put("lambda", 0x03BB); map.put("mu", 0x03BC); map.put("pi", 0x03C0);
        map.put("sigma", 0x03C3); map.put("omega", 0x03C9);
        return Map.copyOf(map);
    }
}
