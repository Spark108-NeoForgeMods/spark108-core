package ru.spark108.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ru.spark108.core.ConfigurationSection.Display;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static ru.spark108.core.ConfigurationJson.GSON;

/** Keep comments separate from configuration values, including comments in nested arrays and objects. */
final class Json5Comments {
    // JSON Pointer escapes make these reserved suffixes distinct from every possible field name.
    static final String AFTER = "/~after";
    static final String END = "/~end";
    private final Map<String, List<String>> groups = new LinkedHashMap<>();

    static String segment(String name) {
        return "/" + name.replace("~", "~0").replace("/", "~1");
    }

    void add(String path, List<String> comments) {
        if (comments != null) {
            groups.computeIfAbsent(path, ignored -> new ArrayList<>()).addAll(comments);
        }
    }

    boolean matches(String pointer, String query) {
        return contains(pointer, query) || contains(pointer + AFTER, query) || contains(pointer + END, query);
    }

    private boolean contains(String path, String query) {
        for (String line : groups.getOrDefault(path, Collections.emptyList())) {
            if (line.toLowerCase(Locale.ROOT).contains(query)) return true;
        }
        return false;
    }

    Json5Comments edited(String prefix, Json5Comments input, boolean replace) {
        if (input == null || !replace && input.groups.isEmpty()) return this;
        Json5Comments result = new Json5Comments();
        result.groups.putAll(groups);
        // Raw branch text contains its own comments. A scalar field or command supplies only the value.
        if (replace) {
            String descendant = prefix + "/";
            result.groups.keySet().removeIf(path -> path.equals(prefix) || path.startsWith(descendant));
        }
        input.groups.forEach((path, lines) -> result.groups.put(prefix + path, lines));
        return result;
    }

    String renderBranch(JsonElement value, String path) {
        StringBuilder out = new StringBuilder();
        before(out, path, "", null);
        write(out, value, path, "", Collections.emptyMap());
        after(out, path, "");
        return out.toString();
    }

    String render(JsonObject values, Display header, Map<String, Display> labels) {
        StringBuilder out = new StringBuilder();
        before(out, "", "", header);
        write(out, values, "", "", labels);
        after(out, "", "");
        return out.toString();
    }

    private void write(StringBuilder out, JsonElement value, String path, String indent, Map<String, Display> labels) {
        boolean object = value.isJsonObject();
        if (!object && !value.isJsonArray()) {
            out.append(GSON.toJson(value));
            return;
        }
        out.append(object ? '{' : '[');
        String nested = indent + "  ";
        int size = object ? value.getAsJsonObject().entrySet().size() : value.getAsJsonArray().size();
        if (size > 0 || groups.containsKey(path + END)) {
            out.append('\n');
            int index = 0;
            if (object) {
                for (Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
                    String key = entry.getKey();
                    String child = path + segment(key);
                    before(out, child, nested, path.isEmpty() ? labels.get(key) : null);
                    out.append(nested).append(GSON.toJson(key)).append(": ");
                    write(out, entry.getValue(), child, nested, labels);
                    if (++index < size) out.append(',');
                    after(out, child, nested);
                    out.append('\n');
                }
            } else {
                for (JsonElement element : value.getAsJsonArray()) {
                    String child = path + segment(Integer.toString(index));
                    before(out, child, nested, null);
                    out.append(nested);
                    write(out, element, child, nested, labels);
                    if (++index < size) out.append(',');
                    after(out, child, nested);
                    out.append('\n');
                }
            }
            before(out, path + END, nested, null);
            out.append(indent);
        }
        out.append(object ? '}' : ']');
    }

    private void before(StringBuilder out, String path, String indent, Display display) {
        List<String> generated = Collections.emptyList();
        if (display != null) {
            generated = new ArrayList<>();
            for (String text : new String[]{display.title(), display.description()}) {
                if (text.isEmpty()) continue;
                for (String line : text.split("\\R", -1)) {
                    String comment = "// " + line;
                    generated.add(comment);
                    // The Minecraft text widget escapes formatting markers in raw documents.
                    if (line.indexOf('§') >= 0) generated.add(comment.replace("§", "\\u00a7"));
                    out.append(indent).append(comment).append('\n');
                }
            }
        }
        for (String comment : groups.getOrDefault(path, Collections.emptyList())) {
            if (!generated.contains(comment)) {
                out.append(indent).append(comment).append('\n');
            }
        }
    }

    private void after(StringBuilder out, String path, String indent) {
        boolean first = true;
        for (String comment : groups.getOrDefault(path + AFTER, Collections.emptyList())) {
            if (first) out.append(' ');
            else out.append('\n').append(indent);
            out.append(comment);
            first = false;
        }
    }
}
