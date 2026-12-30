package ru.spark108.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.regex.Pattern;

public final class ConfigManager {
    private static final String ALLOWED_NICKNAMES = "allowedNicknames";
    private static final Pattern ARCHIVE = Pattern.compile("(?i)(\\.json)\\.bak(?:\\.[0-9]+)?$");
    private static final Map<Path, ConfigurationSection> SECTIONS = new LinkedHashMap<>();
    private static final Set<Path> PROTECTED = new HashSet<>();
    private static final List<Predicate<Path>> PROTECTION_RULES = new CopyOnWriteArrayList<>();
    private static Path configDirectory;
    private static volatile Set<String> allowedNicknames = Collections.emptySet();

    private ConfigManager() {
    }

    static synchronized void initialize(Path directory) {
        Path next = directory.toAbsolutePath().normalize();
        if (!next.equals(configDirectory)) {
            SECTIONS.clear();
            PROTECTED.clear();
            allowedNicknames = Collections.emptySet();
            configDirectory = next;
        }
    }

    static void registerProtectionConfig() {
        ConfigurationSection protection = new ConfigurationSection("core", "protected")
                .describe("Spark108-Core", "Доступ к защищённым конфигурациям через /cmgr.")
                .add(ALLOWED_NICKNAMES, new JsonArray(), "Разрешённые никнеймы",
                        "Игроки с правами /cmgr, которым доступны все защищённые файлы, включая этот.");
        protection.addChangeListener(ConfigManager::updateAllowedNicknames);
        register(protection, true);
        updateAllowedNicknames(protection);
    }

    private static void updateAllowedNicknames(ConfigurationSection protection) {
        synchronized (protection) {
            Set<String> names = new HashSet<>();
            for (JsonElement entry : protection.get(ALLOWED_NICKNAMES).getAsJsonArray()) {
                if (entry.isJsonPrimitive() && entry.getAsJsonPrimitive().isString()) {
                    String name = entry.getAsString().trim();
                    if (!name.isEmpty()) {
                        names.add(name.toLowerCase(Locale.ROOT));
                    }
                }
            }
            allowedNicknames = Collections.unmodifiableSet(names);
        }
    }

    /** Parses a single JSON5 object without resolving files or changing the configuration registry. */
    public static JsonObject parseJson5(String text) throws IOException {
        return new Json5Reader(text).readObject();
    }

    /** Loads the section from disk and creates its default file if needed. */
    public static void register(ConfigurationSection section) {
        register(section, false);
    }

    /** Protected files remain accessible to mods. Only listed players with /cmgr permission can edit them. */
    public static synchronized void register(ConfigurationSection section, boolean protectedConfig) {
        Objects.requireNonNull(section, "section");
        if (configDirectory == null) {
            throw new IllegalStateException("Register configurations during or after Forge preInit, after Spark108-Core.");
        }
        Path file = resolve(section.getModId(), section.getFileName(), section.getRoot());
        if (SECTIONS.containsKey(file)) {
            throw new IllegalStateException("Configuration already registered: " + section.address());
        }
        try {
            section.register(file, protectedConfig);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not register " + section.address() + " at " + file, failure);
        }
        SECTIONS.put(file, section);
        if (protectedConfig) {
            PROTECTED.add(file);
            PROTECTED.add(ConfigurationJson.legacyPath(file));
        }
    }

    /** Tests the registration flag for .json5, .json and archived .json.bak paths, relative to config/. */
    public static synchronized boolean isProtected(Path relativePath) {
        Path path = relativePath.normalize();
        if (path.getRoot() != null || path.toString().isEmpty() || path.startsWith("..")) {
            throw new IllegalArgumentException("Expected a file path relative to config/.");
        }
        if (configDirectory == null) return false;
        String name = path.getFileName().toString();
        path = path.resolveSibling(ARCHIVE.matcher(name).replaceFirst("$1"));
        return PROTECTED.contains(configDirectory.resolve(path));
    }

    /** Rules restrict /cmgr access for players without an exception. Paths are relative to config/. */
    public static void addProtectionRule(Predicate<Path> rule) {
        PROTECTION_RULES.add(Objects.requireNonNull(rule, "rule"));
    }

    /** Use only the server-side profile name of the command sender, or null for non-player sources. */
    static boolean protectedFromCommands(ConfigurationSection section, String nickname) {
        return (nickname == null || !allowedNicknames.contains(nickname.toLowerCase(Locale.ROOT)))
                && protectedFromCommands(section);
    }

    static boolean protectedFromCommands(ConfigurationSection section) {
        Path path = Paths.get(section.getRoot(), section.getModId(), section.getFileName() + ".json5");
        Path legacy = ConfigurationJson.legacyPath(path);
        if (isProtected(path)) {
            return true;
        }
        // Rules can read their own configuration. Never run them under a registry or section lock.
        for (Predicate<Path> rule : PROTECTION_RULES) {
            try {
                if (rule.test(path) || rule.test(legacy)) {
                    return true;
                }
            } catch (Exception failure) {
                return true;
            }
        }
        return false;
    }

    public static ConfigurationSection get(String modId) {
        return get(modId, ConfigurationSection.DEFAULT_FILE_NAME);
    }

    public static ConfigurationSection get(String modId, String fileName) {
        return get(modId, fileName, ConfigurationSection.DEFAULT_ROOT);
    }

    /** Returns the live registered section, or null if the address is unknown. */
    public static synchronized ConfigurationSection get(String modId, String fileName, String root) {
        ConfigurationSection.validatePathPart("mod id", modId);
        ConfigurationSection.validatePathPart("file name", fileName);
        ConfigurationSection.validatePathPart("root", root);
        return configDirectory == null ? null : SECTIONS.get(resolve(modId, fileName, root));
    }

    static synchronized Collection<ConfigurationSection> registeredSections() {
        return new ArrayList<>(SECTIONS.values());
    }

    static synchronized Set<String> list(String[] address) {
        Path parent = configDirectory;
        for (String part : address) {
            parent = parent.resolve(ConfigurationSection.validatePathPart("address component", part));
        }
        Set<String> names = new TreeSet<>();
        for (Map.Entry<Path, ConfigurationSection> entry : SECTIONS.entrySet()) {
            if (entry.getKey().startsWith(parent)) {
                names.add(address.length == 2 ? entry.getValue().getFileName()
                        : entry.getKey().getName(parent.getNameCount()).toString());
            }
        }
        return names;
    }

    private static Path resolve(String modId, String fileName, String root) {
        return configDirectory.resolve(root).resolve(modId).resolve(fileName + ".json5");
    }
}
