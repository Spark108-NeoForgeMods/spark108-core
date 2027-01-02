package ru.spark108.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** JSON5 lexer and recursive descent reader shared by files, commands and editor requests. */
final class Json5Reader {
    private static final Pattern NUMBER = Pattern.compile(
            "[+-]?(?:0[xX][0-9a-fA-F]+|Infinity|NaN|(?:(?:0|[1-9][0-9]*)(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?)");
    private final String text;
    private int pos;
    final Json5Comments comments = new Json5Comments();

    Json5Reader(String text) {
        this.text = text;
    }

    boolean matchesGson(JsonObject expected) {
        try {
            // A trailing array comma can silently add null. Successful parsing alone is insufficient.
            return expected.equals(JsonParser.parseString(text));
        } catch (JsonParseException ignored) {
            return false;
        }
    }

    JsonObject readObject() throws IOException {
        JsonElement result = read();
        if (!result.isJsonObject()) throw error("Ожидался объект JSON5");
        return result.getAsJsonObject();
    }

    JsonElement read() throws IOException {
        return read(0);
    }

    JsonElement readField() throws IOException {
        // The enclosing configuration object counts towards the same limit on reload.
        return read(1);
    }

    private JsonElement read(int depth) throws IOException {
        comments.add("", whitespace(false));
        JsonElement value = value("", depth);
        comments.add(Json5Comments.AFTER, whitespace(false));
        if (pos != text.length()) {
            throw error("Ожидалось одно значение");
        }
        return value;
    }

    private JsonElement value(String path, int depth) throws IOException {
        if (depth > 64) {
            throw error("Слишком много уровней вложенности");
        }
        if (take('{')) return container(path, depth, true);
        if (take('[')) return container(path, depth, false);
        if (quoted()) return new JsonPrimitive(string());
        if (take("null")) return JsonNull.INSTANCE;
        if (take("true")) return new JsonPrimitive(true);
        if (take("false")) return new JsonPrimitive(false);

        Matcher match = NUMBER.matcher(text).region(pos, text.length());
        if (!match.lookingAt()) throw error("Ожидалось значение JSON5");
        String token = match.group();
        pos = match.end();
        try {
            if (token.endsWith("Infinity") || token.endsWith("NaN")) {
                return new JsonPrimitive(Double.valueOf(token));
            }
            int sign = token.startsWith("-") || token.startsWith("+") ? 1 : 0;
            if (token.regionMatches(true, sign, "0x", 0, 2)) {
                return new JsonPrimitive(new BigInteger(token.substring(0, sign) + token.substring(sign + 2), 16));
            }
            return new JsonPrimitive(new BigDecimal(token));
        } catch (NumberFormatException invalid) {
            throw error("Некорректное число");
        }
    }

    private JsonElement container(String path, int depth, boolean object) throws IOException {
        JsonElement result = object ? new JsonObject() : new JsonArray();
        char end = object ? '}' : ']';
        int index = 0;
        while (true) {
            List<String> before = whitespace(false);
            if (take(end)) {
                comments.add(path + Json5Comments.END, before);
                return result;
            }
            String key = object ? (quoted() ? string() : identifier()) : Integer.toString(index++);
            String child = path + Json5Comments.segment(key);
            comments.add(child, before);
            if (object) {
                if (result.getAsJsonObject().has(key)) throw error("Повторяется ключ " + key);
                comments.add(child, whitespace(false));
                if (!take(':')) throw error("Ожидалось двоеточие");
                comments.add(child, whitespace(false));
            }
            JsonElement member = value(child, depth + 1);
            if (object) result.getAsJsonObject().add(key, member);
            else result.getAsJsonArray().add(member);

            comments.add(child + Json5Comments.AFTER, whitespace(false));
            if (take(end)) return result;
            if (!take(',')) throw error("Ожидалась запятая или " + end);
            comments.add(child + Json5Comments.AFTER, whitespace(true));
        }
    }

    private String identifier() throws IOException {
        StringBuilder name = new StringBuilder();
        while (pos < text.length()) {
            boolean escaped = take("\\u");
            int cp = escaped ? hex(4) : text.codePointAt(pos);
            boolean valid = cp == '$' || cp == '_' || (name.length() == 0
                    ? Character.isUnicodeIdentifierStart(cp)
                    : cp == 0x200c || cp == 0x200d
                    || Character.isUnicodeIdentifierPart(cp) && !Character.isIdentifierIgnorable(cp));
            if (!valid) {
                if (escaped) throw error("Недопустимый символ в ключе");
                break;
            }
            name.appendCodePoint(cp);
            if (!escaped) pos += Character.charCount(cp);
        }
        if (name.length() == 0) throw error("Ожидалось имя поля");
        return name.toString();
    }

    private boolean quoted() {
        return pos < text.length() && (text.charAt(pos) == '"' || text.charAt(pos) == '\'');
    }

    private String string() throws IOException {
        char quote = text.charAt(pos++);
        StringBuilder out = new StringBuilder();
        while (pos < text.length()) {
            char c = text.charAt(pos++);
            if (c == quote) return out.toString();
            if (c == '\r' || c == '\n') throw error("Перенос строки без экранирования");
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (pos == text.length()) break;
            c = text.charAt(pos++);
            if (lineBreak(c)) {
                if (c == '\r') take('\n');
                continue;
            }
            switch (c) {
                case 'b': out.append('\b'); break;
                case 'f': out.append('\f'); break;
                case 'n': out.append('\n'); break;
                case 'r': out.append('\r'); break;
                case 't': out.append('\t'); break;
                case 'v': out.append('\013'); break;
                case 'x': out.append(hex(2)); break;
                case 'u': out.append(hex(4)); break;
                case '0':
                    if (pos < text.length() && digit(text.charAt(pos))) throw error("Неверное экранирование");
                    out.append('\0');
                    break;
                default:
                    if (digit(c)) throw error("Неверное экранирование");
                    out.append(c);
            }
        }
        throw error("Незакрытая строка");
    }

    private char hex(int count) throws IOException {
        int value = 0;
        for (int i = 0; i < count; i++) {
            if (pos >= text.length()) throw error("Неполная escape-последовательность");
            char c = text.charAt(pos++);
            int digit = Character.digit(c, 16);
            if (digit < 0 || c > 127) throw error("Ожидалась шестнадцатеричная цифра");
            value = value * 16 + digit;
        }
        return (char) value;
    }

    private List<String> whitespace(boolean sameLine) throws IOException {
        List<String> found = null;
        while (pos < text.length()) {
            int start = pos;
            char c = text.charAt(pos);
            if (sameLine && lineBreak(c)) break;
            if (c == '\ufeff' || Character.isSpaceChar(c) || c >= '\t' && c <= '\r') {
                pos++;
                continue;
            }
            if (take("//")) {
                while (pos < text.length() && !lineBreak(text.charAt(pos))) pos++;
            } else if (take("/*")) {
                int end = text.indexOf("*/", pos);
                if (end < 0) throw error("Незакрытый комментарий");
                pos = end + 2;
            } else {
                break;
            }
            if (found == null) found = new ArrayList<>();
            found.add(text.substring(start, pos));
        }
        return found;
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean lineBreak(char c) {
        return c == '\r' || c == '\n' || c == '\u2028' || c == '\u2029';
    }

    private boolean take(char c) {
        if (pos == text.length() || text.charAt(pos) != c) return false;
        pos++;
        return true;
    }

    private boolean take(String token) {
        if (!text.startsWith(token, pos)) return false;
        pos += token.length();
        return true;
    }

    private IOException error(String message) {
        return new IOException(message + " (позиция " + (pos + 1) + ").");
    }
}
