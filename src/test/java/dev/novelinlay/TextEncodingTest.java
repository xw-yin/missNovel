package dev.novelinlay;

import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

public final class TextEncodingTest {
    private static void check(boolean value, String label) { NovelBookTest.check(value, label); }
    private static byte[] bytes(String text, String charset) { return text.getBytes(Charset.forName(charset)); }
    public static void main(String[] args) throws Exception {
        String text = "第一章 重逢\n他推开门，读到一封来信。\nChapter 2: Home\nWe are home.\n";
        for (String charset : List.of("UTF-8", "GBK", "GB18030", "UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE")) {
            byte[] data = bytes(text, charset);
            check(TextEncoding.decode(data, charset).text().equals(text), "explicit " + charset);
            check(TextEncoding.decode(data, TextEncoding.AUTO).text().equals(text), "automatic " + charset);
        }
        String traditional = "第一章 歸來\n他推開門，看見繁體中文與遠方的燈光。";
        for (String charset : List.of("Big5", "Big5-HKSCS"))
            check(TextEncoding.decode(bytes(traditional, charset), charset).text().equals(traditional), "traditional " + charset);
        for (String charset : List.of("UTF-8", "UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE")) {
            byte[] data = bytes("\ufeff" + text + "🌌", charset);
            check(TextEncoding.decode(data, TextEncoding.AUTO).text().equals(text + "🌌"), "BOM " + charset);
            check(TextEncoding.decode(data, charset).text().equals(text + "🌌"), "matching explicit BOM " + charset);
            NovelBookTest.expectFailure(() -> TextEncoding.decode(data, "Big5"));
        }
        // All-Chinese unmarked UTF-16 can be ambiguous: an explicit choice must always work.
        String chinese = "天地玄黃宇宙洪荒日月盈昃辰宿列張";
        for (String charset : List.of("UTF-16LE", "UTF-16BE"))
            check(TextEncoding.decode(bytes(chinese, charset), charset).text().equals(chinese), "unmarked Chinese " + charset);
        String western = "Café — déjà vu…";
        check(TextEncoding.decode(bytes(western, "windows-1252"), "windows-1252").text().equals(western), "Western legacy encoding");
        String controls = "第一章\f正文\u000b第二段\u0085第三段\u001a\u001a";
        check(NovelBook.decode(bytes(controls, "UTF-8")).equals("第一章\n正文\n第二段\n第三段"), "FF VT NEL and trailing DOS EOF");
        NovelBookTest.expectFailure(() -> TextEncoding.decode(bytes("bad\0data", "UTF-8"), "UTF-8"));
        NovelBookTest.expectFailure(() -> TextEncoding.decode(new byte[]{(byte)0xe4, (byte)0xb8}, "UTF-8"));
        NovelBookTest.expectFailure(() -> TextEncoding.decode(new byte[]{(byte)0xff, (byte)0xfe, 0x41}, TextEncoding.AUTO));
        NovelBookTest.expectFailure(() -> TextEncoding.decode(new byte[]{0, 0, (byte)0xfe, (byte)0xff, 0}, TextEncoding.AUTO));
        NovelBookTest.expectFailure(() -> TextEncoding.decode(new byte[]{(byte)0x81}, "GBK"));
        NovelBookTest.expectFailure(() -> TextEncoding.decode(new byte[]{(byte)0xa4}, "Big5"));
        NovelBookTest.expectFailure(() -> TextEncoding.decode(new byte[]{(byte)0xff}, "made-up"));
        Path temp = Files.createTempDirectory("txt-encoding-test");
        try {
            Path source = temp.resolve("traditional.TXT");
            byte[] original = bytes(traditional, "Big5"); Files.write(source, original);
            var imported = NovelBook.read(source, "Big5"); imported.cache(temp.resolve("books"));
            check(Arrays.equals(Files.readAllBytes(source), original), "encoding import never rewrites source");
            Files.delete(source);
            check(NovelShelf.read(temp.resolve("books"), imported.id()).equals(imported), "manual encoding restored from UTF-8 cache without source");
            check(imported.id().equals(NovelBook.fromText(traditional).id()), "encoding-independent content ID and progress key");
            Path bad = temp.resolve("bad.txt"); Files.write(bad, bytes(" ", "UTF-8"));
            NovelBookTest.expectFailure(() -> NovelBook.read(bad, "UTF-8"));
            Files.writeString(bad, "some text");
            try { NovelBook.readBytes(bad, () -> { throw new java.util.concurrent.CancellationException(); }); throw new AssertionError("cancel ignored"); }
            catch (java.util.concurrent.CancellationException expected) { }
        } finally {
            try (var files = Files.walk(temp)) { for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(p); }
        }
        Files.write(Path.of("build/sample-big5.txt"), bytes("第一章 星光\n" + "他推開門，看見繁體中文與遠方的燈光。".repeat(80) + "\n第二章 遠方\n" + "他推開門，看見繁體中文與遠方的燈光。".repeat(80), "Big5"));
        System.out.println("PASS: TXT BOM/explicit/automatic encodings, Big5/HKSCS, unmarked UTF-16/32, legacy separators, strict failures, stable cache identity, source integrity, cancellation");
    }
}
