package dev.novelinlay;

import org.w3c.dom.*;
import org.xml.sax.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Offline EPUB 2/3 text import. Resources are read in place, never extracted or executed. */
final class EpubBook {
    static final long MAX_ARCHIVE_BYTES = 50L * 1024 * 1024;
    static final int MAX_RESOURCE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_TOTAL_BYTES = 40 * 1024 * 1024;
    record Imported(NovelBook book, String title) { }
    private record Item(String path, String mediaType, boolean nav) { }
    private record Target(String path, String fragment) { }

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
                Item item = new Item(target(opf, e.getAttribute("href")).path(), e.getAttribute("media-type"),
                        tokens(e.getAttribute("properties")).contains("nav"));
                if (items.put(e.getAttribute("id"), item) != null) throw new IOException("EPUB 的资源编号重复。");
            }
            Set<String> encrypted = new HashSet<>();
            if (zip.getEntry("META-INF/encryption.xml") != null) {
                for (Element e : elements(source.xml("META-INF/encryption.xml"), "CipherReference")) {
                    encrypted.add(target("", e.getAttribute("URI")).path());
                }
            }
            List<Element> spines = elements(pkg, "spine");
            if (spines.isEmpty()) throw new IOException("EPUB 缺少阅读顺序（spine）。");
            var toc = new LinkedHashMap<Target, String>();
            for (Item item : items.values()) {
                if (!item.nav()) continue;
                rejectEncrypted(encrypted, item.path());
                for (Element nav : elements(source.xml(item.path()), "nav")) {
                    if (!tokens(nav.getAttributeNS("http://www.idpf.org/2007/ops", "type")).contains("toc")) continue;
                    for (Element link : elements(nav, "a")) addToc(toc, item.path(), link.getAttribute("href"), link.getTextContent());
                }
            }
            if (toc.isEmpty()) {
                Item ncx = items.get(spines.getFirst().getAttribute("toc"));
                if (ncx != null) {
                    rejectEncrypted(encrypted, ncx.path());
                    for (Element point : elements(source.xml(ncx.path()), "navPoint")) {
                        Element content = child(point, "content"), label = child(point, "navLabel");
                        if (content != null && label != null) addToc(toc, ncx.path(), content.getAttribute("src"), label.getTextContent());
                    }
                }
            }
            var text = new Text(checkCanceled);
            Set<String> visited = new HashSet<>();
            for (Element ref : elements(spines.getFirst(), "itemref")) {
                checkCanceled.run();
                if (ref.getAttribute("linear").equals("no")) continue;
                Item item = items.get(ref.getAttribute("idref"));
                if (item == null) throw new IOException("EPUB 阅读顺序引用了不存在的资源。");
                if (item.nav() || !visited.add(item.path())) continue;
                rejectEncrypted(encrypted, item.path());
                if (!item.mediaType().equals("application/xhtml+xml")) {
                    throw new IOException("此 EPUB 含不支持的正文格式：" + item.mediaType() + "。请使用文字型 EPUB。");
                }
                Document html = source.xml(item.path());
                List<Element> bodies = elements(html, "body");
                if (bodies.isEmpty()) throw new IOException("EPUB 正文缺少 body。");
                text.flush();
                text.pending = toc.get(new Target(item.path(), ""));
                text.walk(bodies.getFirst(), item.path(), toc, 0);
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

    private static void rejectEncrypted(Set<String> paths, String path) throws IOException {
        if (paths.contains(path)) throw new IOException("此 EPUB 的正文或目录已加密，暂不支持 DRM 加密书籍。");
    }

    private static void addToc(Map<Target, String> toc, String base, String href, String title) throws IOException {
        if (!href.isBlank() && !clean(title).isEmpty()) toc.putIfAbsent(target(base, href), label(title));
    }

    // Resolve percent-encoded paths and fragments without permitting access outside the ZIP.
    private static Target target(String base, String href) throws IOException {
        try {
            URI uri = URI.create(href.replace(" ", "%20"));
            if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getQuery() != null) throw new IllegalArgumentException();
            String path = uri.getPath();
            if (path.startsWith("/") || path.contains("\\") || path.indexOf('\0') >= 0) throw new IllegalArgumentException();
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

    private static Set<String> tokens(String value) { return new HashSet<>(Arrays.asList(value.strip().split("\\s+"))); }
    private static String label(String value) {
        String text = clean(value);
        return text.codePointCount(0, text.length()) > 200
                ? text.substring(0, text.offsetByCodePoints(0, 199)) + "…" : text;
    }
    private static String clean(String value) { return value.replace('\u00a0', ' ').replaceAll("[\\s\\p{Z}]+", " ").strip(); }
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

    private static final class Source {
        final ZipFile zip;
        final Runnable check;
        int total;
        Source(ZipFile zip, Runnable check) throws IOException {
            this.zip = zip; this.check = check;
            if (zip.size() > 10000) throw new IOException("EPUB 内部文件过多（最多 10000 个）。");
            Set<String> names = new HashSet<>();
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                check.run();
                if (!names.add(entries.nextElement().getName())) throw new IOException("EPUB 包含重名资源。");
            }
        }
        Document xml(String path) throws IOException {
            check.run();
            ZipEntry entry = zip.getEntry(path);
            if (entry == null || entry.isDirectory()) throw new IOException("EPUB 缺少资源：" + path);
            if (entry.getSize() > MAX_RESOURCE_BYTES) throw new IOException("EPUB 单个文本资源超过 8 MiB。");
            byte[] bytes;
            try (InputStream in = zip.getInputStream(entry); var out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int count; (count = in.read(buffer)) != -1;) {
                    check.run(); total += count;
                    if (out.size() + count > MAX_RESOURCE_BYTES || total > MAX_TOTAL_BYTES)
                        throw new IOException("EPUB 解压文本超过限制（单个 8 MiB，总计 40 MiB）。");
                    out.write(buffer, 0, count);
                }
                bytes = out.toByteArray();
            }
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
                Document doc = builder.parse(new ByteArrayInputStream(bytes));
                if (doc.getDoctype() != null && doc.getDoctype().getInternalSubset() != null
                        && !doc.getDoctype().getInternalSubset().isBlank())
                    throw new IOException("EPUB 不支持自定义 XML 实体。");
                check.run();
                return doc;
            } catch (javax.xml.parsers.ParserConfigurationException | SAXException e) {
                throw new IOException("EPUB XML/XHTML 资源损坏或不受支持：" + path, e);
            }
        }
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
            bytes += s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1;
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
                String value = switch (node.getNodeName()) {
                    case "nbsp" -> " "; case "mdash" -> "—"; case "ndash" -> "–";
                    case "hellip" -> "…"; case "ldquo" -> "“"; case "rdquo" -> "”";
                    case "lsquo" -> "‘"; case "rsquo" -> "’"; case "copy" -> "©"; case "shy" -> "";
                    default -> throw new IOException("EPUB 含不支持的字符实体：" + node.getNodeName());
                };
                line.append(value); return;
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
    }
}
