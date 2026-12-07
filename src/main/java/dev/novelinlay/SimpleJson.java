package dev.novelinlay;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal recursive-descent JSON parser with no external runtime dependencies. */
final class SimpleJson {
    private static final int MAX_DEPTH = 64;

    record Num(String raw) {
        @Override public String toString() { return raw; }
    }

    private final String text;
    private int pos;

    private SimpleJson(String text) {
        this.text = text;
    }

    static Object parse(String input) throws IOException {
        if (input == null) throw new IOException("JSON 输入为空。");
        var parser = new SimpleJson(input);
        parser.skipWhitespace();
        Object value = parser.readValue(0);
        parser.skipWhitespace();
        if (parser.pos < parser.text.length()) {
            throw parser.error("JSON 尾部存在多余内容");
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> asObject(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    @SuppressWarnings("unchecked")
    static List<Object> asArray(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : null;
    }

    static String asString(Object value) {
        if (value instanceof String s) return s;
        if (value instanceof Num n) return n.raw();
        if (value instanceof Boolean b) return b.toString();
        return "";
    }

    static int asInt(Object value, int defaultVal) {
        if (value instanceof Num n) {
            try { return Integer.parseInt(n.raw()); }
            catch (NumberFormatException e) {
                try { return (int) Double.parseDouble(n.raw()); }
                catch (NumberFormatException ignored) { return defaultVal; }
            }
        }
        if (value instanceof String s && !s.isBlank()) {
            try { return Integer.parseInt(s.strip()); }
            catch (NumberFormatException ignored) { return defaultVal; }
        }
        return defaultVal;
    }

    static long asLong(Object value, long defaultVal) {
        if (value instanceof Num n) {
            try { return Long.parseLong(n.raw()); }
            catch (NumberFormatException e) {
                try { return (long) Double.parseDouble(n.raw()); }
                catch (NumberFormatException ignored) { return defaultVal; }
            }
        }
        if (value instanceof String s && !s.isBlank()) {
            try { return Long.parseLong(s.strip()); }
            catch (NumberFormatException ignored) { return defaultVal; }
        }
        return defaultVal;
    }

    static boolean asBool(Object value) {
        if (value instanceof Boolean b) return b;
        if (value instanceof Num n) return !"0".equals(n.raw()) && !"0.0".equals(n.raw());
        if (value instanceof String s) return "true".equalsIgnoreCase(s.strip()) || "1".equals(s.strip());
        return false;
    }

    private Object readValue(int depth) throws IOException {
        if (depth > MAX_DEPTH) throw error("JSON 嵌套层数过多");
        skipWhitespace();
        if (pos >= text.length()) throw error("JSON 内容意外结束");
        char ch = text.charAt(pos);
        return switch (ch) {
            case '{' -> readObject(depth);
            case '[' -> readArray(depth);
            case '"' -> readString();
            case 't' -> readLiteral("true", Boolean.TRUE);
            case 'f' -> readLiteral("false", Boolean.FALSE);
            case 'n' -> readLiteral("null", null);
            default -> {
                if (ch == '-' || (ch >= '0' && ch <= '9')) yield readNumber();
                throw error("无法识别的 JSON 字符：" + ch);
            }
        };
    }

    private Map<String, Object> readObject(int depth) throws IOException {
        pos++; // '{'
        var map = new LinkedHashMap<String, Object>();
        skipWhitespace();
        if (pos < text.length() && text.charAt(pos) == '}') {
            pos++;
            return map;
        }
        while (true) {
            skipWhitespace();
            if (pos >= text.length() || text.charAt(pos) != '"') throw error("JSON 对象缺少键名");
            String key = readString();
            skipWhitespace();
            if (pos >= text.length() || text.charAt(pos) != ':') throw error("JSON 对象缺少冒号");
            pos++;
            Object val = readValue(depth + 1);
            map.put(key, val);
            skipWhitespace();
            if (pos >= text.length()) throw error("JSON 对象未闭合");
            char next = text.charAt(pos++);
            if (next == '}') return map;
            if (next != ',') throw error("JSON 对象缺少逗号或右括号");
        }
    }

    private List<Object> readArray(int depth) throws IOException {
        pos++; // '['
        var list = new ArrayList<Object>();
        skipWhitespace();
        if (pos < text.length() && text.charAt(pos) == ']') {
            pos++;
            return list;
        }
        while (true) {
            list.add(readValue(depth + 1));
            skipWhitespace();
            if (pos >= text.length()) throw error("JSON 数组未闭合");
            char next = text.charAt(pos++);
            if (next == ']') return list;
            if (next != ',') throw error("JSON 数组缺少逗号或右中括号");
        }
    }

    private String readString() throws IOException {
        pos++; // opening '"'
        var sb = new StringBuilder();
        while (pos < text.length()) {
            char ch = text.charAt(pos++);
            if (ch == '"') return sb.toString();
            if (ch < 0x20) throw error("JSON 字符串包含未转义控制字符");
            if (ch != '\\') {
                sb.append(ch);
                continue;
            }
            if (pos >= text.length()) throw error("JSON 字符串转义未结束");
            char esc = text.charAt(pos++);
            switch (esc) {
                case '"', '\\', '/' -> sb.append(esc);
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'u' -> sb.append(readHexUnit());
                default -> throw error("无效的 JSON 转义字符：\\" + esc);
            }
        }
        throw error("JSON 字符串未闭合");
    }

    private char readHexUnit() throws IOException {
        if (pos + 4 > text.length()) throw error("JSON Unicode 转义不完整");
        int code = 0;
        for (int i = 0; i < 4; i++) {
            char c = text.charAt(pos++);
            int digit = Character.digit(c, 16);
            if (digit < 0) throw error("无效的十六进制转义：" + c);
            code = (code << 4) | digit;
        }
        return (char) code;
    }

    private Object readLiteral(String literal, Object value) throws IOException {
        if (!text.startsWith(literal, pos)) throw error("无效的 JSON 字面量");
        pos += literal.length();
        return value;
    }

    private Num readNumber() throws IOException {
        int start = pos;
        if (text.charAt(pos) == '-') pos++;
        if (pos >= text.length()) throw error("无效的 JSON 数字");
        if (text.charAt(pos) == '0') {
            pos++;
        } else if (text.charAt(pos) >= '1' && text.charAt(pos) <= '9') {
            while (pos < text.length() && text.charAt(pos) >= '0' && text.charAt(pos) <= '9') pos++;
        } else {
            throw error("无效的 JSON 数字");
        }
        if (pos < text.length() && text.charAt(pos) == '.') {
            pos++;
            if (pos >= text.length() || text.charAt(pos) < '0' || text.charAt(pos) > '9') {
                throw error("无效的 JSON 小数");
            }
            while (pos < text.length() && text.charAt(pos) >= '0' && text.charAt(pos) <= '9') pos++;
        }
        if (pos < text.length() && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E')) {
            pos++;
            if (pos < text.length() && (text.charAt(pos) == '+' || text.charAt(pos) == '-')) pos++;
            if (pos >= text.length() || text.charAt(pos) < '0' || text.charAt(pos) > '9') {
                throw error("无效的 JSON 指数");
            }
            while (pos < text.length() && text.charAt(pos) >= '0' && text.charAt(pos) <= '9') pos++;
        }
        return new Num(text.substring(start, pos));
    }

    private void skipWhitespace() {
        while (pos < text.length()) {
            char ch = text.charAt(pos);
            if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') pos++;
            else break;
        }
    }

    private IOException error(String message) {
        return new IOException(message + "（位置 " + pos + "）。");
    }
}
