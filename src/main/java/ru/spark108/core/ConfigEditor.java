package ru.spark108.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static ru.spark108.core.ConfigurationJson.GSON;

/** The catalog contains only section metadata. Fetch values and field labels one file at a time. */
public final class ConfigEditor {
    public static final String PROTECTED = "Защищено";
    private static final int MAX_REQUEST = 30 * 1024;
    private static final int MAX_RESPONSE = 512 * 1024;

    private ConfigEditor() {
    }

    private static final class Request {
        String address;
        long revision = -1;
        JsonElement key;
        String json;
        boolean replaceComments;
        String query;
        String modId;

        List<String> path() {
            if (key == null || key.isJsonNull()) return Collections.emptyList();
            if (!key.isJsonArray()) return Collections.singletonList(segment(key));
            int size = key.getAsJsonArray().size();
            if (size < 2 || size > 64) throw new IllegalArgumentException("Некорректная глубина пути.");
            List<String> path = new ArrayList<>(size);
            for (JsonElement part : key.getAsJsonArray()) path.add(segment(part));
            return path;
        }

        private static String segment(JsonElement key) {
            if (!key.isJsonPrimitive() || !key.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Некорректный ключ настройки.");
            }
            return key.getAsString();
        }
    }

    public static final class Response {
        public Map<String, String> files;
        public Set<String> protectedFiles;
        public Map<String, ConfigurationSection.Display> labels;
        public String address;
        public long revision;
        public String document;
        public Map<String, Collection<JsonPrimitive>> choices;
        public String error;
        public boolean accessDenied;
        public boolean searchable;
        public String query;
        public String modId;
        public Set<String> matches;

        public JsonObject values() {
            return parsed().root;
        }

        public Document parsed() {
            try {
                return new Document(document);
            } catch (IOException invalid) {
                throw new IllegalArgumentException("Invalid JSON5 from server.", invalid);
            }
        }
    }

    /** Parse the server snapshot once, retaining comments alongside the tree used for navigation. */
    public static final class Document {
        private final JsonObject root;
        private final Json5Comments comments;

        private Document(String text) throws IOException {
            Json5Reader reader = new Json5Reader(text);
            root = reader.readObject();
            comments = reader.comments;
        }

        public JsonElement valueAt(List<String> path) {
            JsonElement value = root;
            for (String part : path) value = ConfigPath.child(value, part);
            return value;
        }

        public String formatted(List<String> path) {
            return comments.renderBranch(valueAt(path), ConfigPath.pointer(path));
        }

        public boolean matches(List<String> path, String query) {
            return ConfigSearch.matches(valueAt(path), ConfigPath.pointer(path), comments, query);
        }
    }

    public static String request(String address, long revision, String key, String json) {
        return requestAt(address, revision, key == null ? Collections.emptyList() : Collections.singletonList(key), json);
    }

    public static String requestAt(String address, long revision, List<String> path, String json) {
        return requestAt(address, revision, path, json, false);
    }

    public static String requestBranch(String address, long revision, List<String> path, String json) {
        return requestAt(address, revision, path, json, true);
    }

    private static String requestAt(String address, long revision, List<String> path, String json, boolean replaceComments) {
        Request request = new Request();
        request.replaceComments = replaceComments;
        request.address = address;
        request.revision = revision;
        // Keep the original wire format for a whole file or a top-level field.
        if (path.size() == 1) request.key = new JsonPrimitive(path.get(0));
        else if (!path.isEmpty()) request.key = GSON.toJsonTree(path);
        request.json = json;
        return encodeRequest(request);
    }

    public static String search(String query, String modId) {
        Request request = new Request();
        request.query = query.trim().toLowerCase(Locale.ROOT);
        request.modId = modId;
        return encodeRequest(request);
    }

    private static String encodeRequest(Request request) {
        String text = GSON.toJson(request);
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_REQUEST) {
            throw new IllegalArgumentException("Слишком большой запрос. Измените отдельное поле.");
        }
        return text;
    }

    public static Response decode(String text) {
        return GSON.fromJson(text, Response.class);
    }

    static String catalog(Function<String, String> modName) {
        return catalog(modName, null);
    }

    static String catalog(Function<String, String> modName, String nickname) {
        Response result = new Response();
        result.files = new LinkedHashMap<>();
        result.searchable = true;
        result.protectedFiles = new LinkedHashSet<>();
        result.labels = new LinkedHashMap<>();
        for (ConfigurationSection section : ConfigManager.registeredSections()) {
            result.files.put(section.address(), modName.apply(section.getModId()));
            if (section.display() != null) {
                result.labels.put(section.address(), section.display());
            }
            if (ConfigManager.protectedFromCommands(section, nickname)) {
                result.protectedFiles.add(section.address());
            }
        }
        return encode(result);
    }

    static String handle(boolean allowed, String message) {
        return handle(allowed, message, null);
    }

    static String handle(boolean allowed, String message, String nickname) {
        if (!allowed) {
            Response denied = new Response();
            denied.accessDenied = true;
            denied.error = "Нет прав на управление настройками.";
            return encode(denied);
        }
        if (message.getBytes(StandardCharsets.UTF_8).length > MAX_REQUEST) {
            return error("Слишком большой запрос.");
        }
        Request request;
        ConfigurationSection section;
        try {
            // Bound nesting before Gson binds a variable-length path, including on legacy Gson.
            request = GSON.fromJson(new Json5Reader(message).readObject(), Request.class);
            if (request.query != null) {
                return search(request, nickname);
            }
            if (request.address == null) {
                return error("Не указан файл настроек.");
            }
            String[] path = request.address.split("\\.", -1);
            section = path.length == 3 ? ConfigManager.get(path[1], path[2], path[0]) : null;
        } catch (IOException | RuntimeException invalid) {
            return error("Некорректный запрос.");
        }
        if (section == null) {
            return error("Файл не зарегистрирован.");
        }
        if (ConfigManager.protectedFromCommands(section, nickname)) {
            return denied(section);
        }
        if (request.json != null) {
            Json5Reader input = new Json5Reader(request.json);
            JsonElement value;
            List<String> path;
            try {
                path = request.path();
                value = input.read(path.size());
            } catch (IOException | RuntimeException invalid) {
                return error("Ошибка JSON5. " + invalid.getMessage());
            }
            try {
                section.editAt(request.revision, path, value, input.comments, request.replaceComments);
            } catch (IllegalArgumentException invalid) {
                return error(invalid.getMessage());
            } catch (IOException failure) {
                return error("Сервер не смог записать файл.");
            }
            if (ConfigManager.protectedFromCommands(section, nickname)) {
                return denied(section);
            }
        }

        Response result = new Response();
        result.address = section.address();
        synchronized (section) {
            result.revision = section.revision();
            result.document = section.document();
        }
        result.choices = new LinkedHashMap<>();
        result.labels = section.fieldDisplays();
        for (String key : section.getKeys()) {
            result.choices.put(key, section.valueChoices(key));
        }
        return encode(result);
    }

    /** Search only readable server sections. Never send other files' values to populate the filter. */
    private static String search(Request request, String nickname) {
        Response result = new Response();
        result.query = request.query.trim().toLowerCase(Locale.ROOT);
        result.modId = request.modId == null ? "" : request.modId;
        if (result.query.isEmpty() || result.query.length() > 256) {
            result.error = "Некорректная строка поиска.";
        } else {
            result.matches = new LinkedHashSet<>();
            result.protectedFiles = new LinkedHashSet<>();
            for (ConfigurationSection section : ConfigManager.registeredSections()) {
                if (!result.modId.isEmpty() && !result.modId.equals(section.getModId())) continue;
                if (ConfigManager.protectedFromCommands(section, nickname)) {
                    result.protectedFiles.add(section.address());
                } else if (section.matches(result.query)) {
                    result.matches.add(section.address());
                }
            }
        }
        return encode(result);
    }

    private static String denied(ConfigurationSection section) {
        Response result = new Response();
        result.address = section.address();
        result.protectedFiles = Collections.singleton(section.address());
        result.error = PROTECTED;
        return encode(result);
    }

    private static String encode(Response result) {
        String text = GSON.toJson(result);
        return text.getBytes(StandardCharsets.UTF_8).length <= MAX_RESPONSE
                ? text : error("Слишком много данных для редактора.");
    }

    private static String error(String message) {
        Response result = new Response();
        result.error = message;
        return GSON.toJson(result);
    }
}
