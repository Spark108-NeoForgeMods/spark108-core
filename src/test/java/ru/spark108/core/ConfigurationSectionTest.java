package ru.spark108.core;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigurationSectionTest {
    @Test
    void sharedFilePreservesCommentsAndValuesForGson(@TempDir Path temp) throws IOException {
        Path path = temp.resolve("shared.json5");
        Files.writeString(path, "{ // настройки\n n: 0x80, offers: [1,2,], extra: true, }");
        var config = new ConfigurationSection("shared").gsonCompatible().add("n", 1).add("offers", List.of());
        config.register(path);
        JsonObject document = com.google.gson.JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        assertTrue(Files.readString(path).contains("// настройки"));
        assertEquals(128, document.get("n").getAsInt());
        assertEquals(2, document.getAsJsonArray("offers").size());
        assertTrue(document.get("extra").getAsBoolean());
        Files.writeString(path, "{n:3, offers:[4,]}");
        config.reload();
        assertEquals(1, com.google.gson.JsonParser.parseString(Files.readString(path))
                .getAsJsonObject().getAsJsonArray("offers").size());
        assertEquals(3, config.get("n", Integer.class));
        String original = "{ \"n\": 4, \"offers\": [10] }";
        Files.writeString(path, original);
        config.reload();
        assertEquals(original, Files.readString(path));
        assertThrows(IllegalStateException.class, config::gsonCompatible);
    }

    @Test
    void sharedFileRejectsLossyGsonNumbersWithoutOverwritingIt(@TempDir Path temp) throws IOException {
        Path file = temp.resolve("shared.json5");
        ConfigurationSection section = new ConfigurationSection("shared").gsonCompatible().add("offers", new JsonArray());
        section.register(file);
        String original = Files.readString(file);
        assertThrows(IOException.class, () -> section.set("offers", "[NaN, Infinity]"));
        assertEquals(original, Files.readString(file));
        String invalid = "{offers:[-Infinity]}";
        Files.writeString(file, invalid);
        assertThrows(IOException.class, section::reload);
        assertEquals(invalid, Files.readString(file));
        assertEquals(0, section.get("offers").getAsJsonArray().size());
        assertEquals(0L, section.revision());
    }

    private record Entry(UUID id, String name, boolean rewarded) {}

    @Test
    void modCanPersistAProtectedListAndKeepComments(@TempDir Path temp) throws IOException {
        ConfigManager.initialize(temp);
        Path relative = Path.of("spark108", "welcome", "first_players.json5");
        Path file = temp.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\n // Порядок входа\n players: [], keep: 42,\n}");
        var section = new ConfigurationSection("welcome", "first_players").add("players", List.of());
        ConfigManager.register(section, true);
        var entry = new Entry(UUID.randomUUID(), "Player", false);
        var entries = new ArrayList<>(List.of(entry));
        var notifications = new AtomicInteger();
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
        assertTrue(Files.readString(file).contains("// Порядок входа"));
        assertEquals(42, ConfigurationJson.read(file).get("keep").getAsInt());
        assertThrows(IllegalArgumentException.class, () -> section.edit(revision, "players", new JsonArray()));
        var reloaded = new ConfigurationSection("welcome", "first_players").add("players", List.of());
        reloaded.register(file, true);
        var type = new TypeToken<List<Entry>>() {}.getType();
        assertEquals(List.of(entry), section.<List<Entry>>get("players", type));
        assertEquals(List.of(entry), reloaded.<List<Entry>>get("players", type));
    }

    @Test
    void takesDetachedJsonAndLiteralStrings(@TempDir Path temp) throws IOException {
        var section = new ConfigurationSection("example").add("obj", new JsonObject()).add("text", "");
        section.register(temp.resolve("example.json5"));
        var obj = new JsonObject();
        obj.addProperty("count", 3);
        section.setValue("obj", obj);
        obj.addProperty("count", 100);
        section.setValue("text", "'Привет'");
        section.reload();
        assertEquals(3, section.get("obj").getAsJsonObject().get("count").getAsInt());
        assertEquals("'Привет'", section.get("text", String.class));
    }

    @Test
    void failedValueWritesLeaveStateAndListenersUntouched(@TempDir Path temp) throws IOException {
        var section = new ConfigurationSection("example").add("n", 12);
        var notifications = new AtomicInteger();
        section.addChangeListener(ignored -> notifications.incrementAndGet());
        assertThrows(IllegalStateException.class, () -> section.setValue("n", 13));
        Path file = temp.resolve("example.json5");
        section.register(file);
        long revision = section.revision();
        String original = Files.readString(file);
        assertThrows(IllegalArgumentException.class, () -> section.setValue("unknown", 13));
        assertThrows(IllegalArgumentException.class, () -> section.setValue("n", "13"));
        assertThrows(IllegalArgumentException.class, () -> section.setValue("n", 13.5));
        assertThrows(IllegalArgumentException.class, () -> section.setValue("n", null));
        assertEquals(original, Files.readString(file));
        Files.move(file, temp.resolve("backup.json5"));
        Files.createDirectory(file);
        assertThrows(IOException.class, () -> section.setValue("n", 13));
        assertEquals(revision, section.revision());
        assertEquals(12, section.get("n", Integer.class));
        assertEquals(0, notifications.get());
    }

    @Test
    void persistsValuesAndRetainsLastValidState(@TempDir Path temp) throws IOException {
        var section = new ConfigurationSection("example").add("text", "Привет").add("limits.n", 12);
        var notifications = new AtomicInteger();
        section.addChangeListener(ignored -> notifications.incrementAndGet());
        Path file = temp.resolve("example/config.json5");
        section.register(file);
        assertTrue(Files.isRegularFile(file));
        assertEquals(0, notifications.get());
        section.set("text", "Добро пожаловать §a");
        section.set("limits.n", "42");
        section.reload();
        assertEquals("Добро пожаловать §a", section.get("text", String.class));
        assertThrows(IllegalArgumentException.class, () -> section.set("limits.n", "3.5"));
        assertThrows(IllegalArgumentException.class, () -> section.set("limits.n", "0, 1"));
        Files.writeString(file, "{");
        assertThrows(IOException.class, section::reload);
        assertEquals(42, section.get("limits.n", Integer.class));
        assertEquals(3, notifications.get());
        section.reset("limits.n");
        assertEquals(12, section.get("limits.n", Integer.class));
        assertEquals(4, notifications.get());
    }

    @Test
    void preservesUnknownFieldsAndRejectsUnsafePaths(@TempDir Path temp) throws IOException {
        assertThrows(IllegalArgumentException.class, () -> new ConfigurationSection("../example"));
        var section = new ConfigurationSection("example").add("preview", true);
        Path file = Files.writeString(temp.resolve("example.json5"), "{\"keep\":123}");
        section.register(file);
        assertTrue(section.get("preview", Boolean.class));
        section.set("preview", "false");
        assertEquals(123, ConfigurationJson.read(file).get("keep").getAsInt());
        assertFalse(section.get("preview", Boolean.class));
    }
}
