package ru.spark108.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ConfigEditorTest {
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private enum Mode { AUTO, MANUAL }

    @Test
    public void checksPermissionsBeforeReadingEvenMalformedOrOversizedRequests() {
        for (String request : new String[]{"{", new String(new char[31 * 1024]), ConfigEditor.search("gem", "")}) {
            ConfigEditor.Response denied = ConfigEditor.decode(ConfigEditor.handle(false, request));
            assertTrue(denied.accessDenied);
            assertNull(denied.matches);
            assertNull(denied.document);
        }
    }

    @Test
    public void listsEveryRegisteredFileButOnlySendsValuesToOperators() throws IOException {
        ConfigManager.initialize(temp.getRoot().toPath());
        ConfigurationSection section = new ConfigurationSection("example")
                .add("preview", true).add("title", "Заголовок").add("mode", Mode.AUTO);
        ConfigManager.register(section);
        ConfigManager.register(new ConfigurationSection("example", "phrase"));
        ConfigManager.register(new ConfigurationSection("example", "phrase", "another"));

        ConfigEditor.Response catalog = ConfigEditor.decode(ConfigEditor.catalog(id -> "Example"));
        assertTrue(catalog.searchable);
        assertEquals("Example", catalog.files.get("spark108.example.config"));
        assertEquals("Example", catalog.files.get("spark108.example.phrase"));
        assertEquals("Example", catalog.files.get("another.example.phrase"));
        assertNull(catalog.document);

        String read = ConfigEditor.request(section.address(), -1, null, null);
        ConfigEditor.Response denied = ConfigEditor.decode(ConfigEditor.handle(false, read));
        assertNull(denied.document);
        assertNotNull(denied.error);
        assertNotNull(ConfigEditor.decode(ConfigEditor.handle(true, "{}")).error);
        assertNotNull(send("../secret.example.phrase", 0, null, null).error);
        assertNotNull(send("spark108.example.unknown", 0, null, null).error);

        ConfigEditor.Response opened = ConfigEditor.decode(ConfigEditor.handle(true, read));
        assertEquals(2, opened.choices.get("preview").size());
        assertEquals(2, opened.choices.get("mode").size());
        assertTrue(opened.choices.get("title").isEmpty());
        assertEquals("Заголовок", opened.values().get("title").getAsString());

        String write = ConfigEditor.request(section.address(), opened.revision, "preview", "false");
        assertNotNull(ConfigEditor.decode(ConfigEditor.handle(false, write)).error);
        assertTrue(section.get("preview", Boolean.class));
        assertNotNull(send(section.address(), opened.revision, "preview", "false,true").error);
        assertNotNull(send(section.address(), opened.revision, "mode", "\"missing\"").error);
        assertNotNull(send(section.address(), opened.revision, "unknown", "5").error);
        String duplicate = opened.document.replaceFirst("\\{", "{\"preview\":false,");
        assertNotNull(send(section.address(), opened.revision, null, duplicate).error);
        String nested = "0";
        for (int i = 0; i < 80; i++) {
            nested = "[" + nested + "]";
        }
        assertTrue(send(section.address(), opened.revision, "title", nested).error.contains("вложенности"));
        ConfigEditor.Response saved = ConfigEditor.decode(ConfigEditor.handle(true, write));
        assertNull(saved.error);
        assertFalse(saved.values().get("preview").getAsBoolean());
        assertNotNull(ConfigEditor.decode(ConfigEditor.handle(true, write)).error);
        section.set("title", "Новое значение");
        assertNotNull(send(section.address(), saved.revision, "title", "\"Old\"").error);
        assertEquals("Новое значение", section.get("title", String.class));
        ConfigEditor.Response current = ConfigEditor.decode(ConfigEditor.handle(true, read));
        ConfigEditor.Response document = send(section.address(), current.revision, null,
                current.document.replace("Новое значение", "Привет §a").replace("AUTO", "MANUAL"));
        assertNull(document.error);
        assertEquals(Mode.MANUAL, section.get("mode", Mode.class));
        assertEquals("Привет §a", section.get("title", String.class));
    }

    private ConfigEditor.Response send(String address, long revision, String key, String json) {
        return ConfigEditor.decode(ConfigEditor.handle(true, ConfigEditor.request(address, revision, key, json)));
    }

    private ConfigurationSection registerPlayers(boolean locked) throws IOException {
        Path folder = temp.getRoot().toPath();
        ConfigManager.initialize(folder);
        Path file = folder.resolve("spark108/welcome/first_players.json5");
        Files.createDirectories(file.getParent());
        String document = "// Первые игроки\n{\n// Награды\nplayers:["
                + "{name:'Alice',rewarded:false,'tag.x/~y':'new',rewards:[/* Подарок */{id:'gem',amount:3}]},"
                + "{name:'Bob',rewards:[] /* Сосед */}], enabled:true, extra:{flag:true}}";
        Files.write(file, document.getBytes(StandardCharsets.UTF_8));
        ConfigurationSection section = new ConfigurationSection("welcome", "first_players")
                .add("players", new JsonArray()).add("enabled", true);
        ConfigManager.register(section, locked);
        return section;
    }

    private static ConfigEditor.Response editAt(ConfigurationSection section, String json, String... path) {
        String request = ConfigEditor.requestAt(section.address(), section.revision(), Arrays.asList(path), json);
        return ConfigEditor.decode(ConfigEditor.handle(true, request));
    }

    @Test
    public void searchReturnsOnlyMatchingAddressesInTheRequestedMod() throws IOException {
        ConfigurationSection players = registerPlayers(false);
        ConfigurationSection other = new ConfigurationSection("market", "common", "custom")
                .describe("Обмен", "Передача предметов")
                .add("token", "Gemstone", "Валюта", "Жетон магазина");
        ConfigManager.register(other);
        String request = ConfigEditor.search("  GeM ", "");
        ConfigEditor.Response all = ConfigEditor.decode(ConfigEditor.handle(true, request));
        assertEquals("gem", all.query);
        assertEquals("", all.modId);
        assertEquals(2, all.matches.size());
        assertTrue(all.matches.contains(players.address()));
        assertTrue(all.matches.contains(other.address()));
        assertNull(all.document);
        assertNull(all.choices);
        assertNull(all.labels);
        ConfigEditor.Response scoped = ConfigEditor.decode(ConfigEditor.handle(true, ConfigEditor.search("gem", "welcome")));
        assertEquals("welcome", scoped.modId);
        assertEquals(Collections.singleton(players.address()), scoped.matches);
        for (String query : new String[]{"передача", "валюта", "жетон"}) {
            String search = ConfigEditor.search(query, "market");
            assertEquals(Collections.singleton(other.address()), ConfigEditor.decode(ConfigEditor.handle(true, search)).matches);
        }
        assertTrue(ConfigEditor.decode(ConfigEditor.handle(true, ConfigEditor.search("missing", ""))).matches.isEmpty());
    }

    @Test
    public void searchRechecksProtectionAndNeverRevealsMatchesWithoutPermission() throws IOException {
        ConfigurationSection hidden = registerPlayers(true);
        ConfigManager.registerProtectionConfig();
        ConfigurationSection access = ConfigManager.get("core", "protected");
        access.set("allowedNicknames", "['Alice']");
        String query = ConfigEditor.search("alice", "welcome");
        assertNull(ConfigEditor.decode(ConfigEditor.handle(false, query, "Alice")).matches);
        ConfigEditor.Response denied = ConfigEditor.decode(ConfigEditor.handle(true, query, "Bob"));
        assertTrue(denied.matches.isEmpty());
        assertTrue(denied.protectedFiles.contains(hidden.address()));
        assertEquals(Collections.singleton(hidden.address()), ConfigEditor.decode(ConfigEditor.handle(true, query, "Alice")).matches);
        access.reset("allowedNicknames");
        assertTrue(ConfigEditor.decode(ConfigEditor.handle(true, query, "Alice")).matches.isEmpty());
    }

    @Test
    public void nestedEditsPreserveSiblingsCommentsAndRevisionChecks() throws IOException {
        ConfigurationSection section = registerPlayers(false);
        JsonArray original = section.get("players").getAsJsonArray();
        long revision = section.revision();
        List<String> path = Arrays.asList("players", "0", "rewards", "0", "amount");
        String request = ConfigEditor.requestAt(section.address(), revision, path, "0x10");
        assertNotNull(ConfigEditor.decode(ConfigEditor.handle(false, request)).error);
        ConfigEditor.Response saved = ConfigEditor.decode(ConfigEditor.handle(true, request));
        assertNull(saved.error);
        assertEquals(revision + 1, saved.revision);
        assertNotNull(ConfigEditor.decode(ConfigEditor.handle(true, request)).error);
        assertEquals(saved.revision, section.revision());
        assertNull(editAt(section, "true", "players", "0", "rewarded").error);
        assertNull(editAt(section, "'done'", "players", "0", "tag.x/~y").error);
        section.reload();
        JsonObject first = section.get("players").getAsJsonArray().get(0).getAsJsonObject();
        assertTrue(first.get("rewarded").getAsBoolean());
        assertEquals("done", first.get("tag.x/~y").getAsString());
        JsonObject reward = first.getAsJsonArray("rewards").get(0).getAsJsonObject();
        assertEquals(16, reward.get("amount").getAsInt());
        assertEquals("gem", reward.get("id").getAsString());
        assertEquals(original.get(1), section.get("players").getAsJsonArray().get(1));
        assertTrue(section.get("enabled").getAsBoolean());
        assertTrue(ConfigManager.parseJson5(section.document()).getAsJsonObject("extra").get("flag").getAsBoolean());
        for (String comment : new String[]{"// Первые игроки", "// Награды", "/* Подарок */"}) {
            assertTrue(section.document().contains(comment));
            assertEquals(section.document().indexOf(comment), section.document().lastIndexOf(comment));
        }
    }

    @Test
    public void replacingRawRewardsCanRemoveTheirCommentWithoutChangingOtherBranches() throws IOException {
        ConfigurationSection section = registerPlayers(false);
        List<String> path = Arrays.asList("players", "0", "rewards");
        ConfigEditor.Response opened = send(section.address(), -1, null, null);
        String branch = opened.parsed().formatted(path);
        assertTrue(branch.contains("/* Подарок */"));
        String request = ConfigEditor.requestBranch(section.address(), opened.revision, path,
                branch.replace("/* Подарок */", ""));
        ConfigEditor.Response saved = ConfigEditor.decode(ConfigEditor.handle(true, request));
        assertNull(saved.error);
        assertEquals(opened.values(), saved.values());
        section.reload();
        for (String document : new String[]{saved.document, section.document()}) {
            assertFalse(document.contains("/* Подарок */"));
            assertTrue(document.contains("/* Сосед */"));
            assertTrue(document.contains("// Награды"));
            assertTrue(document.contains("// Первые игроки"));
        }
    }

    @Test
    public void rawTopLevelBranchCanChangeTypeWhenItsDefaultIsNull() throws IOException {
        ConfigManager.initialize(temp.getRoot().toPath());
        ConfigurationSection section = new ConfigurationSection("untyped").add("players", null);
        ConfigManager.register(section);
        section.set("players", "[1, 2]");
        String request = ConfigEditor.requestBranch(section.address(), section.revision(),
                Collections.singletonList("players"), "42");
        assertNull(ConfigEditor.decode(ConfigEditor.handle(true, request)).error);
        section.reload();
        assertEquals(42, section.get("players").getAsInt());
    }

    @Test
    public void rejectsUnknownPathsAndWrongTypesBeforeChangingAnything() throws IOException {
        ConfigurationSection section = registerPlayers(false);
        long revision = section.revision();
        String original = section.document();
        for (String[] path : new String[][]{
                {"extra", "flag"}, {"unknown", "flag"}, {"enabled", "child"},
                {"players", "2"}, {"players", "-1"}, {"players", "name"}, {"players", "0", "unknown"},
                {"players", "0", "name"}, {"players", "0", "rewards"}, {"players", "0", "rewards", "0", "amount"}}) {
            assertNotNull(editAt(section, "false", path).error);
        }
        String forged = "{\"address\":\"" + section.address() + "\",\"revision\":" + revision
                + ",\"key\":[\"players\",0,\"rewarded\"],\"json\":\"true\"}";
        assertNotNull(ConfigEditor.decode(ConfigEditor.handle(true, forged)).error);
        assertEquals(revision, section.revision());
        assertEquals(original, section.document());
    }

    @Test
    public void nestedWritesRespectFileProtection() throws IOException {
        ConfigurationSection locked = registerPlayers(true);
        ConfigEditor.Response blocked = editAt(locked, "true", "players", "0", "rewarded");
        assertEquals(ConfigEditor.PROTECTED, blocked.error);
        assertNull(blocked.document);
        assertEquals(0, locked.revision());
    }

    @Test
    public void depthLimitIncludesTheWholeNestedPathWhenReplacingAnArray() throws IOException {
        ConfigurationSection section = registerPlayers(false);
        String nested = "0";
        for (int i = 0; i < 61; i++) {
            nested = "[" + nested + "]";
        }
        assertNotNull(editAt(section, "[" + nested + "]", "players", "0", "rewards").error);
        assertEquals(0, section.revision());
        assertNull(editAt(section, nested, "players", "0", "rewards").error);
        section.reload();
        assertEquals(nested, section.get("players").getAsJsonArray().get(0).getAsJsonObject()
                .get("rewards").toString());
    }

    @Test
    public void documentIsValidatedBeforeOneWriteAndOneNotification() throws IOException {
        Path path = temp.getRoot().toPath().resolve("test.json5");
        Files.write(path, "{\"extra\":[1],\"n\":3}".getBytes(StandardCharsets.UTF_8));
        ConfigurationSection section = new ConfigurationSection("sample").add("flag", true).add("n", 1);
        section.register(path);
        AtomicInteger notifications = new AtomicInteger();
        section.addChangeListener(ignored -> notifications.incrementAndGet());
        long revision = section.revision();
        assertTrue(section.document().contains("\"extra\""));
        byte[] before = Files.readAllBytes(path);
        for (String invalid : new String[] {
                "[]", "{\"flag\":false,\"n\":2}", "{\"flag\":false,\"extra\":[1]}",
                "{\"flag\":false,\"n\":2.5,\"extra\":[1]}", "{\"flag\":false,\"n\":2,\"extra\":[2]}",
                "{\"flag\":false,\"n\":2,\"extra\":[1],\"new\":1}"}) {
            assertThrows(IllegalArgumentException.class, () -> section.edit(revision, null, ConfigurationJson.parse(invalid)));
        }
        assertEquals(0, notifications.get());
        assertArrayEquals(before, Files.readAllBytes(path));
        assertTrue(section.get("flag", Boolean.class));
        section.edit(revision, null, ConfigurationJson.parse("{\"flag\":false,\"n\":8,\"extra\":[1]}"));
        assertEquals(1, notifications.get());
        assertEquals(8, ConfigurationJson.read(path).get("n").getAsInt());
        assertFalse(section.get("flag", Boolean.class));
        long saved = section.revision();
        section.reload();
        assertThrows(IllegalArgumentException.class, () -> section.edit(saved, "flag", ConfigurationJson.parse("true")));
    }
}
