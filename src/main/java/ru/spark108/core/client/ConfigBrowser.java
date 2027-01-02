package ru.spark108.core.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import ru.spark108.core.ConfigEditor;
import ru.spark108.core.ConfigurationSection;

import java.util.ArrayList;
import java.util.Collections;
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
    final List<Row> mods = new ArrayList<>();
    private Row mod;
    private boolean searchable;
    private String query = "";
    private long searchAt;
    private boolean searching;
    private final Set<String> matchingFields = new HashSet<>();
    private int firstMatch = -1;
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
    private ConfigEditor.Document values;
    private final List<String> branch = new ArrayList<>();
    private String location = "";

    ConfigBrowser(Map<String, String> names) {
        this(names, null, null);
    }

    ConfigBrowser(Map<String, String> names, Map<String, ConfigurationSection.Display> labels, Set<String> locked) {
        if (locked != null) {
            protectedFiles.addAll(locked);
        }
        Set<String> modIds = new HashSet<>();
        names.forEach((id, name) -> {
            String[] path = id.split("\\.");
            String root = ConfigurationSection.DEFAULT_ROOT.equals(path[0]) ? "" : "  [" + path[0] + "]";
            catalog.add(new Row(id, name, path[2] + ".json5" + root, labels == null ? null : labels.get(id)));
            if (modIds.add(path[1])) mods.add(new Row(path[1], name, path[1], null));
        });
        mods.sort(Comparator.comparing((Row row) -> row.title, String.CASE_INSENSITIVE_ORDER).thenComparing(row -> row.id));
        mod = new Row("", "Все моды", "Все конфигурации", null);
        mods.add(0, mod);
        catalog.sort(Comparator.comparing((Row row) -> row.title, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(row -> row.detail).thenComparing(row -> row.id));
        files.addAll(catalog);
    }

    Row mod() {
        return mod;
    }

    void selectMod(String id) {
        if (mod.id.equals(id)) return;
        mod = mods.stream().filter(row -> row.id.equals(id)).findFirst().orElseThrow(IllegalArgumentException::new);
        startSearch();
    }

    void enableSearch(boolean enabled) {
        searchable = enabled;
    }

    void filter(String input) {
        String text = input.trim().toLowerCase(Locale.ROOT);
        if (!query.equals(text)) {
            query = text;
            startSearch();
        }
    }

    private void startSearch() {
        searching = searchable && !query.isEmpty();
        searchAt = searching ? System.nanoTime() + 250_000_000L : 0;
        filterFiles(Collections.emptySet());
        highlight();
    }

    boolean searching() {
        return searching;
    }

    String pollSearch() {
        if (searchAt == 0 || System.nanoTime() - searchAt < 0) return null;
        searchAt = 0;
        return ConfigEditor.search(query, mod.id);
    }

    boolean receiveSearch(ConfigEditor.Response response) {
        // A search can finish after the user has typed more or selected a different mod.
        if (query.isEmpty() || !query.equals(response.query) || !mod.id.equals(response.modId)) return false;
        searching = false;
        searchAt = 0;
        if (response.error != null) {
            error = true;
            status = response.error;
            return true;
        }
        if (response.protectedFiles != null) {
            protectedFiles.removeIf(this::inScope);
            protectedFiles.addAll(response.protectedFiles);
            if (isProtected(address)) clearFile();
        }
        filterFiles(response.matches);
        return true;
    }

    private boolean inScope(String id) {
        return mod.id.isEmpty() || id.startsWith(mod.id + ".", id.indexOf('.') + 1);
    }

    private void filterFiles(Set<String> matches) {
        files.clear();
        for (Row row : catalog) {
            if (!inScope(row.id) || !query.isEmpty() && isProtected(row.id)) continue;
            String text = row.title + " " + row.originalTitle + " " + row.detail + " " + row.id + " " + row.description;
            if (matches.contains(row.id) || text.toLowerCase(Locale.ROOT).contains(query)) {
                files.add(row);
            }
        }
    }

    private void highlight() {
        matchingFields.clear();
        firstMatch = -1;
        if (query.isEmpty() || !loaded() || !inScope(address)) return;
        boolean array = values.valueAt(branch).isJsonArray();
        List<String> path = new ArrayList<>(branch);
        for (int i = 0; i < fields.size(); i++) {
            Row row = fields.get(i);
            path.add(row.id);
            // The index in an array row is a navigation label, not a key in the file.
            boolean label = !array && (row.id.toLowerCase(Locale.ROOT).contains(query)
                    || row.title.toLowerCase(Locale.ROOT).contains(query)
                    || row.description.toLowerCase(Locale.ROOT).contains(query));
            if (label || values.matches(path, query)) {
                if (firstMatch < 0) firstMatch = i;
                matchingFields.add(row.id);
            }
            path.remove(path.size() - 1);
        }
    }

    boolean matches(String key) {
        return matchingFields.contains(key);
    }

    int firstMatch() {
        return firstMatch;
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
        branch.clear();
        location = "";
        firstMatch = -1;
        matchingFields.clear();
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
        List<String> path = new ArrayList<>(branch);
        if (!raw) path.add(currentField.id);
        String request = raw ? ConfigEditor.requestBranch(address, file.revision, path, json)
                : ConfigEditor.requestAt(address, file.revision, path, json);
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
        if (response.accessDenied) {
            clearFile();
            catalog.clear();
            files.clear();
            searching = searchable = false;
            searchAt = 0;
            query = "";
            fail(response.error);
            return;
        }
        if (response.error != null) {
            if (response.protectedFiles != null && response.protectedFiles.contains(address)) {
                protectedFiles.add(address);
                clearFile();
                if (!query.isEmpty()) startSearch();
                return;
            }
            fail(response.error);
            return;
        }
        boolean saved = editing();
        boolean showDocument = raw;
        pending = false;
        file = response;
        values = file.parsed();
        cancel();
        boolean sameBranch = rebuild();
        if (showDocument && sameBranch) {
            edit(null);
        }
        if (saved) {
            status = "Сохранено";
            if (!query.isEmpty()) startSearch();
        }
    }

    boolean nested() {
        return !branch.isEmpty();
    }

    String location() {
        return location;
    }

    void up() {
        if (pending || editing() || !nested()) return;
        branch.remove(branch.size() - 1);
        cancel();
        rebuild();
    }

    private boolean rebuild() {
        fields.clear();
        int previousDepth = branch.size();
        StringBuilder title = new StringBuilder();
        JsonElement node = values.valueAt(Collections.emptyList());
        for (int i = 0; i < branch.size(); i++) {
            String key = branch.get(i);
            JsonElement child;
            try {
                child = values.valueAt(branch.subList(0, i + 1));
            } catch (IllegalArgumentException missing) {
                child = null;
            }
            if (child == null || !child.isJsonObject() && !child.isJsonArray()) {
                // A nullable field or a change listener can replace a container during a save.
                branch.subList(i, branch.size()).clear();
                break;
            }
            if (node.isJsonArray()) title.append('[').append(key).append(']');
            else {
                if (title.length() > 0) title.append(" > ");
                title.append(key);
            }
            node = child;
        }
        location = title.toString();
        if (!nested()) {
            for (String key : file.choices.keySet()) {
                fields.add(new Row(key, key, detail(node.getAsJsonObject().get(key)),
                        file.labels == null ? null : file.labels.get(key)));
            }
        } else if (node.isJsonArray()) {
            int index = 0;
            for (JsonElement element : node.getAsJsonArray()) {
                String key = Integer.toString(index++);
                fields.add(new Row(key, "[" + key + "]" + itemName(element), detail(element), null));
            }
        } else {
            for (Map.Entry<String, JsonElement> entry : node.getAsJsonObject().entrySet()) {
                String key = entry.getKey();
                fields.add(new Row(key, key.isEmpty() ? "\"\"" : key, detail(entry.getValue()), null));
            }
        }
        highlight();
        return previousDepth == branch.size();
    }

    private static String detail(JsonElement value) {
        if (value.isJsonObject()) return "> Объект · " + value.getAsJsonObject().entrySet().size();
        if (value.isJsonArray()) return "> Массив · " + value.getAsJsonArray().size();
        return isString(value) ? value.getAsString() : value.toString();
    }

    private static String itemName(JsonElement value) {
        if (value.isJsonObject()) {
            for (String key : new String[]{"name", "title", "item", "currency", "id"}) {
                JsonElement label = value.getAsJsonObject().get(key);
                if (label != null && isString(label) && !label.getAsString().isEmpty()) return " " + label.getAsString();
            }
        }
        return "";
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
            initial = literal(values.formatted(branch));
        } else {
            Row row = fields.stream().filter(field -> field.id.equals(name)).findFirst().orElseThrow(IllegalArgumentException::new);
            branch.add(name);
            JsonElement value = values.valueAt(branch);
            if (value.isJsonObject() || value.isJsonArray()) {
                rebuild();
                return;
            }
            branch.remove(branch.size() - 1);
            currentField = row;
            if (!nested()) {
                choices.addAll(file.choices.get(name));
            } else if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()) {
                choices.add(new JsonPrimitive(true));
                choices.add(new JsonPrimitive(false));
            }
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
