package ru.spark108.core;

import com.google.gson.JsonElement;

import java.util.Locale;
import java.util.Map;

final class ConfigSearch {
    private ConfigSearch() {
    }

    /** Searches a subtree using a nonempty query already lowercased with Locale.ROOT. */
    static boolean matches(JsonElement value, String pointer, Json5Comments comments, String query) {
        if (comments.matches(pointer, query)) {
            return true;
        }
        if (value.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
                String key = entry.getKey();
                if (key.toLowerCase(Locale.ROOT).contains(query)
                        || matches(entry.getValue(), pointer + Json5Comments.segment(key), comments, query)) {
                    return true;
                }
            }
        } else if (value.isJsonArray()) {
            int index = 0;
            for (JsonElement element : value.getAsJsonArray()) {
                if (matches(element, pointer + Json5Comments.segment(Integer.toString(index++)), comments, query)) {
                    return true;
                }
            }
        } else {
            String text = value.isJsonNull() ? "null" : value.getAsString();
            return text.toLowerCase(Locale.ROOT).contains(query);
        }
        return false;
    }
}
