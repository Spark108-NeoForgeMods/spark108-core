package ru.spark108.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

public final class ConfigManager {
    private static final Map<Path, ConfigurationSection> SECTIONS = new LinkedHashMap<>();
    private static final Set<Path> PROTECTED = new HashSet<>();
    private static final List<Predicate<Path>> PROTECTION_RULES = new CopyOnWriteArrayList<>();
    private static Path configDirectory;

    private ConfigManager() {
    }

    static synchronized void initialize(Path directory) {
        Path next = directory.toAbsolutePath().normalize();
        if (!next.equals(configDirectory)) {
            SECTIONS.clear();
            PROTECTED.clear();
            configDirectory = next;
        }
    }

    /** Loads the section from disk and creates its default file if needed. */
    public static void register(ConfigurationSection section) {
        register(section, false);
    }

    /** Protected files remain accessible to mods but cannot be opened or changed via /cmgr. */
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
            section.register(file);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not register " + section.address() + " at " + file, failure);
        }
        SECTIONS.put(file, section);
        if (protectedConfig) {
            PROTECTED.add(file);
        }
    }

    /** Tests the registration flag only, without invoking rules. The path is relative to config/. */
    public static synchronized boolean isProtected(Path relativePath) {
        Path path = relativePath.normalize();
        if (path.getRoot() != null || path.toString().isEmpty() || path.startsWith("..")) {
            throw new IllegalArgumentException("Expected a file path relative to config/.");
        }
        return configDirectory != null && PROTECTED.contains(configDirectory.resolve(path));
    }

    /** A rule returning true denies /cmgr access. It receives the file path relative to config/. */
    public static void addProtectionRule(Predicate<Path> rule) {
        PROTECTION_RULES.add(Objects.requireNonNull(rule, "rule"));
    }

    static boolean protectedFromCommands(ConfigurationSection section) {
        Path path = Paths.get(section.getRoot(), section.getModId(), section.getFileName() + ".json");
        if (isProtected(path)) {
            return true;
        }
        // Rules can read their own configuration. Never run them under a registry or section lock.
        for (Predicate<Path> rule : PROTECTION_RULES) {
            try {
                if (rule.test(path)) {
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
        return configDirectory.resolve(root).resolve(modId).resolve(fileName + ".json");
    }
}
