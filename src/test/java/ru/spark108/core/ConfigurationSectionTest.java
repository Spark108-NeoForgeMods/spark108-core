package ru.spark108.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ConfigurationSectionTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private static void write(Path file, String text) throws IOException {
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void sharedFilePreservesCommentsAndValuesForGson() throws IOException {
        Path path = temp.getRoot().toPath().resolve("shared.json5");
        write(path, "{ // настройки\n n: 0x80, offers: [1,2,], extra: true, }");
        ConfigurationSection config = new ConfigurationSection("shared").gsonCompatible()
                .add("n", 1).add("offers", Collections.emptyList());
        config.register(path);
        JsonParser parser = new JsonParser();
        JsonObject document = parser.parse(read(path)).getAsJsonObject();
        assertTrue(read(path).contains("// настройки"));
        assertEquals(128, document.get("n").getAsInt());
        assertEquals(2, document.getAsJsonArray("offers").size());
        assertTrue(document.get("extra").getAsBoolean());
        write(path, "{n:3, offers:[4,]}");
        config.reload();
        assertEquals(1, parser.parse(read(path)).getAsJsonObject().getAsJsonArray("offers").size());
        assertEquals(Integer.valueOf(3), config.get("n", Integer.class));
        String original = "{ \"n\": 4, \"offers\": [10] }";
        write(path, original);
        config.reload();
        assertEquals(original, read(path));
        assertThrows(IllegalStateException.class, config::gsonCompatible);
    }

    @Test
    public void sharedFileRejectsLossyGsonNumbersWithoutOverwritingIt() throws IOException {
        Path file = temp.getRoot().toPath().resolve("shared.json5");
        ConfigurationSection section = new ConfigurationSection("shared").gsonCompatible().add("offers", new JsonArray());
        section.register(file);
        String original = read(file);
        assertThrows(IOException.class, () -> section.set("offers", "[NaN, Infinity]"));
        assertEquals(original, read(file));
        String invalid = "{offers:[-Infinity]}";
        write(file, invalid);
        assertThrows(IOException.class, section::reload);
        assertEquals(invalid, read(file));
        assertEquals(0, section.get("offers").getAsJsonArray().size());
        assertEquals(0L, section.revision());
    }

    private static final class Entry {
        UUID id;
        String name;
        boolean rewarded;
    }

    private static void assertSingleEntry(Entry expected, List<Entry> entries) {
        assertEquals(1, entries.size());
        Entry actual = entries.get(0);
        assertEquals(expected.id, actual.id);
        assertEquals(expected.name, actual.name);
        assertEquals(expected.rewarded, actual.rewarded);
    }

    @Test
    public void modCanPersistAProtectedListAndKeepComments() throws IOException {
        Path root = temp.getRoot().toPath();
        ConfigManager.initialize(root);
        Path relative = Paths.get("spark108", "welcome", "first_players.json5");
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        write(file, "{\n // Порядок входа\n players: [], keep: 42,\n}");
        ConfigurationSection section = new ConfigurationSection("welcome", "first_players")
                .add("players", Collections.emptyList());
        ConfigManager.register(section, true);
        Entry entry = new Entry();
        entry.id = UUID.randomUUID();
        entry.name = "Player";
        entry.rewarded = false;
        List<Entry> entries = new ArrayList<>(Collections.singletonList(entry));
        AtomicInteger notifications = new AtomicInteger();
        long revision = section.revision();
        section.addChangeListener(saved -> {
            assertFalse(Thread.holdsLock(saved));
            assertEquals(revision + 1, saved.revision());
            assertEquals("Player", saved.get("players").getAsJsonArray().get(0).getAsJsonObject().get("name").getAsString());
            notifications.incrementAndGet();
        });

        section.setValue("players", entries);
        entries.clear();
        assertTrue(ConfigManager.isProtected(relative));
        assertEquals(1, notifications.get());
        assertTrue(read(file).contains("// Порядок входа"));
        assertEquals(42, ConfigurationJson.read(file).get("keep").getAsInt());
        assertThrows(IllegalArgumentException.class, () -> section.edit(revision, "players", new JsonArray()));
        ConfigurationSection reloaded = new ConfigurationSection("welcome", "first_players")
                .add("players", Collections.emptyList());
        reloaded.register(file, true);
        Type type = new TypeToken<List<Entry>>() {}.getType();
        assertSingleEntry(entry, section.get("players", type));
        assertSingleEntry(entry, reloaded.get("players", type));
    }

    @Test
    public void takesDetachedJsonAndLiteralStrings() throws IOException {
        ConfigurationSection section = new ConfigurationSection("example").add("obj", new JsonObject()).add("text", "");
        section.register(temp.getRoot().toPath().resolve("example.json5"));
        JsonObject obj = new JsonObject();
        obj.addProperty("count", 3);
        section.setValue("obj", obj);
        obj.addProperty("count", 100);
        section.setValue("text", "'Привет'");
        section.reload();
        assertEquals(3, section.get("obj").getAsJsonObject().get("count").getAsInt());
        assertEquals("'Привет'", section.get("text", String.class));
    }

    @Test
    public void failedValueWritesLeaveStateAndListenersUntouched() throws IOException {
        ConfigurationSection section = new ConfigurationSection("example").add("n", 12);
        AtomicInteger notifications = new AtomicInteger();
        section.addChangeListener(ignored -> notifications.incrementAndGet());
        assertThrows(IllegalStateException.class, () -> section.setValue("n", 13));
        Path file = temp.getRoot().toPath().resolve("example.json5");
        section.register(file);
        long revision = section.revision();
        String original = read(file);
        assertThrows(IllegalArgumentException.class, () -> section.setValue("unknown", 13));
        assertThrows(IllegalArgumentException.class, () -> section.setValue("n", "13"));
        assertThrows(IllegalArgumentException.class, () -> section.setValue("n", 13.5));
        assertThrows(IllegalArgumentException.class, () -> section.setValue("n", null));
        assertEquals(original, read(file));
        Files.move(file, file.resolveSibling("backup.json5"));
        Files.createDirectory(file);
        assertThrows(IOException.class, () -> section.setValue("n", 13));
        assertEquals(revision, section.revision());
        assertEquals(Integer.valueOf(12), section.get("n", Integer.class));
        assertEquals(0, notifications.get());
    }

    @Test
    public void persistsValuesAndRetainsLastValidState() throws IOException {
        ConfigurationSection section = new ConfigurationSection("example").add("text", "Привет").add("limits.n", 12);
        AtomicInteger notifications = new AtomicInteger();
        section.addChangeListener(ignored -> notifications.incrementAndGet());
        Path file = temp.getRoot().toPath().resolve("example/config.json5");
        section.register(file);
        assertTrue(Files.isRegularFile(file));
        assertEquals(0, notifications.get());
        section.set("text", "Добро пожаловать §a");
        section.set("limits.n", "42");
        section.reload();
        assertEquals("Добро пожаловать §a", section.get("text", String.class));
        assertThrows(IllegalArgumentException.class, () -> section.set("limits.n", "3.5"));
        assertThrows(IllegalArgumentException.class, () -> section.set("limits.n", "0, 1"));
        write(file, "{");
        assertThrows(IOException.class, section::reload);
        assertEquals(Integer.valueOf(42), section.get("limits.n", Integer.class));
        assertEquals(3, notifications.get());
        section.reset("limits.n");
        assertEquals(Integer.valueOf(12), section.get("limits.n", Integer.class));
        assertEquals(4, notifications.get());
    }

    @Test
    public void preservesUnknownFieldsAndRejectsUnsafePaths() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> new ConfigurationSection("../example"));
        ConfigurationSection section = new ConfigurationSection("example").add("preview", true);
        Path file = temp.getRoot().toPath().resolve("example.json5");
        write(file, "{\"keep\":123}");
        section.register(file);
        assertTrue(section.get("preview", Boolean.class));
        section.set("preview", "false");
        assertEquals(123, ConfigurationJson.read(file).get("keep").getAsInt());
        assertFalse(section.get("preview", Boolean.class));
    }
}
