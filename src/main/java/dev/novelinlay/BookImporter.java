package dev.novelinlay;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.Locale;

/** Unified importer dispatching TXT, EPUB, FB2, MOBI/AZW3, and RTF books. */
final class BookImporter {
    static final List<String> ZLIB_FORMATS = List.of("epub", "txt", "mobi", "azw3", "fb2", "rtf");

    record Imported(NovelBook book, String title) { }

    static boolean isSupportedLocalFile(String fileName) {
        return !normalizeFormat(fileName).isEmpty();
    }

    static String normalizeFormat(String formatOrFilename) {
        if (formatOrFilename == null) return "";
        String lower = formatOrFilename.strip().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".fb2.zip") || lower.equals("fb2.zip") || lower.endsWith(".fb2") || lower.equals("fb2")) return "fb2";
        int dot = lower.lastIndexOf('.');
        String ext = dot >= 0 ? lower.substring(dot + 1) : lower;
        return switch (ext) {
            case "epub" -> "epub";
            case "txt" -> "txt";
            case "mobi", "azw", "prc" -> "mobi";
            case "azw3" -> "azw3";
            case "rtf" -> "rtf";
            default -> "";
        };
    }

    static Imported read(Path path, String formatHint, String fallbackTitle, String encoding, Runnable checkCanceled)
            throws IOException {
        String name = path.getFileName().toString();
        String format = normalizeFormat(formatHint != null && !formatHint.isBlank() ? formatHint : name);
        String defaultTitle = fallbackTitle != null && !fallbackTitle.isBlank() ? fallbackTitle : name;
        return switch (format) {
            case "epub" -> {
                var epub = EpubBook.read(path, checkCanceled);
                String title = epub.title().equals(name) && fallbackTitle != null && !fallbackTitle.isBlank()
                        ? fallbackTitle : epub.title();
                yield new Imported(epub.book(), title);
            }
            case "fb2" -> Fb2Book.read(path, defaultTitle, checkCanceled);
            case "mobi", "azw3" -> MobiBook.read(path, defaultTitle, checkCanceled);
            case "rtf" -> RtfBook.read(path, defaultTitle, checkCanceled);
            case "txt" -> new Imported(NovelBook.fromText(
                    TextEncoding.decode(NovelBook.readBytes(path, checkCanceled), encoding).text()), defaultTitle);
            default -> throw new IOException("暂不支持该书籍格式（仅支持 TXT、EPUB、MOBI、AZW/AZW3、FB2、RTF）。");
        };
    }

    static Imported readBytes(byte[] bytes, String formatHint, String fallbackTitle, Runnable checkCanceled)
            throws IOException {
        String format = normalizeFormat(formatHint);
        if (format.isEmpty()) {
            throw new IOException("暂不支持该书籍格式（仅支持 TXT、EPUB、MOBI、AZW/AZW3、FB2、RTF）。");
        }
        if ("txt".equals(format)) {
            if (bytes.length > NovelBook.MAX_BYTES) throw new IOException("TXT 文件超过 20 MiB，请先拆分。");
            String text = TextEncoding.decode(bytes, TextEncoding.AUTO).text();
            String prefix = text.stripLeading().toLowerCase(Locale.ROOT);
            if (prefix.startsWith("<!doctype html") || prefix.startsWith("<html") || prefix.startsWith("<script")) {
                throw new IOException("下载内容是网页，没有返回书籍文件。");
            }
            String title = fallbackTitle != null && !fallbackTitle.isBlank() ? fallbackTitle : "download.txt";
            return new Imported(NovelBook.fromText(text), title);
        }
        Path temp = Files.createTempFile("novel-inlay-", "." + format);
        try {
            Files.write(temp, bytes);
            return read(temp, format, fallbackTitle, TextEncoding.AUTO, checkCanceled);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
