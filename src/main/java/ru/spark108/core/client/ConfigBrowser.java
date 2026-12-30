package ru.spark108.core.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ru.spark108.core.ConfigEditor;
import ru.spark108.core.ConfigurationSection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Client-side state. Never consult the client's local configuration registry. */
final class ConfigBrowser {
    static final class Row {
        final String id;
        final String originalTitle;
        final String title;
        final String detail;
        final String description;

        Row(String id, String originalTitle, String detail, ConfigurationSection.Display label) {
            this.id = id;
            this.originalTitle = originalTitle;
            this.title = label == null || label.title().isEmpty() ? originalTitle : label.title();
            this.detail = detail;
            this.description = label == null ? "" : label.description();
        }

        String tooltip() {
            String heading = title.equals(originalTitle) ? title : title + " (" + originalTitle + ")";
            return description.isEmpty() ? heading : heading + "\n" + description;
        }
    }

    private final List<Row> catalog = new ArrayList<>();
    private final Set<String> protectedFiles = new HashSet<>();
    final List<Row> files = new ArrayList<>();
    final List<Row> fields = new ArrayList<>();
    final List<JsonPrimitive> choices = new ArrayList<>();
    String address;
    Row currentField;
    private String initial = "";
    String draft = "";
    String status = "";
    boolean error;
    boolean pending;
    boolean raw;
    private boolean plainString;
    private ConfigEditor.Response file;
    private JsonObject values;

    ConfigBrowser(Map<String, String> names) {
        this(names, null, null);
    }

    ConfigBrowser(Map<String, String> names, Map<String, ConfigurationSection.Display> labels, Set<String> locked) {
        if (locked != null) {
            protectedFiles.addAll(locked);
        }
        names.forEach((id, name) -> {
            String[] path = id.split("\\.");
            String root = ConfigurationSection.DEFAULT_ROOT.equals(path[0]) ? "" : "  [" + path[0] + "]";
            catalog.add(new Row(id, name, path[2] + ".json5" + root, labels == null ? null : labels.get(id)));
        });
        catalog.sort(Comparator.comparing((Row row) -> row.title, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(row -> row.detail).thenComparing(row -> row.id));
        files.addAll(catalog);
    }

    void filter(String input) {
        String query = input.trim().toLowerCase(Locale.ROOT);
        files.clear();
        for (Row row : catalog) {
            String text = row.title + " " + row.originalTitle + " " + row.detail + " " + row.id + " " + row.description;
            if (text.toLowerCase(Locale.ROOT).contains(query)) {
                files.add(row);
            }
        }
    }

    boolean loaded() {
        return file != null;
    }

    boolean isProtected(String id) {
        return protectedFiles.contains(id);
    }

    boolean editing() {
        return raw || currentField != null;
    }

    boolean dirty() {
        return !initial.equals(draft);
    }

    void setDraft(String text) {
        if (!text.equals(draft)) {
            draft = text;
            error = false;
            status = "";
        }
    }

    private void clearFile() {
        file = null;
        values = null;
        fields.clear();
        pending = false;
        cancel();
    }

    String open(String id) {
        address = id;
        clearFile();
        if (isProtected(id)) {
            return null;
        }
        pending = true;
        status = "Загрузка...";
        return ConfigEditor.request(id, -1, null, null);
    }

    String save() {
        String json = plainString ? new JsonPrimitive(draft).toString() : draft;
        String request = ConfigEditor.request(address, file.revision, raw ? null : currentField.id, json);
        pending = true;
        error = false;
        status = "Сохранение...";
        return request;
    }

    void fail(String message) {
        pending = false;
        error = true;
        status = message;
    }

    void receive(ConfigEditor.Response response) {
        if (response.error != null) {
            if (response.protectedFiles != null && response.protectedFiles.contains(address)) {
                protectedFiles.add(address);
                clearFile();
                return;
            }
            fail(response.error);
            return;
        }
        boolean saved = editing();
        boolean showDocument = raw;
        pending = false;
        file = response;
        values = file.values();
        fields.clear();
        for (String name : file.choices.keySet()) {
            JsonElement value = values.get(name);
            fields.add(new Row(name, name, isString(value) ? value.getAsString() : value.toString(),
                    file.labels == null ? null : file.labels.get(name)));
        }
        cancel();
        if (showDocument) {
            edit(null);
        }
        if (saved) {
            status = "Сохранено";
        }
    }

    void cancel() {
        choices.clear();
        currentField = null;
        raw = false;
        plainString = false;
        initial = draft = "";
        error = false;
        status = "";
    }

    void edit(String name) {
        cancel();
        raw = name == null;
        if (raw) {
            // Keep the original JSON5 text, including comments absent from values().
            initial = literal(file.document);
        } else {
            currentField = fields.stream().filter(row -> row.id.equals(name)).findFirst().orElseThrow(IllegalArgumentException::new);
            choices.addAll(file.choices.get(name));
            JsonElement value = values.get(name);
            plainString = choices.isEmpty() && isString(value) && !value.getAsString().contains("§");
            initial = plainString ? value.getAsString() : literal(value.toString());
        }
        draft = initial;
    }

    void cycle() {
        int index = 0;
        while (index < choices.size() && !literal(choices.get(index).toString()).equals(draft)) {
            index++;
        }
        int next = index == choices.size() ? 0 : (index + 1) % choices.size();
        setDraft(literal(choices.get(next).toString()));
    }

    static String literal(String text) {
        return text.replace("§", "\\u00a7");
    }

    private static boolean isString(JsonElement element) {
        return element.isJsonPrimitive() && element.getAsJsonPrimitive().isString();
    }
}
