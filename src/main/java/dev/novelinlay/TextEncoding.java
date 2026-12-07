package dev.novelinlay;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;

/** Strict decoding: explicit choices never silently fall back or replace bad bytes. */
final class TextEncoding {
    static final String AUTO = "自动识别";
    static final String[] CHOICES = {AUTO, "UTF-8", "GB18030", "GBK", "Big5", "Big5-HKSCS",
            "UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE", "windows-1252"};
    record Decoded(String text, String charset) { }
    private record Bom(String charset, int length) { }

    static Decoded decode(byte[] bytes, String choice) throws IOException {
        if (!Arrays.asList(CHOICES).contains(choice)) throw new IOException("不支持的 TXT 编码：" + choice);
        Bom bom = bom(bytes);
        if (bom != null) {
            if (!choice.equals(AUTO) && !choice.equalsIgnoreCase(bom.charset()))
                throw new IOException("文件标记为 " + bom.charset() + "，请选自动识别或对应编码。");
            return decodeAs(bytes, bom.charset(), bom.length());
        }
        if (!choice.equals(AUTO)) return decodeAs(bytes, choice, 0);
        // Only infer unmarked UTF-16/32 when byte positions provide a strong signal.
        String unicode = unmarkedUnicode(bytes);
        if (unicode != null) return decodeAs(bytes, unicode, 0);
        for (String charset : List.of("UTF-8", "GB18030", "Big5-HKSCS")) {
            try { return decodeAs(bytes, charset, 0); }
            catch (IOException ignored) { }
        }
        throw new IOException("无法自动识别 TXT 编码。请在导入窗口选择编码并查看预览；文件也可能已损坏。");
    }

    private static Decoded decodeAs(byte[] bytes, String charset, int skip) throws IOException {
        try {
            String text = Charset.forName(charset).newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, skip, bytes.length - skip)).toString();
            // Older text exporters use FF/VT/NEL as paragraph breaks and DOS EOF at the end.
            text = text.replace('\f', '\n').replace('\u000b', '\n').replace('\u0085', '\n');
            int end = text.length();
            while (end > 0 && text.charAt(end - 1) == '\u001a') end--;
            if (end != text.length()) text = text.substring(0, end);
            if (text.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t'))
                throw new IOException("按 " + charset + " 解码后含非文本控制字符，请尝试其他编码或检查文件格式。");
            return new Decoded(text, charset);
        } catch (CharacterCodingException e) {
            throw new IOException("文件不符合 " + charset + " 编码，或字符数据已损坏；请切换编码后查看预览。", e);
        }
    }

    private static Bom bom(byte[] b) {
        if (starts(b, 0xff, 0xfe, 0, 0)) return new Bom("UTF-32LE", 4);
        if (starts(b, 0, 0, 0xfe, 0xff)) return new Bom("UTF-32BE", 4);
        if (starts(b, 0xef, 0xbb, 0xbf)) return new Bom("UTF-8", 3);
        if (starts(b, 0xff, 0xfe)) return new Bom("UTF-16LE", 2);
        if (starts(b, 0xfe, 0xff)) return new Bom("UTF-16BE", 2);
        return null;
    }
    private static boolean starts(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if ((bytes[i] & 255) != prefix[i]) return false;
        return true;
    }
    private static String unmarkedUnicode(byte[] bytes) {
        int length = Math.min(bytes.length, 8192);
        if (length >= 8) {
            int groups = length / 4, le = 0, be = 0;
            for (int i = 0; i < groups * 4; i += 4) {
                if (bytes[i + 3] == 0 && bytes[i + 2] == 0) le++;
                if (bytes[i] == 0 && bytes[i + 1] == 0) be++;
            }
            if (le >= groups * .8 && le > be * 3) return "UTF-32LE";
            if (be >= groups * .8 && be > le * 3) return "UTF-32BE";
        }
        if (length >= 4) {
            int pairs = length / 2, even = 0, odd = 0;
            for (int i = 0; i < pairs * 2; i += 2) {
                if (bytes[i] == 0) even++;
                if (bytes[i + 1] == 0) odd++;
            }
            if (odd >= 2 && odd >= pairs * .2 && odd > even * 3) return "UTF-16LE";
            if (even >= 2 && even >= pairs * .2 && even > odd * 3) return "UTF-16BE";
        }
        return null;
    }
}
