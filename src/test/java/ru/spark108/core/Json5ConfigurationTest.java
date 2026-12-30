package ru.spark108.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class Json5ConfigurationTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private Path file;
    private Path legacy;

    @Before
    public void initialize() throws IOException {
        Path folder = temp.getRoot().toPath();
        ConfigManager.initialize(folder);
        file = folder.resolve("spark108/storage/config.json5");
        legacy = file.resolveSibling("config.json");
        Files.createDirectories(file.getParent());
    }

    private ConfigurationSection register() {
        ConfigurationSection section = new ConfigurationSection("storage")
                .describe("Хранилище", "Общие настройки\nВторая строка раздела")
                .add("energy", 5, "Ёмкость", "В единицах энергии\r\nВторая строка поля")
                .add("note", "Текст");
        ConfigManager.register(section);
        return section;
    }

    private static void assertComments(String text) {
        for (String part : new String[]{"Хранилище", "Общие настройки", "Вторая строка раздела",
                "Ёмкость", "В единицах энергии", "Вторая строка поля"}) {
            int offset = text.indexOf(part);
            assertTrue(offset >= 0);
            assertEquals(offset, text.lastIndexOf(part));
            assertTrue(text.substring(text.lastIndexOf('\n', offset) + 1, offset).trim().startsWith("//"));
            assertTrue(offset < text.indexOf("energy"));
        }
    }

    private String readFile() throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    @Test
    public void newFilesIncludeLabelsAndDoNotDuplicateCommentsOnSetResetOrReload() throws IOException {
        ConfigurationSection section = register();
        assertFalse(Files.exists(legacy));
        assertComments(readFile());
        section.set("energy", "42");
        assertComments(readFile());
        assertEquals(42, ConfigurationJson.read(file).get("energy").getAsInt());
        section.reload();
        section.reset("energy");
        assertComments(readFile());
        assertEquals(5, ConfigurationJson.read(file).get("energy").getAsInt());
    }

    @Test
    public void json5AndUserCommentsSurviveFieldAndDocumentEdits() throws IOException {
        String source = "// Моя пометка\n{\n  /* Лимит сервера */ energy: 0x2A, // На старте\n"
                + "  note: 'https://example.test/*путь*/',\n"
                + "  extra: [1, {limit: 2 /* Вложенный лимит */},],\n}";
        Files.write(file, source.getBytes(StandardCharsets.UTF_8));
        ConfigurationSection section = register();
        assertEquals(42, section.get("energy").getAsInt());
        assertEquals("https://example.test/*путь*/", section.get("note").getAsString());

        String write = ConfigEditor.request(section.address(), section.revision(), "energy", "0x10");
        ConfigEditor.Response saved = ConfigEditor.decode(ConfigEditor.handle(true, write));
        assertNull(saved.error);
        assertEquals(16, saved.values().get("energy").getAsInt());
        assertComments(saved.document);
        assertTrue(saved.document.contains("Моя пометка"));
        assertTrue(saved.document.contains("Лимит сервера"));

        String edited = "// Новая заметка\n" + saved.document.replace("example.test", "updated.test");
        String request = ConfigEditor.request(section.address(), saved.revision, null, edited);
        ConfigEditor.Response updated = ConfigEditor.decode(ConfigEditor.handle(true, request));
        assertNull(updated.error);
        assertEquals("https://updated.test/*путь*/", updated.values().get("note").getAsString());
        section.reload();
        section.set("energy", "7");
        section.reset("energy");
        for (String content : new String[]{updated.document, readFile()}) {
            assertComments(content);
            for (String note : new String[]{"Моя пометка", "Лимит сервера", "Новая заметка",
                    "На старте", "Вложенный лимит"}) {
                assertTrue(content.contains(note));
                assertEquals(content.indexOf(note), content.lastIndexOf(note));
            }
            assertTrue(content.indexOf("На старте") > content.indexOf("energy"));
            assertTrue(content.indexOf("Вложенный лимит") > content.indexOf("limit"));
        }
        assertEquals(2, ConfigurationJson.read(file).getAsJsonArray("extra").get(1)
                .getAsJsonObject().get("limit").getAsInt());
    }

    @Test
    public void fieldDepthIncludesTheEnclosingConfigurationObject() throws IOException {
        ConfigurationSection section = new ConfigurationSection("storage").add("levels", new JsonArray());
        ConfigManager.register(section);
        String nested = "0";
        for (int i = 0; i < 63; i++) {
            nested = "[" + nested + "]";
        }
        String tooDeep = "[" + nested + "]";
        String original = readFile();
        assertThrows(IllegalArgumentException.class, () -> section.set("levels", tooDeep));
        String request = ConfigEditor.request(section.address(), section.revision(), "levels", tooDeep);
        assertNotNull(ConfigEditor.decode(ConfigEditor.handle(true, request)).error);
        assertEquals(original, readFile());
        section.set("levels", nested);
        section.reload();
        assertEquals(nested, section.get("levels").toString());
        section.reset("levels");
        String valid = ConfigEditor.request(section.address(), section.revision(), "levels", nested);
        assertNull(ConfigEditor.decode(ConfigEditor.handle(true, valid)).error);
        section.reload();
        assertEquals(nested, section.get("levels").toString());
    }

    @Test
    public void fullDocumentEditCanRemoveTheLastUserCommentAndKeepGeneratedLabels() throws IOException {
        Files.write(file, "{energy:3, // Временно\n note:'Текст'}".getBytes(StandardCharsets.UTF_8));
        ConfigurationSection section = register();
        String read = ConfigEditor.request(section.address(), -1, null, null);
        ConfigEditor.Response opened = ConfigEditor.decode(ConfigEditor.handle(true, read));
        assertTrue(opened.document.contains("// Временно"));
        String request = ConfigEditor.request(section.address(), opened.revision, null,
                opened.document.replace("// Временно", ""));
        ConfigEditor.Response saved = ConfigEditor.decode(ConfigEditor.handle(true, request));
        assertNull(saved.error);
        assertFalse(saved.document.contains("Временно"));
        assertFalse(readFile().contains("Временно"));
        assertComments(readFile());
    }

    @Test
    public void parsesExternalJson5WithoutRegistrationOrChangesToItsSource() throws IOException {
        String text = "{energy: 0x20, // ёмкость\n note: '/* текст */',"
                + " group: {modes: [/* первый */ 'auto', 'manual',],},}";
        byte[] source = text.getBytes(StandardCharsets.UTF_8);
        Files.write(file, source);
        JsonObject parsed = ConfigManager.parseJson5(readFile());
        assertEquals(32, parsed.get("energy").getAsInt());
        assertEquals("/* текст */", parsed.get("note").getAsString());
        assertEquals("auto", parsed.getAsJsonObject("group").getAsJsonArray("modes").get(0).getAsString());
        parsed.remove("energy");
        assertEquals(32, ConfigManager.parseJson5(text).get("energy").getAsInt());
        assertNull(ConfigManager.get("storage"));
        assertArrayEquals(source, Files.readAllBytes(file));
    }

    @Test
    public void rejectsDuplicateDecodedKeysNonObjectsAndMalformedJson5() {
        for (String invalid : new String[]{
                "{flag:true,flag:false}", "{flag:1,'\\u0066lag':2}", "{name:1,\\u006eame:2}",
                "{group:{key:1,\"key\":2}}", "{list:[{a:1,'\\x61':2}]}",
                "[]", "false", "null", "'text'", "7", "", "{} {}", "{/*", "{a:'open}",
                "{a:0x}", "{a:[1,,2]}", "{a:1 b:2}"}) {
            assertThrows(invalid, IOException.class, () -> ConfigManager.parseJson5(invalid));
        }
    }

    @Test
    public void migratesOldValuesAndUnknownKeysOnceAndPrefersJson5OnNextStartup() throws IOException {
        byte[] backup = "{\"energy\":37,\"extra\":{\"limit\":11}}".getBytes(StandardCharsets.UTF_8);
        Files.write(legacy, backup);
        ConfigurationSection section = register();
        assertEquals(37, section.get("energy").getAsInt());
        assertEquals("Текст", section.get("note").getAsString());
        assertEquals(11, ConfigurationJson.read(file).getAsJsonObject("extra").get("limit").getAsInt());
        assertComments(readFile());
        section.set("energy", "19");
        assertArrayEquals(backup, Files.readAllBytes(legacy));

        ConfigManager.initialize(file.getParent().resolve("other"));
        initialize();
        ConfigurationSection reopened = register();
        assertEquals(19, reopened.get("energy").getAsInt());
        assertComments(readFile());
        assertEquals(11, ConfigurationJson.read(file).getAsJsonObject("extra").get("limit").getAsInt());
        assertArrayEquals(backup, Files.readAllBytes(legacy));
    }

    @Test
    public void archivedProtectedJsonNeverRestoresRevokedAccess() throws IOException {
        byte[] source = "{\"allowedNicknames\":[\"Alice\"]}".getBytes(StandardCharsets.UTF_8);
        byte[] previous = "{}".getBytes(StandardCharsets.UTF_8);
        for (boolean collision : new boolean[]{false, true}) {
            Path root = temp.getRoot().toPath().resolve(collision ? "existing" : "first");
            Path dir = Files.createDirectories(root.resolve("spark108/core"));
            Path old = Files.write(dir.resolve("protected.json"), source);
            Path active = dir.resolve("protected.json5");
            Path backup = dir.resolve("protected.json.bak");
            if (collision) Files.write(backup, previous);
            Path archived = collision ? dir.resolve("protected.json.bak.1") : backup;

            ConfigManager.initialize(root);
            ConfigManager.registerProtectionConfig();
            ConfigurationSection access = ConfigManager.get("core", "protected");
            assertFalse(ConfigManager.protectedFromCommands(access, "Alice"));
            assertFalse(Files.exists(old));
            assertTrue(Files.isRegularFile(active));
            assertArrayEquals(source, Files.readAllBytes(archived));
            if (collision) assertArrayEquals(previous, Files.readAllBytes(backup));
            for (Path path : new Path[]{old, active, backup, archived}) {
                assertTrue(ConfigManager.isProtected(root.relativize(path)));
            }

            access.reset("allowedNicknames");
            assertTrue(ConfigManager.protectedFromCommands(access, "Alice"));
            Files.delete(active);
            assertThrows(IOException.class, access::reload);
            assertFalse(Files.exists(active));
            assertTrue(ConfigManager.protectedFromCommands(access, "Alice"));

            ConfigManager.initialize(root.resolve("other"));
            ConfigManager.initialize(root);
            ConfigManager.registerProtectionConfig();
            assertTrue(ConfigManager.protectedFromCommands(ConfigManager.get("core", "protected"), "Alice"));
            assertArrayEquals(source, Files.readAllBytes(archived));
        }
    }

    @Test
    public void invalidInputNeverOverwritesFilesOrFallsBackToStaleJson() throws IOException {
        for (String invalid : new String[]{"{", "{\"energy\":false}"}) {
            byte[] original = invalid.getBytes(StandardCharsets.UTF_8);
            Files.write(legacy, original);
            assertThrows(UncheckedIOException.class, this::register);
            assertArrayEquals(original, Files.readAllBytes(legacy));
            assertFalse(Files.exists(file));
            assertNull(ConfigManager.get("storage"));
        }

        byte[] backup = "{\"energy\":8}".getBytes(StandardCharsets.UTF_8);
        byte[] invalid = "{energy:".getBytes(StandardCharsets.UTF_8);
        Files.write(legacy, backup);
        Files.write(file, invalid);
        assertThrows(UncheckedIOException.class, this::register);
        assertArrayEquals(backup, Files.readAllBytes(legacy));
        assertArrayEquals(invalid, Files.readAllBytes(file));
    }
}
