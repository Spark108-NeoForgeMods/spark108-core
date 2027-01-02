package ru.spark108.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static ru.spark108.core.ConfigurationJson.GSON;

public final class ConfigurationSection {
    public static final String DEFAULT_FILE_NAME = "config";
    public static final String DEFAULT_ROOT = "spark108";
    private static final Pattern PATH_PART = Pattern.compile("[a-zA-Z0-9_-]+");
    private static final Pattern WINDOWS_DEVICE_NAME = Pattern.compile("(?i)CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]");
    private static final Logger LOGGER = LogManager.getLogger(Spark108Core.MOD_ID);
    private static final List<JsonPrimitive> BOOLEAN_CHOICES = Collections.unmodifiableList(
            Arrays.asList(new JsonPrimitive(true), new JsonPrimitive(false)));

    private final String modId;
    private final String fileName;
    private final String root;
    private final Map<String, Field> fields = new LinkedHashMap<>();
    private Display display;
    private final Map<String, Display> fieldDisplays = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<Consumer<ConfigurationSection>> listeners = new CopyOnWriteArrayList<>();
    private Path file;
    private JsonObject values;
    private Json5Comments comments = new Json5Comments();
    private long revision;
    private boolean gsonCompatible;

    public ConfigurationSection(String modId) {
        this(modId, DEFAULT_FILE_NAME);
    }

    public ConfigurationSection(String modId, String fileName) {
        this(modId, fileName, DEFAULT_ROOT);
    }

    public ConfigurationSection(String modId, String fileName, String root) {
        this.modId = validatePathPart("mod id", modId);
        this.fileName = validatePathPart("file name", fileName);
        this.root = validatePathPart("root", root);
    }

    public String getModId() {
        return modId;
    }

    public String getFileName() {
        return fileName;
    }

    public String getRoot() {
        return root;
    }

    /** Optional GUI labels. Also written as JSON5 comments without changing addresses or field keys. */
    public static final class Display {
        private final String title;
        private final String description;

        public Display(String title, String description) {
            this.title = title == null ? "" : title.trim();
            this.description = description == null ? "" : description.trim();
        }

        public String title() {
            return title;
        }

        public String description() {
            return description;
        }
    }

    public synchronized ConfigurationSection describe(String title, String description) {
        if (file != null) {
            throw new IllegalStateException("Configuration labels are fixed after registration.");
        }
        display = new Display(title, description);
        return this;
    }

    /** For files shared with a second, lenient Gson reader. Preserve compatible documents as written. */
    public synchronized ConfigurationSection gsonCompatible() {
        if (file != null) {
            throw new IllegalStateException("Select the file format before registration.");
        }
        gsonCompatible = true;
        return this;
    }

    synchronized Display display() {
        return display;
    }

    synchronized Map<String, Display> fieldDisplays() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(fieldDisplays));
    }

    /** Declares a field and its default value before registration. */
    public ConfigurationSection add(String key, Object defaultValue) {
        return add(key, defaultValue, null, null);
    }

    public synchronized ConfigurationSection add(String key, Object defaultValue, String title, String description) {
        if (file != null) {
            throw new IllegalStateException("Configuration fields are fixed after registration.");
        }
        if (key == null || key.isEmpty() || key.codePoints().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("A configuration key must be nonempty and contain no whitespace.");
        }
        if (fields.containsKey(key)) {
            throw new IllegalArgumentException("Configuration field already declared: " + key);
        }
        fields.put(key, new Field(defaultValue));
        if (title != null || description != null) {
            fieldDisplays.put(key, new Display(title, description));
        }
        return this;
    }

    public synchronized Set<String> getKeys() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(fields.keySet()));
    }

    /** Returns a detached JSON value for a declared field. */
    public JsonElement get(String key) {
        return get(key, JsonElement.class);
    }

    public synchronized <T> T get(String key, Class<T> type) {
        return GSON.fromJson(jsonValue(key), type);
    }

    /** Reads a field as a generic type, for example a Gson TypeToken's type. */
    public synchronized <T> T get(String key, Type type) {
        return GSON.fromJson(jsonValue(key), type);
    }

    /**
     * Saves a detached snapshot of one declared field. Java strings are literal values.
     * Listeners run after a successful write, outside the section lock.
     */
    public void setValue(String key, Object value) throws IOException {
        synchronized (this) {
            if (file == null) {
                throw new IllegalStateException("Register the configuration before saving values.");
            }
            Field field = requireField(key);
            JsonElement snapshot = value instanceof JsonElement ? copy((JsonElement) value) : GSON.toJsonTree(value);
            field.validate(key, snapshot);
            saveValue(key, snapshot, comments);
        }
        notifyListeners();
    }

    /** Runs after a successful set, reset or reload. Registering a section does not call listeners. */
    public void addChangeListener(Consumer<ConfigurationSection> listener) {
        listeners.addIfAbsent(Objects.requireNonNull(listener, "listener"));
    }

    public void removeChangeListener(Consumer<ConfigurationSection> listener) {
        listeners.remove(listener);
    }

    static String validatePathPart(String label, String value) {
        if (value == null || !PATH_PART.matcher(value).matches() || WINDOWS_DEVICE_NAME.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid " + label + ". Use letters A-Z, digits, underscores or hyphens.");
        }
        return value;
    }

    String address() {
        return root + "." + modId + "." + fileName;
    }

    synchronized Collection<JsonPrimitive> valueChoices(String key) {
        Field field = fields.get(key);
        return field == null ? Collections.emptyList() : field.valueChoices();
    }

    synchronized String defaultValue(String key) {
        return GSON.toJson(requireField(key).defaultValue);
    }

    synchronized void register(Path path) throws IOException {
        register(path, false);
    }

    synchronized void register(Path path, boolean protectedConfig) throws IOException {
        boolean create = Files.notExists(path, LinkOption.NOFOLLOW_LINKS);
        Path legacy = create && path.getFileName().toString().endsWith(".json5")
                ? ConfigurationJson.legacyPath(path) : null;
        boolean migrate = legacy != null && !Files.notExists(legacy, LinkOption.NOFOLLOW_LINKS);
        Json5Reader reader = migrate ? ConfigurationJson.open(legacy)
                : create ? new Json5Reader("{}") : ConfigurationJson.open(path);
        JsonObject loaded = validated(reader);
        if (create || gsonCompatible && !reader.matchesGson(loaded)) {
            ConfigurationJson.write(path, renderForWrite(loaded, reader.comments), create);
            if (migrate && protectedConfig) {
                ConfigurationJson.archive(legacy);
            }
        }
        values = loaded;
        comments = reader.comments;
        file = path;
    }

    void reload() throws IOException {
        synchronized (this) {
            // A reload must not import a stale backup or recreate a missing access policy.
            Json5Reader reader = ConfigurationJson.open(file);
            JsonObject loaded = validated(reader);
            if (gsonCompatible && !reader.matchesGson(loaded)) {
                ConfigurationJson.write(file, renderForWrite(loaded, reader.comments), false);
            }
            values = loaded;
            comments = reader.comments;
            revision++;
        }
        notifyListeners();
    }

    synchronized long revision() {
        return revision;
    }

    synchronized String document() {
        return comments.render(values, display, fieldDisplays);
    }

    synchronized boolean matches(String query) {
        if (matches(display, query)) return true;
        for (Display field : fieldDisplays.values()) {
            if (matches(field, query)) return true;
        }
        return ConfigSearch.matches(values, "", comments, query);
    }

    private static boolean matches(Display label, String query) {
        return label != null && (label.title().toLowerCase(Locale.ROOT).contains(query)
                || label.description().toLowerCase(Locale.ROOT).contains(query));
    }

    /** A null key edits the document. Never partially apply a multi-field edit. */
    void edit(long expectedRevision, String key, JsonElement value) throws IOException {
        editAt(expectedRevision, key == null ? Collections.emptyList() : Collections.singletonList(key), value, null, false);
    }

    void editAt(long expectedRevision, List<String> path, JsonElement value, Json5Comments input,
                boolean replaceComments) throws IOException {
        synchronized (this) {
            if (revision != expectedRevision) {
                throw new IllegalArgumentException("Настройки изменились. Откройте файл заново.");
            }
            if (!path.isEmpty()) {
                String key = path.get(0);
                requireField(key);
                JsonElement field = path.size() == 1 ? value : ConfigPath.replace(values.get(key), path, 1, value);
                validateEdit(key, field);
                saveValue(key, field, comments.edited(ConfigPath.pointer(path), input, replaceComments));
            } else {
                if (!value.isJsonObject()) {
                    throw new IllegalArgumentException("Нужен объект JSON5.");
                }
                JsonObject updated = value.getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : values.entrySet()) {
                    String name = entry.getKey();
                    if (!updated.has(name)) {
                        throw new IllegalArgumentException("Отсутствует поле " + name);
                    }
                    if (fields.containsKey(name)) {
                        validateEdit(name, updated.get(name));
                    } else if (!GSON.toJson(entry.getValue()).equals(GSON.toJson(updated.get(name)))) {
                        throw new IllegalArgumentException("Поле не зарегистрировано: " + name);
                    }
                }
                if (values.entrySet().size() != updated.entrySet().size()) {
                    throw new IllegalArgumentException("Добавлять поля нельзя.");
                }
                save(updated, input == null ? comments : input);
            }
        }
        notifyListeners();
    }

    private void validateEdit(String key, JsonElement value) {
        try {
            requireField(key).validate(key, value);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Проверьте значение и тип поля «" + key + "».", failure);
        }
    }

    void set(String key, String input) throws IOException {
        synchronized (this) {
            Field field = requireField(key);
            Json5Reader reader = new Json5Reader(input);
            JsonElement value;
            try {
                value = field.isString() && !input.startsWith("\"") && !input.startsWith("'")
                        ? new JsonPrimitive(input) : reader.readField();
            } catch (IOException failure) {
                throw new IllegalArgumentException("Invalid JSON5 for " + key + ".", failure);
            }
            field.validate(key, value);
            saveValue(key, value, comments.edited(Json5Comments.segment(key), reader.comments, false));
        }
        notifyListeners();
    }

    void reset(String key) throws IOException {
        synchronized (this) {
            saveValue(key, requireField(key).defaultValue, comments);
        }
        notifyListeners();
    }

    private void saveValue(String key, JsonElement value, Json5Comments next) throws IOException {
        JsonObject updated = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : values.entrySet()) {
            updated.add(entry.getKey(), entry.getValue());
        }
        updated.add(key, value);
        save(updated, next);
    }

    private String renderForWrite(JsonObject updated, Json5Comments next) throws IOException {
        String document = next.render(updated, display, fieldDisplays);
        // Even canonical JSON5 may change type in Gson, e.g. NaN and Infinity become strings.
        if (gsonCompatible && !new Json5Reader(document).matchesGson(updated)) {
            throw new IOException("Gson cannot read this configuration without changing its values.");
        }
        return document;
    }

    private void save(JsonObject updated, Json5Comments next) throws IOException {
        String document = renderForWrite(updated, next);
        // Keep only comments belonging to surviving keys and array elements, as on reload.
        Json5Reader written = new Json5Reader(document);
        written.readObject();
        ConfigurationJson.write(file, document, false);
        comments = written.comments;
        values = updated;
        revision++;
    }

    private JsonObject validated(Json5Reader reader) throws IOException {
        JsonObject loaded = reader.readObject();
        for (Map.Entry<String, Field> entry : fields.entrySet()) {
            String key = entry.getKey();
            Field field = entry.getValue();
            if (loaded.has(key)) {
                try {
                    field.validate(key, loaded.get(key));
                } catch (IllegalArgumentException invalid) {
                    throw new IOException(invalid.getMessage(), invalid);
                }
            } else {
                loaded.add(key, field.defaultValue);
            }
        }
        return loaded;
    }

    private Field requireField(String key) {
        Field field = fields.get(key);
        if (field == null) {
            throw new IllegalArgumentException("Unknown configuration key: " + key);
        }
        return field;
    }

    private JsonElement jsonValue(String key) {
        Field field = requireField(key);
        return copy(values == null ? field.defaultValue : values.get(key));
    }

    // Gson 2.2.4 lacks public deepCopy(). A string round trip changes non-finite numbers into strings.
    private static JsonElement copy(JsonElement value) {
        if (value.isJsonObject()) {
            JsonObject result = new JsonObject();
            for (Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
                result.add(entry.getKey(), copy(entry.getValue()));
            }
            return result;
        }
        if (value.isJsonArray()) {
            JsonArray result = new JsonArray();
            for (JsonElement element : value.getAsJsonArray()) result.add(copy(element));
            return result;
        }
        return value;
    }

    private void notifyListeners() {
        for (Consumer<ConfigurationSection> listener : listeners) {
            try {
                listener.accept(this);
            } catch (RuntimeException failure) {
                LOGGER.error("Configuration listener failed for " + address(), failure);
            }
        }
    }

    private static final class Field {
        private final JsonElement defaultValue;
        private final Class<?> javaType;
        private final Set<JsonPrimitive> enumChoices;

        private Field(Object value) {
            defaultValue = value instanceof JsonElement
                    ? copy((JsonElement) value) : GSON.toJsonTree(value);
            if (value instanceof Enum<?>) {
                javaType = ((Enum<?>) value).getDeclaringClass();
                Set<JsonPrimitive> names = new LinkedHashSet<>();
                for (Object constant : javaType.getEnumConstants()) {
                    names.add(GSON.toJsonTree(constant, javaType).getAsJsonPrimitive());
                }
                enumChoices = Collections.unmodifiableSet(names);
            } else {
                // Collection implementations from callers need not be constructible by Gson.
                javaType = value == null || value instanceof JsonElement || value instanceof Collection
                        || value instanceof Map ? null : value.getClass();
                enumChoices = Collections.emptySet();
            }
        }

        private boolean isString() {
            return defaultValue.isJsonPrimitive() && defaultValue.getAsJsonPrimitive().isString();
        }

        private Collection<JsonPrimitive> valueChoices() {
            if (defaultValue.isJsonPrimitive() && defaultValue.getAsJsonPrimitive().isBoolean()) {
                return BOOLEAN_CHOICES;
            }
            return enumChoices;
        }

        private void validate(String key, JsonElement value) {
            if (defaultValue.isJsonNull()) {
                return;
            }
            if (!ConfigPath.sameType(defaultValue, value)) {
                throw new IllegalArgumentException("Unexpected JSON type for " + key + ".");
            }
            if (javaType != null) {
                try {
                    validateNumber(value);
                    Object parsed = GSON.fromJson(value, javaType);
                    if (javaType.isEnum() && parsed == null) {
                        throw new IllegalArgumentException("Unknown enum value.");
                    }
                } catch (RuntimeException invalid) {
                    throw new IllegalArgumentException("Invalid " + javaType.getSimpleName() + " value for " + key + ".", invalid);
                }
            }
        }

        private void validateNumber(JsonElement value) {
            if (javaType == Byte.class) {
                value.getAsBigDecimal().byteValueExact();
            } else if (javaType == Short.class) {
                value.getAsBigDecimal().shortValueExact();
            } else if (javaType == Integer.class) {
                value.getAsBigDecimal().intValueExact();
            } else if (javaType == Long.class) {
                value.getAsBigDecimal().longValueExact();
            } else if ((javaType == Float.class && !Float.isFinite(value.getAsFloat()))
                    || (javaType == Double.class && !Double.isFinite(value.getAsDouble()))) {
                throw new NumberFormatException("Expected a finite number.");
            }
        }
    }
}
