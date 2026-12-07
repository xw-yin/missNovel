package dev.novelinlay;

import org.w3c.dom.*;
import org.xml.sax.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Offline FictionBook 2.0 (.fb2 / .fb2.zip) text import. */
final class Fb2Book {
    static final long MAX_ARCHIVE_BYTES = 50L * 1024 * 1024;
    static final int MAX_XML_BYTES = 20 * 1024 * 1024;
    private static final int MAX_CHAPTERS = 10000;

    static BookImporter.Imported read(Path path, String fallbackTitle, Runnable checkCanceled) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("请选择本地 FB2 文件。");
        long size = Files.size(path);
        if (size > MAX_ARCHIVE_BYTES) throw new IOException("FB2 文件不能超过 50 MiB。");
        checkCanceled.run();
        byte[] xmlBytes = isZipFile(path) ? readZipFb2(path, checkCanceled) : readPlainFb2(path, size, checkCanceled);
        Document doc = parseXml(xmlBytes);
        checkCanceled.run();
        String title = extractTitle(doc);
        if (title.isEmpty()) title = fallbackTitle != null && !fallbackTitle.isBlank() ? fallbackTitle : path.getFileName().toString();
        var collector = new Collector(checkCanceled);
        List<Element> bodies = directChildren(doc.getDocumentElement(), "body");
        if (bodies.isEmpty()) bodies = elements(doc, "body");
        boolean hasMainBody = bodies.stream().anyMatch(b -> !"notes".equalsIgnoreCase(b.getAttribute("name")));
        for (Element body : bodies) {
            if (hasMainBody && "notes".equalsIgnoreCase(body.getAttribute("name"))) continue;
            collector.walk(body, 0);
        }
        collector.flush();
        if (collector.lines.isEmpty()) throw new IOException("FB2 中没有可阅读的文字。");
        NovelBook book = NovelBook.fromText(String.join("\n", collector.lines), collector.headings);
        if (book.chapters().size() > MAX_CHAPTERS) throw new IOException("FB2 章节过多（最多 10000 个）。");
        return new BookImporter.Imported(book, title);
    }

    private static boolean isZipFile(Path path) throws IOException {
        if (path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) return true;
        byte[] header = new byte[4];
        try (InputStream in = Files.newInputStream(path)) {
            int n = in.readNBytes(header, 0, 4);
            return n == 4 && header[0] == 'P' && header[1] == 'K' && header[2] == 3 && header[3] == 4;
        }
    }

    private static byte[] readPlainFb2(Path path, long size, Runnable checkCanceled) throws IOException {
        if (size > MAX_XML_BYTES) throw new IOException("FB2 文件超过 20 MiB，请先拆分或压缩。");
        try (InputStream in = Files.newInputStream(path)) {
            return readBounded(in, MAX_XML_BYTES, "FB2 文件超过 20 MiB。", checkCanceled);
        }
    }

    private static byte[] readZipFb2(Path path, Runnable checkCanceled) throws IOException {
        try (var zip = new ZipFile(path.toFile())) {
            if (zip.size() > 100) throw new IOException("FB2.ZIP 内部文件过多。");
            ZipEntry target = null;
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                checkCanceled.run();
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory() && entry.getName().toLowerCase(Locale.ROOT).endsWith(".fb2")) {
                    target = entry;
                    break;
                }
            }
            if (target == null) throw new IOException("ZIP 压缩包中未找到 .fb2 正文文件。");
            if (target.getSize() > MAX_XML_BYTES) throw new IOException("FB2 解压正文超过 20 MiB。");
            try (InputStream in = zip.getInputStream(target)) {
                return readBounded(in, MAX_XML_BYTES, "FB2 解压正文超过 20 MiB。", checkCanceled);
            }
        } catch (ZipException e) {
            throw new IOException("FB2.ZIP 压缩包损坏或格式无效。", e);
        }
    }

    private static byte[] readBounded(InputStream in, int limit, String oversizedMessage, Runnable checkCanceled) throws IOException {
        var out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = in.read(buffer)) != -1;) {
            checkCanceled.run();
            if (out.size() + count > limit) throw new IOException(oversizedMessage);
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }

    private static Document parseXml(byte[] bytes) throws IOException {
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
                    && !doc.getDoctype().getInternalSubset().isBlank()) {
                throw new IOException("FB2 不支持自定义 XML 实体。");
            }
            return doc;
        } catch (javax.xml.parsers.ParserConfigurationException | SAXException e) {
            throw new IOException("FB2 XML 格式损坏或不受支持。", e);
        }
    }

    private static String extractTitle(Document doc) {
        for (Element desc : elements(doc, "description")) {
            for (Element info : elements(desc, "title-info")) {
                for (Element bookTitle : elements(info, "book-title")) {
                    String title = label(bookTitle.getTextContent());
                    if (!title.isEmpty()) return title;
                }
            }
        }
        return "";
    }

    private static List<Element> elements(Node node, String name) {
        NodeList nodes = node instanceof Document d ? d.getElementsByTagNameNS("*", name)
                : ((Element) node).getElementsByTagNameNS("*", name);
        List<Element> result = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) result.add((Element) nodes.item(i));
        return result;
    }

    private static List<Element> directChildren(Element parent, String name) {
        if (parent == null) return List.of();
        List<Element> result = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && name.equalsIgnoreCase(localName(e))) result.add(e);
        }
        return result;
    }

    private static String localName(Element e) {
        return Objects.requireNonNullElse(e.getLocalName(), e.getTagName()).toLowerCase(Locale.ROOT);
    }

    private static String clean(String value) {
        return value.replace('\u00a0', ' ').replaceAll("[\\s\\p{Z}]+", " ").strip();
    }

    private static String label(String value) {
        String text = clean(value);
        return text.codePointCount(0, text.length()) > 200
                ? text.substring(0, text.offsetByCodePoints(0, 199)) + "…" : text;
    }

    private static final class Collector {
        final List<String> lines = new ArrayList<>();
        final Map<Integer, String> headings = new LinkedHashMap<>();
        final StringBuilder current = new StringBuilder();
        final Runnable checkCanceled;
        int bytes;
        String pendingHeading;

        Collector(Runnable checkCanceled) { this.checkCanceled = checkCanceled; }

        void flush() throws IOException {
            String s = clean(current.toString());
            current.setLength(0);
            if (s.isEmpty()) return;
            bytes += s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1;
            if (bytes > NovelBook.MAX_BYTES) throw new IOException("FB2 提取正文超过 20 MiB，请先拆分书籍。");
            if (pendingHeading != null && !pendingHeading.isBlank()) {
                if (headings.size() >= MAX_CHAPTERS) throw new IOException("FB2 章节过多（最多 10000 个）。");
                headings.put(lines.size(), pendingHeading);
                pendingHeading = null;
            }
            lines.add(s);
        }

        void walk(Node node, int depth) throws IOException {
            checkCanceled.run();
            if (depth > 128) throw new IOException("FB2 嵌套层数过深。");
            if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
                current.append(node.getNodeValue());
                return;
            }
            if (!(node instanceof Element e)) return;
            String tag = localName(e);
            if ("binary".equals(tag) || "image".equals(tag)) return;
            if ("empty-line".equals(tag)) {
                flush();
                return;
            }
            if ("title".equals(tag)) {
                flush();
                String titleText = label(collectText(e));
                if (!titleText.isEmpty() && pendingHeading == null) pendingHeading = titleText;
                for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) walk(n, depth + 1);
                flush();
                return;
            }
            boolean block = Set.of("p", "subtitle", "v", "text-author", "cite", "epigraph", "annotation", "section", "stanza")
                    .contains(tag);
            if (block) flush();
            for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) walk(n, depth + 1);
            if (block) flush();
        }

        private String collectText(Element root) {
            var sb = new StringBuilder();
            appendText(root, sb, 0);
            return sb.toString();
        }

        private void appendText(Node node, StringBuilder sb, int depth) {
            if (depth > 64) return;
            if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
                sb.append(node.getNodeValue());
                return;
            }
            if (!(node instanceof Element e)) return;
            String tag = localName(e);
            if ("p".equals(tag) && !sb.isEmpty()) sb.append(' ');
            for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) appendText(n, sb, depth + 1);
        }
    }
}
