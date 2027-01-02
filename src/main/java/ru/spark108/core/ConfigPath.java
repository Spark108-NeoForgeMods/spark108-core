package ru.spark108.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Map;

/** An object key is always literal. Only an array interprets its next segment as an index. */
final class ConfigPath {
    private ConfigPath() {}

    static String pointer(List<String> path) {
        StringBuilder pointer = new StringBuilder();
        for (String part : path) pointer.append(Json5Comments.segment(part));
        return pointer.toString();
    }

    static JsonElement child(JsonElement parent, String key) {
        if (parent.isJsonObject()) {
            JsonElement value = parent.getAsJsonObject().get(key);
            if (value != null) return value;
        } else if (parent.isJsonArray()) {
            try {
                int index = Integer.parseInt(key);
                JsonArray array = parent.getAsJsonArray();
                if (index >= 0 && index < array.size() && Integer.toString(index).equals(key)) {
                    return array.get(index);
                }
            } catch (NumberFormatException ignored) {
                // A stale or invalid index is handled like a missing key.
            }
        }
        throw new IllegalArgumentException("Параметр не найден. Откройте настройки заново.");
    }

    /** Rebuild only containers along the path. Do not mutate the live tree before validation and disk I/O. */
    static JsonElement replace(JsonElement node, List<String> path, int depth, JsonElement value) {
        if (depth == path.size()) {
            if (!node.isJsonNull() && !sameType(node, value)) {
                throw new IllegalArgumentException("Нельзя менять тип вложенного параметра.");
            }
            return value;
        }
        String key = path.get(depth);
        JsonElement changed = replace(child(node, key), path, depth + 1, value);
        if (node.isJsonArray()) {
            int index = Integer.parseInt(key);
            JsonArray result = new JsonArray();
            int i = 0;
            for (JsonElement element : node.getAsJsonArray()) {
                result.add(i++ == index ? changed : element);
            }
            return result;
        }
        JsonObject result = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : node.getAsJsonObject().entrySet()) {
            result.add(entry.getKey(), key.equals(entry.getKey()) ? changed : entry.getValue());
        }
        return result;
    }

    static boolean sameType(JsonElement a, JsonElement b) {
        if (!a.isJsonPrimitive() || !b.isJsonPrimitive()) return a.getClass() == b.getClass();
        return a.getAsJsonPrimitive().isString() == b.getAsJsonPrimitive().isString()
                && a.getAsJsonPrimitive().isBoolean() == b.getAsJsonPrimitive().isBoolean();
    }
}
