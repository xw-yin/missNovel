package dev.novelinlay;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Offline DRM-free PalmDOC / MOBI / AZW / AZW3 / PRC text import. */
final class MobiBook {
    static final long MAX_FILE_BYTES = 50L * 1024 * 1024;
    private static final int MAX_DECOMPRESSED_BYTES = 40 * 1024 * 1024;
    private static final int MAX_CHAPTERS = 10000;

    static BookImporter.Imported read(Path path, String fallbackTitle, Runnable checkCanceled) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("请选择本地 MOBI / AZW3 文件。");
        long fileSize = Files.size(path);
        if (fileSize > MAX_FILE_BYTES) throw new IOException("MOBI / AZW3 文件不能超过 50 MiB。");
        if (fileSize < 80) throw new IOException("MOBI / AZW3 文件损坏或格式无效。");
        byte[] data = Files.readAllBytes(path);
        checkCanceled.run();

        int recordCount = u16(data, 76);
        if (recordCount < 2 || 78 + recordCount * 8 > data.length) {
            throw new IOException("MOBI / AZW3 记录表无效。");
        }
        int[] offsets = new int[recordCount + 1];
        for (int i = 0; i < recordCount; i++) {
            long off = u32(data, 78 + i * 8);
            if (off > data.length || (i > 0 && off < offsets[i - 1])) {
                throw new IOException("MOBI / AZW3 记录偏移无效。");
            }
            offsets[i] = (int) off;
        }
        offsets[recordCount] = data.length;

        byte[] rec0 = slice(data, offsets[0], offsets[1]);
        if (rec0.length < 16) throw new IOException("MOBI / AZW3 文件头无效。");
        int compression = u16(rec0, 0);
        if (compression == 17480) {
            throw new IOException("暂不支持 HuffCDIC 压缩格式的 MOBI/AZW3，请选择 EPUB 或 TXT 版本。");
        }
        if (compression != 1 && compression != 2) {
            throw new IOException("不支持的 MOBI / AZW3 压缩类型：" + compression + "。");
        }
        int textRecordCount = u16(rec0, 8);
        int encryption = u16(rec0, 12);
        if (encryption != 0) {
            throw new IOException("此 MOBI/AZW3 书籍已加密，暂不支持 DRM 加密书籍。");
        }
        if (textRecordCount < 1 || textRecordCount >= recordCount) {
            throw new IOException("MOBI / AZW3 正文记录数量无效。");
        }

        Charset charset = StandardCharsets.UTF_8;
        String title = "";
        int extraFlags = 0;
        int fdstIndex = -1;

        if (rec0.length >= 24 && ascii(rec0, 16, 4).equals("MOBI")) {
            long mobiHeaderLen = u32(rec0, 20);
            if (rec0.length >= 32) {
                long encCode = u32(rec0, 28);
                if (encCode == 1252) charset = Charset.forName("windows-1252");
                else if (encCode == 65001) charset = StandardCharsets.UTF_8;
            }
            long mobiVersion = rec0.length >= 40 ? u32(rec0, 36) : 0;
            if (rec0.length >= 92) {
                int fullNameOff = (int) u32(rec0, 84);
                int fullNameLen = (int) u32(rec0, 88);
                if (fullNameOff > 0 && fullNameLen > 0 && (long) fullNameOff + fullNameLen <= rec0.length) {
                    title = cleanTitle(new String(rec0, fullNameOff, fullNameLen, charset));
                }
            }
            if (rec0.length >= 132 && (u32(rec0, 128) & 0x40) != 0 && mobiHeaderLen <= rec0.length - 16) {
                String exthTitle = parseExthTitle(rec0, 16 + (int) mobiHeaderLen, charset);
                if (!exthTitle.isEmpty()) title = exthTitle;
            }
            if (mobiHeaderLen >= 228 && rec0.length >= 244) {
                extraFlags = u16(rec0, 242);
            }
            if (mobiVersion >= 8 && mobiHeaderLen >= 228 && rec0.length >= 200) {
                long fdst = u32(rec0, 192);
                if (fdst > 0 && fdst < recordCount) fdstIndex = (int) fdst;
            }
        }
        if (title.isEmpty()) {
            String pdbTitle = cleanTitle(readCString(data, 0, 32, charset));
            if (!pdbTitle.isEmpty()) title = pdbTitle;
        }
        if (title.isEmpty()) {
            title = fallbackTitle != null && !fallbackTitle.isBlank() ? fallbackTitle : path.getFileName().toString();
        }

        var rawStream = new ByteArrayOutputStream();
        for (int i = 1; i <= textRecordCount; i++) {
            checkCanceled.run();
            byte[] rec = slice(data, offsets[i], offsets[i + 1]);
            int effectiveLen = trimTrailingExtra(rec, extraFlags);
            if (effectiveLen <= 0) continue;
            if (compression == 1) {
                if (rawStream.size() + effectiveLen > MAX_DECOMPRESSED_BYTES) {
                    throw new IOException("MOBI / AZW3 解压正文超过 40 MiB。");
                }
                rawStream.write(rec, 0, effectiveLen);
            } else {
                decompressPalmDoc(rec, effectiveLen, rawStream, checkCanceled);
            }
        }
        byte[] rawBytes = rawStream.toByteArray();
        if (fdstIndex > 0) {
            byte[] fdst = slice(data, offsets[fdstIndex], offsets[fdstIndex + 1]);
            rawBytes = applyFdstFlow0(rawBytes, fdst);
        }
        String html = new String(rawBytes, charset);
        var extracted = extractHtml(html, checkCanceled);
        if (extracted.lines.isEmpty()) throw new IOException("MOBI / AZW3 中没有可阅读的文字，暂不支持纯图片书籍。");
        NovelBook book = NovelBook.fromText(String.join("\n", extracted.lines), extracted.headings);
        if (book.chapters().size() > MAX_CHAPTERS) throw new IOException("MOBI / AZW3 章节过多（最多 10000 个）。");
        return new BookImporter.Imported(book, title);
    }

    private static byte[] applyFdstFlow0(byte[] raw, byte[] fdst) {
        if (fdst.length < 20 || !ascii(fdst, 0, 4).equals("FDST")) return raw;
        int start = (int) u32(fdst, 12);
        int end = (int) u32(fdst, 16);
        if (start >= 0 && end > start && end <= raw.length) {
            return Arrays.copyOfRange(raw, start, end);
        }
        return raw;
    }

    private static int trimTrailingExtra(byte[] rec, int flags) {
        int end = rec.length;
        for (int bit = 15; bit >= 1; bit--) {
            if ((flags & (1 << bit)) == 0) continue;
            int size = readBackwardVarint(rec, end);
            if (size <= 0 || size > end) return end;
            end -= size;
        }
        if ((flags & 1) != 0 && end > 0) {
            int trail = (rec[end - 1] & 0x03) + 1;
            if (trail <= end) end -= trail;
        }
        return end;
    }

    private static int readBackwardVarint(byte[] rec, int end) {
        int val = 0;
        int shift = 0;
        for (int i = 0; i < 4 && end - 1 - i >= 0; i++) {
            int b = rec[end - 1 - i] & 0xFF;
            val |= (b & 0x7F) << shift;
            shift += 7;
            if ((b & 0x80) != 0) return val;
        }
        return 0;
    }

    private static void decompressPalmDoc(byte[] src, int len, ByteArrayOutputStream out, Runnable checkCanceled)
            throws IOException {
        for (int i = 0; i < len;) {
            checkCanceled.run();
            int b = src[i++] & 0xFF;
            if (b == 0) {
                appendByte(out, (byte) 0);
            } else if (b <= 8) {
                int count = Math.min(b, len - i);
                if (out.size() + count > MAX_DECOMPRESSED_BYTES) throw new IOException("MOBI / AZW3 解压正文超过 40 MiB。");
                out.write(src, i, count);
                i += count;
            } else if (b <= 0x7F) {
                appendByte(out, (byte) b);
            } else if (b <= 0xBF) {
                if (i >= len) break;
                int next = src[i++] & 0xFF;
                int pair = (b << 8) | next;
                int dist = (pair >>> 3) & 0x07FF;
                int copyLen = (pair & 0x07) + 3;
                if (dist <= 0 || dist > out.size()) throw new IOException("MOBI / AZW3 PalmDOC 压缩流损坏。");
                if (out.size() + copyLen > MAX_DECOMPRESSED_BYTES) throw new IOException("MOBI / AZW3 解压正文超过 40 MiB。");
                byte[] existing = out.toByteArray();
                int start = existing.length - dist;
                for (int k = 0; k < copyLen; k++) {
                    appendByte(out, existing[start + (k % dist)]);
                }
            } else {
                appendByte(out, (byte) ' ');
                appendByte(out, (byte) (b ^ 0x80));
            }
        }
    }

    private static void appendByte(ByteArrayOutputStream out, byte value) throws IOException {
        if (out.size() + 1 > MAX_DECOMPRESSED_BYTES) throw new IOException("MOBI / AZW3 解压正文超过 40 MiB。");
        out.write(value);
    }

    private static String parseExthTitle(byte[] rec0, int exthOffset, Charset charset) {
        if (exthOffset < 0 || exthOffset + 12 > rec0.length || !ascii(rec0, exthOffset, 4).equals("EXTH")) return "";
        long count = u32(rec0, exthOffset + 8);
        int pos = exthOffset + 12;
        for (long i = 0; i < count && pos + 8 <= rec0.length; i++) {
            long type = u32(rec0, pos);
            long len = u32(rec0, pos + 4);
            if (len < 8 || pos + len > rec0.length) break;
            if (type == 503) {
                String title = cleanTitle(new String(rec0, pos + 8, (int) len - 8, charset));
                if (!title.isEmpty()) return title;
            }
            pos += (int) len;
        }
        return "";
    }

    private record Extracted(List<String> lines, Map<Integer, String> headings) { }

    private static Extracted extractHtml(String html, Runnable checkCanceled) throws IOException {
        List<String> lines = new ArrayList<>();
        Map<Integer, String> headings = new LinkedHashMap<>();
        StringBuilder current = new StringBuilder();
        StringBuilder headingText = new StringBuilder();
        boolean inHeading = false;
        int skipDepth = 0;
        String skipTag = "";
        int bytes = 0;

        for (int i = 0; i < html.length();) {
            checkCanceled.run();
            char ch = html.charAt(i);
            if (ch == '<') {
                int close = findTagEnd(html, i + 1);
                if (close < 0) {
                    if (skipDepth == 0) current.append(ch);
                    i++;
                    continue;
                }
                String rawTag = html.substring(i + 1, close).strip();
                i = close + 1;
                if (rawTag.isEmpty() || rawTag.startsWith("!") || rawTag.startsWith("?")) continue;
                boolean closing = rawTag.startsWith("/");
                String name = tagName(closing ? rawTag.substring(1) : rawTag);
                if (skipDepth > 0) {
                    if (closing && name.equals(skipTag)) skipDepth--;
                    else if (!closing && !rawTag.endsWith("/") && name.equals(skipTag)) skipDepth++;
                    continue;
                }
                if (!closing && !rawTag.endsWith("/") && Set.of("script", "style", "head", "title", "svg").contains(name)) {
                    skipDepth = 1;
                    skipTag = name;
                    continue;
                }
                if (name.matches("h[1-6]")) {
                    if (!closing) {
                        bytes = flushLine(current, lines, bytes);
                        inHeading = true;
                        headingText.setLength(0);
                    } else if (inHeading) {
                        String label = cleanTitle(headingText.toString());
                        int lineBefore = lines.size();
                        bytes = flushLine(current, lines, bytes);
                        if (!label.isEmpty() && lines.size() > lineBefore && headings.size() < MAX_CHAPTERS) {
                            headings.putIfAbsent(lineBefore, label);
                        }
                        inHeading = false;
                    }
                    continue;
                }
                if (Set.of("p", "div", "br", "hr", "li", "blockquote", "tr", "dt", "dd", "mbp:pagebreak", "section", "article")
                        .contains(name)) {
                    bytes = flushLine(current, lines, bytes);
                } else if (closing && ("td".equals(name) || "th".equals(name))) {
                    current.append(' ');
                }
                continue;
            }
            if (skipDepth > 0) {
                i++;
                continue;
            }
            if (ch == '&') {
                int semi = html.indexOf(';', i + 1);
                if (semi > i && semi - i <= 12) {
                    String decoded = decodeEntity(html.substring(i + 1, semi));
                    if (decoded != null) {
                        current.append(decoded);
                        if (inHeading) headingText.append(decoded);
                        i = semi + 1;
                        continue;
                    }
                }
            }
            if (ch == '\u0000') {
                i++;
                continue;
            }
            current.append(ch);
            if (inHeading) headingText.append(ch);
            i++;
        }
        flushLine(current, lines, bytes);
        return new Extracted(lines, headings);
    }

    private static int flushLine(StringBuilder current, List<String> lines, int bytes) throws IOException {
        String s = clean(current.toString());
        current.setLength(0);
        if (s.isEmpty()) return bytes;
        int next = bytes + s.getBytes(StandardCharsets.UTF_8).length + 1;
        if (next > NovelBook.MAX_BYTES) throw new IOException("MOBI / AZW3 提取正文超过 20 MiB，请先拆分书籍。");
        lines.add(s);
        return next;
    }

    private static int findTagEnd(String html, int from) {
        char quote = 0;
        for (int i = from; i < html.length() && i - from < 4096; i++) {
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
        return raw.substring(0, end).toLowerCase(Locale.ROOT);
    }

    private static String decodeEntity(String entity) {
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
            case "nbsp" -> " ";
            case "lt" -> "<";
            case "gt" -> ">";
            case "amp" -> "&";
            case "quot" -> "\"";
            case "apos" -> "'";
            case "mdash" -> "—";
            case "ndash" -> "–";
            case "hellip" -> "…";
            case "ldquo" -> "“";
            case "rdquo" -> "”";
            case "lsquo" -> "‘";
            case "rsquo" -> "’";
            case "copy" -> "©";
            case "shy" -> "";
            default -> null;
        };
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24)
                | ((long) (b[off + 1] & 0xFF) << 16)
                | ((long) (b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    private static byte[] slice(byte[] data, int from, int to) throws IOException {
        if (from < 0 || to < from || to > data.length) throw new IOException("MOBI / AZW3 记录范围越界。");
        return Arrays.copyOfRange(data, from, to);
    }

    private static String ascii(byte[] data, int off, int len) {
        return new String(data, off, len, StandardCharsets.US_ASCII);
    }

    private static String readCString(byte[] data, int off, int maxLen, Charset charset) {
        int end = off;
        while (end < off + maxLen && end < data.length && data[end] != 0) end++;
        return new String(data, off, end - off, charset);
    }

    private static String clean(String value) {
        return value.replace('\u00a0', ' ').replaceAll("[\\s\\p{Z}]+", " ").strip();
    }

    private static String cleanTitle(String value) {
        String s = clean(value.replaceAll("[\\p{Cntrl}]", ""));
        return s.codePointCount(0, s.length()) > 200
                ? s.substring(0, s.offsetByCodePoints(0, 199)) + "…" : s;
    }
}
