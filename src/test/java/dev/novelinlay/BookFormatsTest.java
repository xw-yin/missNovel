package dev.novelinlay;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.zip.*;

public final class BookFormatsTest {
    private static void check(boolean value, String label) { NovelBookTest.check(value, label); }

    static byte[] buildFb2Bytes() {
        String xml = """
                <?xml version="1.0" encoding="utf-8"?>
                <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
                  <description>
                    <title-info>
                      <book-title>星辰之海</book-title>
                    </title-info>
                  </description>
                  <body>
                    <section>
                      <title><p>序章 启程</p></title>
                      <p>船只驶离了安静的港口。</p>
                      <p>海面上浮现出微弱的星光。</p>
                    </section>
                    <section>
                      <title><p>第一章 归途</p></title>
                      <p>灯塔的光柱划破夜色。</p>
                    </section>
                  </body>
                  <body name="notes">
                    <section><p>此处脚注不应混入正文</p></section>
                  </body>
                  <binary id="cover.png" content-type="image/png">AAAA</binary>
                </FictionBook>
                """;
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    static byte[] buildFb2ZipBytes() throws IOException {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("book.fb2"));
            zip.write(buildFb2Bytes());
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    static byte[] buildRtfBytes() throws IOException {
        String raw = "{\\rtf1\\ansi\\ansicpg936\\uc1"
                + "{\\fonttbl{\\f0 SimSun;}}"
                + "{\\info{\\title \\u24189?\\u35895?\\u22238?\\u22768?}{\\author Test}}"
                + "{\\*\\generator IgnoreMe}"
                + "\\par \\u31532?\\u19968?\\u31456? \\u30456?\\u36935?\\par "
                + "\\'d6\\'d0\\'ce\\'c4GBK\\u27979?\\u35797?\\u65292?\\u20197?\\u21450?\\ldblquote \\u24341?\\u21495?\\rdblquote \\u12290?\\par"
                + "}";
        return raw.getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] buildMobiBytes(boolean compressPalmDoc, boolean withExth, boolean withExtraFlag,
                                 boolean withFdst, int encryption, int compressionOverride) throws IOException {
        String html = "<html><head><title>IgnoredHeadTitle</title><style>body{color:red}</style></head>"
                + "<body><h1>第一章 山海</h1><p>清晨的雾气散去，远山如画。</p>"
                + "<h2>第二章 夜航</h2><p>星辰倒映在平静的湖面上。</p></body></html>";
        byte[] htmlBytes = html.getBytes(StandardCharsets.UTF_8);
        byte[] fullPayload;
        byte[] fdstRec = null;
        if (withFdst) {
            byte[] extraFlow = "body { font-size: 1em; }".getBytes(StandardCharsets.UTF_8);
            fullPayload = new byte[htmlBytes.length + extraFlow.length];
            System.arraycopy(htmlBytes, 0, fullPayload, 0, htmlBytes.length);
            System.arraycopy(extraFlow, 0, fullPayload, htmlBytes.length, extraFlow.length);
            ByteBuffer fb = ByteBuffer.allocate(28);
            fb.put("FDST".getBytes(StandardCharsets.US_ASCII));
            fb.putInt(12);
            fb.putInt(2);
            fb.putInt(0);
            fb.putInt(htmlBytes.length);
            fb.putInt(htmlBytes.length);
            fb.putInt(fullPayload.length);
            fdstRec = fb.array();
        } else {
            fullPayload = htmlBytes;
        }

        byte[] textChunk = compressPalmDoc ? compressPalmDocLiterals(fullPayload) : fullPayload;
        if (withExtraFlag) {
            byte[] extended = new byte[textChunk.length + 2];
            System.arraycopy(textChunk, 0, extended, 0, textChunk.length);
            extended[textChunk.length] = 0x00;
            extended[textChunk.length + 1] = 0x01; // trailing 2 bytes (1 + 1)
            textChunk = extended;
        }

        byte[] exth = new byte[0];
        if (withExth) {
            byte[] titleVal = "山海夜航录".getBytes(StandardCharsets.UTF_8);
            int recLen = 8 + titleVal.length;
            int totalLen = 12 + recLen;
            ByteBuffer eb = ByteBuffer.allocate(totalLen);
            eb.put("EXTH".getBytes(StandardCharsets.US_ASCII));
            eb.putInt(totalLen);
            eb.putInt(1);
            eb.putInt(503);
            eb.putInt(recLen);
            eb.put(titleVal);
            exth = eb.array();
        }

        byte[] fullName = "FallbackMobiTitle".getBytes(StandardCharsets.UTF_8);
        int mobiHeaderLen = 232;
        int fullNameOffset = 16 + mobiHeaderLen + exth.length;
        ByteBuffer rec0 = ByteBuffer.allocate(fullNameOffset + fullName.length);
        int compression = compressionOverride != 0 ? compressionOverride : (compressPalmDoc ? 2 : 1);
        rec0.putShort((short) compression);
        rec0.putShort((short) 0);
        rec0.putInt(fullPayload.length);
        rec0.putShort((short) 1); // textRecordCount = 1
        rec0.putShort((short) 4096);
        rec0.putShort((short) encryption);
        rec0.putShort((short) 0);

        // MOBI header at offset 16
        rec0.put("MOBI".getBytes(StandardCharsets.US_ASCII));
        rec0.putInt(mobiHeaderLen);
        rec0.putInt(2); // mobiType
        rec0.putInt(65001); // UTF-8
        rec0.putInt(1); // uid
        rec0.putInt(withFdst ? 8 : 6); // mobiVersion
        for (int pos = rec0.position(); pos < 16 + 68; pos++) rec0.put((byte) 0);
        rec0.putInt(fullNameOffset); // @ 84
        rec0.putInt(fullName.length); // @ 88
        for (int pos = rec0.position(); pos < 128; pos++) rec0.put((byte) 0);
        rec0.putInt(withExth ? 0x40 : 0); // @ 128 exthFlags
        for (int pos = rec0.position(); pos < 192; pos++) rec0.put((byte) 0);
        rec0.putInt(withFdst ? 2 : 0xFFFFFFFF); // @ 192 fdstIndex
        for (int pos = rec0.position(); pos < 242; pos++) rec0.put((byte) 0);
        rec0.putShort((short) (withExtraFlag ? 1 : 0)); // @ 242 extraDataFlags
        for (int pos = rec0.position(); pos < 16 + mobiHeaderLen; pos++) rec0.put((byte) 0);
        rec0.put(exth);
        rec0.put(fullName);

        byte[] rec0Bytes = rec0.array();
        int recordCount = withFdst ? 3 : 2;
        int headerSize = 78 + recordCount * 8 + 2;
        ByteBuffer pdb = ByteBuffer.allocate(headerSize + rec0Bytes.length + textChunk.length + (withFdst ? fdstRec.length : 0));
        byte[] pdbName = "PdbTitle".getBytes(StandardCharsets.US_ASCII);
        pdb.put(pdbName);
        for (int i = pdbName.length; i < 76; i++) pdb.put((byte) 0);
        pdb.putShort((short) recordCount);

        int off0 = headerSize;
        int off1 = off0 + rec0Bytes.length;
        int off2 = off1 + textChunk.length;
        pdb.putInt(off0); pdb.putInt(0);
        pdb.putInt(off1); pdb.putInt(1);
        if (withFdst) {
            pdb.putInt(off2); pdb.putInt(2);
        }
        pdb.putShort((short) 0);
        pdb.put(rec0Bytes);
        pdb.put(textChunk);
        if (withFdst) pdb.put(fdstRec);
        return pdb.array();
    }

    private static byte[] compressPalmDocLiterals(byte[] input) {
        var out = new ByteArrayOutputStream();
        for (int i = 0; i < input.length;) {
            int chunk = Math.min(8, input.length - i);
            out.write(chunk);
            out.write(input, i, chunk);
            i += chunk;
        }
        return out.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("novel-formats-test");
        try {
            // FB2 & FB2.ZIP
            Path fb2Path = temp.resolve("book.fb2");
            Files.write(fb2Path, buildFb2Bytes());
            var fb2 = BookImporter.read(fb2Path, null, "fallback", TextEncoding.AUTO, () -> {});
            check(fb2.title().equals("星辰之海"), "FB2 extracts metadata book-title");
            check(fb2.book().text().contains("船只驶离了安静的港口。") && !fb2.book().text().contains("脚注不应混入")
                    && !fb2.book().text().contains("AAAA"), "FB2 keeps main body and skips notes/binary");
            check(fb2.book().chapters().stream().map(NovelBook.Chapter::title).toList()
                    .equals(List.of("序章 启程", "第一章 归途")), "FB2 extracts section titles");

            Path fb2ZipPath = temp.resolve("book.fb2.zip");
            Files.write(fb2ZipPath, buildFb2ZipBytes());
            var fb2Zip = BookImporter.read(fb2ZipPath, null, "fallback", TextEncoding.AUTO, () -> {});
            check(fb2Zip.book().id().equals(fb2.book().id()), "FB2.ZIP matches plain FB2 content");

            Path xxeFb2 = temp.resolve("xxe.fb2");
            Files.writeString(xxeFb2, "<!DOCTYPE FictionBook [<!ENTITY x \"secret\">]><FictionBook><body><p>&x;</p></body></FictionBook>");
            NovelBookTest.expectFailure(() -> Fb2Book.read(xxeFb2, "x", () -> {}));

            // RTF
            Path rtfPath = temp.resolve("story.rtf");
            Files.write(rtfPath, buildRtfBytes());
            var rtf = BookImporter.read(rtfPath, null, "fallback", TextEncoding.AUTO, () -> {});
            check(rtf.title().equals("幽谷回声"), "RTF extracts info title");
            check(rtf.book().text().contains("中文GBK测试") && rtf.book().text().contains("“引号”")
                    && !rtf.book().text().contains("SimSun") && !rtf.book().text().contains("IgnoreMe"),
                    "RTF decodes ansicpg936 hex + unicode escapes and skips fonttbl/ignorable destinations");

            // MOBI / AZW3
            Path mobiPath = temp.resolve("test.mobi");
            Files.write(mobiPath, buildMobiBytes(false, true, false, false, 0, 0));
            var mobi = BookImporter.read(mobiPath, null, "fallback", TextEncoding.AUTO, () -> {});
            check(mobi.title().equals("山海夜航录"), "MOBI extracts EXTH 503 title");
            check(mobi.book().chapters().stream().map(NovelBook.Chapter::title).toList()
                    .equals(List.of("第一章 山海", "第二章 夜航")), "MOBI extracts h1/h2 chapters");

            Path azw3Path = temp.resolve("test.azw3");
            Files.write(azw3Path, buildMobiBytes(true, true, true, true, 0, 0));
            var azw3 = BookImporter.read(azw3Path, null, "fallback", TextEncoding.AUTO, () -> {});
            check(azw3.book().id().equals(mobi.book().id()) && !azw3.book().text().contains("font-size"),
                    "AZW3 PalmDOC decompression, trailing extra stripping, and KF8 FDST flow 0");

            Path drmMobi = temp.resolve("drm.mobi");
            Files.write(drmMobi, buildMobiBytes(false, false, false, false, 2, 0));
            NovelBookTest.expectFailure(() -> MobiBook.read(drmMobi, "drm", () -> {}));

            Path huffMobi = temp.resolve("huff.mobi");
            Files.write(huffMobi, buildMobiBytes(false, false, false, false, 0, 17480));
            NovelBookTest.expectFailure(() -> MobiBook.read(huffMobi, "huff", () -> {}));

            // Unified readBytes & unsupported format rejection
            var fromBytes = BookImporter.readBytes(buildFb2ZipBytes(), "fb2", "星辰", () -> {});
            check(fromBytes.book().id().equals(fb2.book().id()), "BookImporter.readBytes handles fb2.zip bytes");
            NovelBookTest.expectFailure(() -> BookImporter.readBytes(new byte[]{1, 2, 3}, "pdf", "bad", () -> {}));
            check(BookImporter.isSupportedLocalFile("book.AZW3") && BookImporter.isSupportedLocalFile("book.FB2.ZIP")
                    && !BookImporter.isSupportedLocalFile("book.pdf"), "supported local file filter");
            try {
                BookImporter.read(fb2Path, null, "x", TextEncoding.AUTO, () -> { throw new CancellationException(); });
                throw new AssertionError("ignored cancellation");
            } catch (CancellationException expected) { }
        } finally {
            try (var paths = Files.walk(temp)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
        System.out.println("PASS: FB2/FB2.ZIP, MOBI/AZW3 (PalmDOC, EXTH, FDST, DRM/HuffCDIC rejection), RTF (ansicpg936/Unicode), BookImporter");
    }
}
