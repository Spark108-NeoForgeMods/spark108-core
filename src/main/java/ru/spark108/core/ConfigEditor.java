package ru.spark108.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
        String key;
        String json;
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

        public JsonObject values() {
            try {
                return ConfigManager.parseJson5(document);
            } catch (IOException invalid) {
                throw new IllegalArgumentException("Invalid JSON5 from server.", invalid);
            }
        }
    }

    public static String request(String address, long revision, String key, String json) {
        Request request = new Request();
        request.address = address;
        request.revision = revision;
        request.key = key;
        request.json = json;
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
            return error("Нет прав на управление настройками.");
        }
        if (message.getBytes(StandardCharsets.UTF_8).length > MAX_REQUEST) {
            return error("Слишком большой запрос.");
        }
        Request request;
        ConfigurationSection section;
        try {
            request = GSON.fromJson(message, Request.class);
            if (request == null || request.address == null) {
                return error("Не указан файл настроек.");
            }
            String[] path = request.address.split("\\.", -1);
            section = path.length == 3 ? ConfigManager.get(path[1], path[2], path[0]) : null;
        } catch (RuntimeException invalid) {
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
            try {
                value = request.key == null ? input.read() : input.readField();
            } catch (IOException | RuntimeException invalid) {
                return error("Ошибка JSON5. " + invalid.getMessage());
            }
            try {
                section.edit(request.revision, request.key, value, input.comments);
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
