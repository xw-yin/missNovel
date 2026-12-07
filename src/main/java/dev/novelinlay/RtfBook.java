package dev.novelinlay;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Offline Rich Text Format (.rtf) text import. */
final class RtfBook {
    static final long MAX_FILE_BYTES = 50L * 1024 * 1024;
    private static final Set<String> SKIP_DESTINATIONS = Set.of(
            "fonttbl", "colortbl", "stylesheet", "pict", "object", "header", "headerl", "headerr", "headerf",
            "footer", "footerl", "footerr", "footerf", "listtable", "listoverridetable", "rsidtbl", "generator",
            "themedata", "colorschememapping", "latentstyles", "datastore", "xmlnstbl", "mmathPr", "fldinst"
    );

    private static final class State {
        int uc = 1;
        boolean skip;
        boolean info;
        boolean title;
        State copy() {
            var s = new State();
            s.uc = uc;
            s.skip = skip;
            s.info = info;
            s.title = title;
            return s;
        }
    }

    static BookImporter.Imported read(Path path, String fallbackTitle, Runnable checkCanceled) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("请选择本地 RTF 文件。");
        long size = Files.size(path);
        if (size > MAX_FILE_BYTES) throw new IOException("RTF 文件不能超过 50 MiB。");
        byte[] raw = Files.readAllBytes(path);
        checkCanceled.run();
        if (raw.length < 6 || !new String(raw, 0, 5, StandardCharsets.US_ASCII).equals("{\\rtf")) {
            throw new IOException("RTF 文件头无效。");
        }

        String input = new String(raw, StandardCharsets.ISO_8859_1);
        Charset charset = Charset.forName("windows-1252");
        var stack = new ArrayDeque<State>();
        State state = new State();
        var body = new StringBuilder();
        var metaTitle = new StringBuilder();
        var hexBuf = new ByteArrayOutputStream();
        int skipUnits = 0;
        boolean ignorablePrefix = false;

        for (int i = 0; i < input.length();) {
            checkCanceled.run();
            char ch = input.charAt(i);
            if (ch == '{') {
                flushHex(hexBuf, charset, state, body, metaTitle);
                stack.push(state.copy());
                ignorablePrefix = false;
                skipUnits = 0;
                i++;
                continue;
            }
            if (ch == '}') {
                flushHex(hexBuf, charset, state, body, metaTitle);
                if (!stack.isEmpty()) state = stack.pop();
                ignorablePrefix = false;
                skipUnits = 0;
                i++;
                continue;
            }
            if (ch == '\r' || ch == '\n') {
                i++;
                continue;
            }
            if (ch == '\\') {
                i++;
                if (i >= input.length()) break;
                char esc = input.charAt(i);
                if (esc == '*') {
                    flushHex(hexBuf, charset, state, body, metaTitle);
                    ignorablePrefix = true;
                    i++;
                    continue;
                }
                if (esc == '\'') {
                    i++;
                    if (i + 2 <= input.length()) {
                        int b = parseHex(input.charAt(i), input.charAt(i + 1));
                        if (b >= 0) {
                            if (skipUnits > 0) skipUnits--;
                            else if (!state.skip) hexBuf.write(b);
                        }
                        i += 2;
                    }
                    continue;
                }
                flushHex(hexBuf, charset, state, body, metaTitle);
                if (esc == '\\' || esc == '{' || esc == '}') {
                    emitChar(esc, state, body, metaTitle, skipUnits);
                    if (skipUnits > 0) skipUnits--;
                    ignorablePrefix = false;
                    i++;
                    continue;
                }
                if (esc == '~') {
                    emitChar(' ', state, body, metaTitle, skipUnits);
                    if (skipUnits > 0) skipUnits--;
                    ignorablePrefix = false;
                    i++;
                    continue;
                }
                if (esc == '-' || esc == '_') {
                    if (esc == '_') emitChar('-', state, body, metaTitle, skipUnits);
                    if (skipUnits > 0) skipUnits--;
                    ignorablePrefix = false;
                    i++;
                    continue;
                }
                if (esc == '\r' || esc == '\n') {
                    emitChar('\n', state, body, metaTitle, 0);
                    ignorablePrefix = false;
                    i++;
                    continue;
                }
                int wordStart = i;
                while (i < input.length() && isAsciiLetter(input.charAt(i))) i++;
                if (i == wordStart) {
                    ignorablePrefix = false;
                    i++;
                    continue;
                }
                String word = input.substring(wordStart, i);
                boolean hasParam = false;
                int param = 0;
                int sign = 1;
                if (i < input.length() && (input.charAt(i) == '-' || (input.charAt(i) >= '0' && input.charAt(i) <= '9'))) {
                    hasParam = true;
                    if (input.charAt(i) == '-') { sign = -1; i++; }
                    int numStart = i;
                    while (i < input.length() && input.charAt(i) >= '0' && input.charAt(i) <= '9') i++;
                    if (i > numStart) {
                        try { param = sign * Integer.parseInt(input.substring(numStart, i)); }
                        catch (NumberFormatException ignored) { param = 0; }
                    }
                }
                if (i < input.length() && input.charAt(i) == ' ') i++;

                if (ignorablePrefix) {
                    state.skip = true;
                    ignorablePrefix = false;
                }
                if ("ansicpg".equals(word) && hasParam) {
                    charset = codepageCharset(param);
                } else if ("uc".equals(word) && hasParam) {
                    state.uc = Math.max(0, param);
                } else if ("info".equals(word)) {
                    state.info = true;
                    state.skip = true;
                } else if ("title".equals(word) && state.info) {
                    state.title = true;
                    state.skip = false;
                } else if (SKIP_DESTINATIONS.contains(word)) {
                    state.skip = true;
                } else if ("u".equals(word) && hasParam) {
                    int cp = param < 0 ? param + 65536 : param;
                    if (!state.skip && Character.isValidCodePoint(cp) && !Character.isISOControl(cp)) {
                        emitText(new String(Character.toChars(cp)), state, body, metaTitle);
                    }
                    skipUnits = state.uc;
                } else if (!state.skip) {
                    switch (word) {
                        case "par", "line" -> emitChar('\n', state, body, metaTitle, 0);
                        case "tab" -> emitChar('\t', state, body, metaTitle, 0);
                        case "emdash" -> emitText("—", state, body, metaTitle);
                        case "endash" -> emitText("–", state, body, metaTitle);
                        case "lquote" -> emitText("‘", state, body, metaTitle);
                        case "rquote" -> emitText("’", state, body, metaTitle);
                        case "ldblquote" -> emitText("“", state, body, metaTitle);
                        case "rdblquote" -> emitText("”", state, body, metaTitle);
                        case "bullet" -> emitText("•", state, body, metaTitle);
                        default -> { }
                    }
                }
                continue;
            }

            ignorablePrefix = false;
            flushHex(hexBuf, charset, state, body, metaTitle);
            if (skipUnits > 0) {
                skipUnits--;
                i++;
                continue;
            }
            emitChar(ch, state, body, metaTitle, 0);
            if (body.length() > NovelBook.MAX_BYTES) throw new IOException("RTF 提取正文超过 20 MiB，请先拆分书籍。");
            i++;
        }
        flushHex(hexBuf, charset, state, body, metaTitle);

        String title = cleanTitle(metaTitle.toString());
        if (title.isEmpty()) {
            title = fallbackTitle != null && !fallbackTitle.isBlank() ? fallbackTitle : path.getFileName().toString();
        }
        String text = sanitizeText(body.toString());
        if (text.isBlank()) throw new IOException("RTF 中没有可阅读的文字。");
        return new BookImporter.Imported(NovelBook.fromText(text), title);
    }

    private static void flushHex(ByteArrayOutputStream hexBuf, Charset charset, State state,
                                 StringBuilder body, StringBuilder metaTitle) {
        if (hexBuf.size() == 0) return;
        if (!state.skip) {
            String decoded = new String(hexBuf.toByteArray(), charset);
            emitText(decoded, state, body, metaTitle);
        }
        hexBuf.reset();
    }

    private static void emitChar(char c, State state, StringBuilder body, StringBuilder metaTitle, int skipUnits) {
        if (skipUnits > 0 || state.skip) return;
        if (state.title) metaTitle.append(c);
        else body.append(c);
    }

    private static void emitText(String text, State state, StringBuilder body, StringBuilder metaTitle) {
        if (state.skip) return;
        if (state.title) metaTitle.append(text);
        else body.append(text);
    }

    private static Charset codepageCharset(int cp) {
        return switch (cp) {
            case 936 -> safeCharset("GBK");
            case 950 -> safeCharset("Big5");
            case 932 -> safeCharset("Shift_JIS");
            case 949 -> safeCharset("EUC-KR");
            case 1251 -> safeCharset("windows-1251");
            case 65001 -> StandardCharsets.UTF_8;
            default -> safeCharset("windows-1252");
        };
    }

    private static Charset safeCharset(String name) {
        try { return Charset.forName(name); }
        catch (Exception e) { return StandardCharsets.UTF_8; }
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static int parseHex(char hi, char lo) {
        int a = Character.digit(hi, 16), b = Character.digit(lo, 16);
        return (a < 0 || b < 0) ? -1 : (a << 4) | b;
    }

    private static String sanitizeText(String raw) {
        var sb = new StringBuilder(raw.length());
        raw.codePoints().forEach(cp -> {
            if (cp == '\n' || cp == '\t' || !Character.isISOControl(cp)) sb.appendCodePoint(cp);
        });
        return sb.toString();
    }

    private static String cleanTitle(String value) {
        String s = sanitizeText(value).replace('\n', ' ').replaceAll("\\s+", " ").strip();
        return s.codePointCount(0, s.length()) > 200
                ? s.substring(0, s.offsetByCodePoints(0, 199)) + "…" : s;
    }
}
