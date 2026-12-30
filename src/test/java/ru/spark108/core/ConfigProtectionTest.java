package ru.spark108.core;

import com.google.gson.JsonArray;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ConfigProtectionTest {
    @TempDir Path folder;

    @BeforeEach
    void initialize() {
        ConfigManager.initialize(folder);
    }

    @Test
    void registrationPreservesModAccessButNeverSendsProtectedDataOrAcceptsEdits() throws Exception {
        ConfigurationSection section = new ConfigurationSection("credentials", "account", "private")
                .describe("Служебные настройки", "Только для администратора")
                .add("tokenKey", "secretValue", "secretTitle", "secretDescription")
                .add("secretFlag", true);
        ConfigManager.register(section, true);
        Path relative = Path.of("private", "credentials", "account.json5");
        assertTrue(ConfigManager.isProtected(relative));
        assertTrue(ConfigManager.isProtected(Path.of("private", "credentials", "account.json")));
        assertTrue(ConfigManager.isProtected(Path.of("private", "dummy", "..", "credentials", "account.json")));
        assertFalse(ConfigManager.isProtected(Path.of("spark108", "credentials", "account.json")));
        assertThrows(IllegalArgumentException.class, () -> ConfigManager.isProtected(folder.resolve(relative)));
        assertThrows(IllegalArgumentException.class, () -> ConfigManager.isProtected(Path.of("..", "outside.json")));
        assertSame(section, ConfigManager.get("credentials", "account", "private"));
        assertEquals("secretValue", section.get("tokenKey", String.class));

        String catalog = ConfigEditor.catalog(id -> "Example");
        ConfigEditor.Response files = ConfigEditor.decode(catalog);
        assertEquals(Set.of(section.address()), files.protectedFiles);
        assertEquals("Служебные настройки", files.labels.get(section.address()).title());
        assertFalse(catalog.contains("secret"));
        assertFalse(catalog.contains("tokenKey"));
        byte[] before = Files.readAllBytes(folder.resolve(relative));
        assertDenied(section, null, null);
        assertDenied(section, "tokenKey", "\"changed\"");
        assertDenied(section, null, "{\"tokenKey\":\"changed\",\"secretFlag\":false}");
        assertDenied(section, "unknown", "broken json");
        assertArrayEquals(before, Files.readAllBytes(folder.resolve(relative)));
        assertEquals(0, section.revision());
    }

    @Test
    void rulesAreRecheckedOutsideLocksAndFailClosedEvenWithAnOpenEditor() {
        ConfigurationSection section = new ConfigurationSection("dynamic")
                .describe("Отображение", "Видео").add("flag", true, "Показывать", "Включает показ");
        ConfigManager.register(section);
        Path relative = Path.of("spark108", "dynamic", "config.json");
        AtomicBoolean deny = new AtomicBoolean();
        ConfigManager.addProtectionRule(path -> {
            if (!path.equals(relative)) {
                return false;
            }
            assertFalse(Thread.holdsLock(ConfigManager.class));
            assertFalse(Thread.holdsLock(section));
            assertSame(section, ConfigManager.get("dynamic"));
            return deny.get();
        });
        String address = section.address();
        String read = ConfigEditor.request(address, -1, null, null);
        ConfigEditor.Response opened = ConfigEditor.decode(ConfigEditor.handle(true, read));
        assertEquals("Показывать", opened.labels.get("flag").title());
        assertEquals("Включает показ", opened.labels.get("flag").description());
        assertTrue(opened.document.contains("Показывать"));
        assertThrows(IllegalStateException.class, () -> section.describe("Поздно", ""));
        assertThrows(IllegalStateException.class, () -> section.add("extra", 42, "Нет", ""));
        deny.set(true);
        assertFalse(ConfigManager.isProtected(relative));
        assertDenied(section, "flag", "false");
        assertTrue(section.get("flag", Boolean.class));
        deny.set(false);
        assertNotNull(ConfigEditor.decode(ConfigEditor.handle(true, read)).document);
        ConfigManager.addProtectionRule(path -> {
            if (path.equals(relative)) {
                throw new IllegalStateException("secret error");
            }
            return false;
        });
        assertDenied(section, null, null);
        assertDenied(section, "flag", "false");
        assertTrue(ConfigEditor.decode(ConfigEditor.catalog(id -> id)).protectedFiles.contains(address));
    }

    @Test
    void nicknamesFromDiskOverrideFlagsAndRulesOnlyForMatchingPlayers() throws IOException {
        Path relative = Path.of("spark108/core/protected.json5");
        Files.createDirectories(folder.resolve(relative).getParent());
        Files.write(folder.resolve(relative),
                "{allowedNicknames:['  Alice  ','Bob',' ','*',42,true,null,NaN,Infinity]}".getBytes(StandardCharsets.UTF_8));
        ConfigManager.registerProtectionConfig();
        ConfigurationSection access = ConfigManager.get("core", "protected");
        JsonArray snapshot = access.get("allowedNicknames").getAsJsonArray();
        int size = snapshot.size();
        assertTrue(snapshot.get(size - 1).getAsJsonPrimitive().isNumber());
        snapshot.add(snapshot.get(0));
        assertEquals(size, access.get("allowedNicknames").getAsJsonArray().size());
        ConfigurationSection ruled = new ConfigurationSection("custom_rule").add("flag", true);
        ConfigManager.register(ruled);
        Path ruledFile = Path.of("spark108/custom_rule/config.json5");
        ConfigManager.addProtectionRule(ruledFile::equals);

        assertTrue(ConfigManager.isProtected(relative));
        assertFalse(ConfigManager.isProtected(ruledFile));
        for (ConfigurationSection section : new ConfigurationSection[]{access, ruled}) {
            assertFalse(ConfigManager.protectedFromCommands(section, "ALICE"));
            assertFalse(ConfigManager.protectedFromCommands(section, "bob"));
            for (String nickname : new String[]{null, "", " ", "Ali", "Alice2", "Anyone",
                    "42", "true", "null", "NaN", "Infinity"}) {
                assertTrue(ConfigManager.protectedFromCommands(section, nickname));
            }
        }
        ConfigEditor.Response guest = ConfigEditor.decode(ConfigEditor.catalog(id -> id, "Alice2"));
        assertTrue(guest.protectedFiles.contains(access.address()));
        assertTrue(guest.protectedFiles.contains(ruled.address()));
        ConfigEditor.Response owner = ConfigEditor.decode(ConfigEditor.catalog(id -> id, "Alice"));
        assertTrue(owner.files.containsKey(access.address()));
        assertTrue(owner.files.containsKey(ruled.address()));
        assertTrue(owner.protectedFiles.isEmpty());
        access.reset("allowedNicknames");
        assertTrue(ConfigManager.protectedFromCommands(ruled, "Alice"));
        Files.write(folder.resolve(relative), "{\"allowedNicknames\":[\"Carol\"]}".getBytes(StandardCharsets.UTF_8));
        access.reload();
        assertFalse(ConfigManager.protectedFromCommands(ruled, "Carol"));
        assertTrue(ConfigManager.protectedFromCommands(ruled, "Alice"));
    }

    @Test
    void editorRequiresServerIdentityAndCommandPermissionAndRechecksOnRevocation() throws IOException {
        ConfigManager.registerProtectionConfig();
        ConfigurationSection access = ConfigManager.get("core", "protected");
        assertEquals(0, access.get("allowedNicknames").getAsJsonArray().size());
        assertTrue(ConfigManager.protectedFromCommands(access, "Alice"));
        String grant = ConfigEditor.request(access.address(), access.revision(), "allowedNicknames", "[\"Alice\"]");
        assertEquals(ConfigEditor.PROTECTED, ConfigEditor.decode(ConfigEditor.handle(true, grant, "Alice")).error);
        access.set("allowedNicknames", "[\"Alice\"]");
        ConfigurationSection vault = new ConfigurationSection("vault").add("tokenKey", "secretValue");
        ConfigManager.register(vault, true);
        String read = ConfigEditor.request(vault.address(), -1, null, null);
        String write = ConfigEditor.request(vault.address(), vault.revision(), "tokenKey", "\"changed\"");
        String forged = "{\"nickname\":\"Alice\"," + write.substring(1);
        assertEquals(ConfigEditor.PROTECTED, ConfigEditor.decode(ConfigEditor.handle(true, forged, "Bob")).error);
        assertNull(ConfigEditor.decode(ConfigEditor.handle(false, read, "Alice")).document);
        assertNotNull(ConfigEditor.decode(ConfigEditor.handle(false, write, "Alice")).error);
        assertEquals("secretValue", vault.get("tokenKey", String.class));

        ConfigEditor.Response opened = ConfigEditor.decode(ConfigEditor.handle(true, read, "Alice"));
        assertEquals("secretValue", opened.values().get("tokenKey").getAsString());
        assertNull(ConfigEditor.decode(ConfigEditor.handle(true, write, "Alice")).error);
        assertEquals("changed", vault.get("tokenKey", String.class));
        String pending = ConfigEditor.request(vault.address(), vault.revision(), "tokenKey", "\"stale\"");
        String transfer = ConfigEditor.request(access.address(), access.revision(), null,
                "{\"allowedNicknames\":[\"Bob\"]}");
        ConfigEditor.Response revoked = ConfigEditor.decode(ConfigEditor.handle(true, transfer, "Alice"));
        assertEquals(ConfigEditor.PROTECTED, revoked.error);
        assertNull(revoked.document);
        assertEquals(ConfigEditor.PROTECTED, ConfigEditor.decode(ConfigEditor.handle(true, pending, "Alice")).error);
        assertNull(ConfigEditor.decode(ConfigEditor.handle(true, read, "Alice")).document);
        assertEquals("changed", ConfigEditor.decode(ConfigEditor.handle(true, read, "Bob"))
                .values().get("tokenKey").getAsString());
    }

    private static void assertDenied(ConfigurationSection section, String key, String json) {
        String request = ConfigEditor.request(section.address(), section.revision(), key, json);
        String response = ConfigEditor.handle(true, request);
        assertFalse(response.contains("secret"));
        assertFalse(response.contains("tokenKey"));
        ConfigEditor.Response denied = ConfigEditor.decode(response);
        assertEquals(ConfigEditor.PROTECTED, denied.error);
        assertEquals(Set.of(section.address()), denied.protectedFiles);
        assertNull(denied.document);
        assertNull(denied.choices);
        assertNull(denied.labels);
    }

    @Test
    void commandsDoNotRevealKeysChoicesOrDefaultsAndSkipProtectedReloads() throws Exception {
        ConfigManager.registerProtectionConfig();
        ConfigManager.get("core", "protected").set("allowedNicknames", "[\"test\"]");
        ConfigurationSection hidden = new ConfigurationSection("commands", "hidden")
                .add("secretFlag", true).add("privateKey", "secretDefault");
        ConfigurationSection visible = new ConfigurationSection("commands").add("visible", true);
        ConfigManager.register(hidden, true);
        ConfigManager.register(visible);
        StringBuilder output = new StringBuilder();
        CommandSource source = new CommandSource() {
            @Override public void sendSystemMessage(Component text) { output.append(text.getString()); }
            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        };
        CommandSourceStack operator = new CommandSourceStack(source, Vec3.ZERO, Vec2.ZERO, null,
                4, "test", Component.literal("test"), null, null);
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        ConfigCommand.register(dispatcher);
        String address = hidden.address();
        for (String action : new String[]{"get " + address + ".secretFlag", "set " + address + ".secretFlag false",
                "reset " + address + ".privateKey", "reset " + address + ".privateKey"}) {
            var failure = assertThrows(CommandSyntaxException.class,
                    () -> dispatcher.execute("cmgr " + action, operator));
            assertEquals(ConfigEditor.PROTECTED, failure.getRawMessage().getString());
        }
        for (String command : new String[]{"cmgr get " + address + ".", "cmgr set " + address + ".secretFlag "}) {
            assertTrue(dispatcher.getCompletionSuggestions(dispatcher.parse(command, operator)).join().isEmpty());
        }
        assertFalse(dispatcher.getCompletionSuggestions(
                dispatcher.parse("cmgr get " + visible.address() + ".", operator)).join().isEmpty());
        dispatcher.execute("cmgr list spark108.commands", operator);
        assertTrue(output.toString().contains("hidden — Защищено"));
        output.setLength(0);
        dispatcher.execute("cmgr list " + address, operator);
        assertTrue(output.toString().contains(ConfigEditor.PROTECTED));
        assertFalse(output.toString().contains("secret"));
        assertFalse(output.toString().contains("privateKey"));
        assertEquals(1, dispatcher.execute("cmgr reload", operator));
        assertEquals(0, hidden.revision());
        assertEquals(1, visible.revision());
        assertTrue(hidden.get("secretFlag", Boolean.class));
    }
}
