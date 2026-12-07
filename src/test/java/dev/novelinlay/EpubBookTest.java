package dev.novelinlay;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.zip.*;

public final class EpubBookTest {
    private static final String XHTML = "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body>%s</body></html>";
    private static void check(boolean value, String label) { NovelBookTest.check(value, label); }
    static Map<String, String> fixture(boolean epub3) {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("mimetype", "application/epub+zip");
        files.put("META-INF/container.xml", """
                <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
                  <rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""");
        files.put("OPS/book.opf", """
                <package xmlns="http://www.idpf.org/2007/opf" version="%s" unique-identifier="id">
                 <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>星河旅行</dc:title><dc:identifier id="id">original-test</dc:identifier><dc:language>zh</dc:language></metadata>
                 <manifest>
                  <item id="second" href="Text/second.xhtml" media-type="application/xhtml+xml"/>
                  <item id="first" href="Text/first%%20chapter.xhtml" media-type="application/xhtml+xml"/>
                  <item id="extra" href="Text/extra.xhtml" media-type="application/xhtml+xml"/>
                  %s
                 </manifest>
                 <spine toc="ncx"><itemref idref="first"/><itemref idref="extra" linear="no"/><itemref idref="second"/></spine>
                </package>""".formatted(epub3 ? "3.0" : "2.0", epub3
                ? "<item id=\"nav\" href=\"nav.xhtml\" properties=\"nav\" media-type=\"application/xhtml+xml\"/>"
                : "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>"));
        files.put("OPS/Text/first chapter.xhtml", XHTML.formatted("<h1 id=\"start\">出发</h1><p>星光<strong>照亮</strong>旅途 &amp; 海洋。😀</p><p>" + "这是原创样本中的第一段旅程。".repeat(60) + "</p><script>禁止出现脚本</script><style>禁止出现样式</style><p hidden=\"hidden\">隐藏内容</p>"));
        files.put("OPS/Text/second.xhtml", XHTML.formatted("<div id=\"harbor\"><h2>抵达</h2><p>" + "这里是原创样本中的第二段旅程。".repeat(60) + "</p></div>"));
        files.put("OPS/Text/extra.xhtml", XHTML.formatted("<p>不属于线性正文</p>"));
        if (epub3) files.put("OPS/nav.xhtml", XHTML.formatted("<nav xmlns:epub=\"http://www.idpf.org/2007/ops\" epub:type=\"toc\"><ol><li><a href=\"Text/first%20chapter.xhtml#start\">晨光启程</a></li><li><a href=\"Text/second.xhtml#harbor\">远方港口</a></li></ol></nav>"));
        else files.put("OPS/toc.ncx", """
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap>
                <navPoint id="a"><navLabel><text>晨光启程</text></navLabel><content src="Text/first%20chapter.xhtml#start"/></navPoint>
                <navPoint id="b"><navLabel><text>远方港口</text></navLabel><content src="Text/second.xhtml#harbor"/></navPoint>
                </navMap></ncx>""");
        return files;
    }
    static void write(Path path, Map<String, String> files) throws IOException {
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var entry : files.entrySet()) {
                byte[] data = entry.getValue().getBytes(StandardCharsets.UTF_8);
                var ze = new ZipEntry(entry.getKey());
                if (entry.getKey().equals("mimetype")) {
                    var crc = new CRC32(); crc.update(data); ze.setMethod(ZipEntry.STORED);
                    ze.setSize(data.length); ze.setCompressedSize(data.length); ze.setCrc(crc.getValue());
                }
                out.putNextEntry(ze); out.write(data); out.closeEntry();
            }
        }
    }
    private static EpubBook.Imported read(Path path, Map<String, String> files) throws IOException {
        write(path, files); return EpubBook.read(path, () -> {});
    }
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("novel-epub-test");
        try {
            Path path = temp.resolve("sample.EPUB");
            for (boolean epub3 : List.of(false, true)) {
                var result = read(path, fixture(epub3));
                var book = result.book();
                byte[] original = Files.readAllBytes(path);
                EpubBook.read(path, () -> {});
                check(Arrays.equals(original, Files.readAllBytes(path)), "EPUB source bytes unchanged");
                check(result.title().equals("星河旅行"), "EPUB metadata title");
                check(book.text().indexOf("出发") < book.text().indexOf("抵达"), "spine order beats manifest and ZIP order");
                check(book.text().contains("星光照亮旅途 & 海洋。😀"), "inline text, entities and Unicode");
                check(!book.text().contains("禁止") && !book.text().contains("隐藏") && !book.text().contains("不属于"), "script/style/hidden/nonlinear exclusion");
                check(book.chapters().stream().map(NovelBook.Chapter::title).toList().equals(List.of("晨光启程", "远方港口")), "EPUB 2 NCX / EPUB 3 nav labels");
                check(book.pages().get(book.chapters().get(1).page()).equals("抵达"), "fragment chapter navigation");
                Path cache = temp.resolve("cache"); book.cache(cache);
                check(NovelShelf.read(cache, book.id()).equals(book), "EPUB chapters survive bookshelf cache roundtrip");
                check(EpubBook.read(path, () -> {}).book().id().equals(book.id()), "stable import identity");
                Files.write(cache.resolve(book.id() + ".chapters"), new byte[]{0, 1});
                NovelBookTest.expectFailure(() -> NovelShelf.read(cache, book.id()));
            }
            var legacy = NovelBook.fromText("第一章 老缓存\n旧版小说继续阅读。");
            Files.writeString(temp.resolve(legacy.id() + ".txt"), legacy.text());
            check(NovelShelf.read(temp, legacy.id()).equals(legacy), "legacy TXT cache without chapter sidecar");
            var sameFile = fixture(true);
            sameFile.put("OPS/nav.xhtml", XHTML.formatted("<nav xmlns:epub=\"http://www.idpf.org/2007/ops\" epub:type=\"toc\"><a href=\"Text/first%20chapter.xhtml#start\">起点</a><a href=\"Text/first%20chapter.xhtml#middle\">途中</a></nav>"));
            sameFile.put("OPS/Text/first chapter.xhtml", XHTML.formatted("<p id=\"start\">第一段</p><p id=\"middle\">第二段</p>"));
            var fragments = read(path, sameFile).book();
            check(fragments.chapters().get(0).title().equals("起点") && fragments.chapters().get(1).title().equals("途中")
                    && fragments.pages().get(fragments.chapters().get(1).page()).equals("第二段"), "multiple fragment chapters in one XHTML without heading tags");
            var files = fixture(true);
            files.remove("OPS/nav.xhtml");
            files.put("OPS/book.opf", files.get("OPS/book.opf").replace("properties=\"nav\"", ""));
            var noToc = read(path, files).book();
            check(noToc.chapters().stream().map(NovelBook.Chapter::title).toList().equals(List.of("出发", "抵达")), "heading fallback without navigation");
            files = fixture(true);
            files.put("OPS/Text/first chapter.xhtml", "<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" \"https://invalid.example/external.dtd\">" + XHTML.formatted("<h1 id=\"start\">出发</h1><p>A&nbsp;B&mdash;C</p>"));
            check(read(path, files).book().text().contains("A B—C"), "XHTML external doctype never fetched, common entities retained");
            files = fixture(true);
            files.put("META-INF/encryption.xml", "<encryption><EncryptedData><CipherData><CipherReference URI=\"OPS/Text/second.xhtml\"/></CipherData></EncryptedData></encryption>");
            Map<String,String> encrypted = files;
            NovelBookTest.expectFailure(() -> read(path, encrypted));
            files.put("META-INF/encryption.xml", "<encryption><CipherReference URI=\"OPS/font.otf\"/></encryption>");
            check(read(path, files).book().chapters().size() == 2, "font obfuscation does not block plain text");
            for (String invalid : List.of("../../../outside.xhtml", "https://example.com/book.xhtml", "%2e%2e/%2e%2e/outside.xhtml")) {
                var bad = fixture(true); bad.put("OPS/book.opf", bad.get("OPS/book.opf").replace("Text/second.xhtml", invalid));
                NovelBookTest.expectFailure(() -> read(path, bad));
            }
            var missing = fixture(true); missing.remove("OPS/Text/second.xhtml");
            NovelBookTest.expectFailure(() -> read(path, missing));
            var xxe = fixture(true);
            xxe.put("OPS/Text/second.xhtml", "<!DOCTYPE html [<!ENTITY secret SYSTEM \"file:///etc/passwd\">]>" + XHTML.formatted("<p>&secret;</p>"));
            NovelBookTest.expectFailure(() -> read(path, xxe));
            var empty = fixture(true);
            empty.put("OPS/Text/first chapter.xhtml", XHTML.formatted("<img src=\"cover.png\"/>"));
            empty.put("OPS/Text/second.xhtml", XHTML.formatted("<img src=\"cover.png\"/>"));
            NovelBookTest.expectFailure(() -> read(path, empty));
            var huge = fixture(true); huge.put("OPS/Text/second.xhtml", "a".repeat(EpubBook.MAX_RESOURCE_BYTES + 1));
            NovelBookTest.expectFailure(() -> read(path, huge));
            var deep = fixture(true); deep.put("OPS/Text/second.xhtml", XHTML.formatted("<div>".repeat(150) + "text" + "</div>".repeat(150)));
            NovelBookTest.expectFailure(() -> read(path, deep));
            Files.writeString(path, "not a zip"); NovelBookTest.expectFailure(() -> EpubBook.read(path, () -> {}));
            write(path, fixture(true));
            try { EpubBook.read(path, () -> { throw new CancellationException(); }); throw new AssertionError("ignored cancellation"); }
            catch (CancellationException expected) { }

            // Real-world EPUB compatibility cases:
            // 1. HTML5 doctype + extended named entities (&emsp;, &middot;, &reg;, &trade;, &times;)
            var html5 = fixture(true);
            html5.put("OPS/Text/first chapter.xhtml", "<!DOCTYPE html>" + XHTML.formatted("<h1 id=\"start\">章节&middot;一</h1><p>正文&emsp;测试&reg;&trade;2&times;3</p>"));
            var html5Book = read(path, html5).book();
            check(html5Book.text().contains("正文 测试®™2×3"), "HTML5 doctype with extended named entities");

            // 2. text/html + charset media-type + skippable image spine item
            var mixedMedia = fixture(true);
            mixedMedia.put("OPS/cover.svg", "<svg xmlns=\"http://www.w3.org/2000/svg\"/>");
            mixedMedia.put("OPS/book.opf", mixedMedia.get("OPS/book.opf")
                    .replace("href=\"Text/first%20chapter.xhtml\" media-type=\"application/xhtml+xml\"",
                            "href=\"Text/first%20chapter.xhtml\" media-type=\"text/html; charset=utf-8\"")
                    .replace("<manifest>", "<manifest><item id=\"cover\" href=\"cover.svg\" media-type=\"image/svg+xml\"/>")
                    .replace("<itemref idref=\"first\"/>", "<itemref idref=\"cover\"/><itemref idref=\"first\"/>"));
            check(read(path, mixedMedia).book().text().contains("抵达"), "supports text/html with charset and skips image spine items");

            // 3. Lenient offline HTML fallback (unclosed <br>, <img>, unescaped &)
            var lenient = fixture(true);
            lenient.put("OPS/Text/second.xhtml", "<html><body><h2>第二回</h2><p>第一行<br>第二行 <img src=\"a.png\"> A & B</p></body></html>");
            var lenientBook = read(path, lenient).book();
            check(lenientBook.text().contains("第一行") && lenientBook.text().contains("第二行 A & B"),
                    "lenient HTML fallback handles unclosed tags and unescaped ampersands");

            // 4. Non-ASCII / bracketed filenames in ZIP with percent-encoded OPF href
            var unicodePath = fixture(true);
            String rawChapter = unicodePath.remove("OPS/Text/first chapter.xhtml");
            unicodePath.put("OPS/Text/第1章 [试读].xhtml", rawChapter);
            unicodePath.put("OPS/book.opf", unicodePath.get("OPS/book.opf")
                    .replace("Text/first%20chapter.xhtml", "Text/%E7%AC%AC1%E7%AB%A0%20%5B%E8%AF%95%E8%AF%BB%5D.xhtml"));
            unicodePath.put("OPS/nav.xhtml", unicodePath.get("OPS/nav.xhtml")
                    .replace("Text/first%20chapter.xhtml", "Text/第1章 [试读].xhtml"));
            check(read(path, unicodePath).book().chapters().size() == 2,
                    "resolves UTF-8 / bracketed / percent-encoded hrefs");

            Path sample = Path.of("build/sample.epub"); write(sample, fixture(true));
        } finally {
            try (var paths = Files.walk(temp)) { for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p); }
        }
        System.out.println("PASS: EPUB 2/3 spine, titles, NCX/nav fragments, XHTML extraction, chapter cache, malformed/oversize/encrypted inputs, XML/path safety, cancellation");
    }
}
