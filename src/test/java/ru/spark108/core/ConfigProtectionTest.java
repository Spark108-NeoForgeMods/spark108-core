package ru.spark108.core;

import com.google.gson.JsonArray;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.util.IChatComponent;
import net.minecraft.world.World;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ConfigProtectionTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private Path config;

    @Before
    public void initialize() {
        config = temp.getRoot().toPath();
        ConfigManager.initialize(config);
    }

    @Test
    public void protectedRegistrationKeepsTheFileUsableByModsOnly() throws IOException {
        ConfigurationSection section = new ConfigurationSection("login", "credentials", "private")
                .describe("Служебные параметры", "Настройки подключения")
                .add("tokenKey", "secretValue", "secretTitle", "secretHelp")
                .add("secretFlag", true);
        ConfigManager.register(section, true);
        Path relative = Paths.get("private/login/credentials.json5");
        assertTrue(ConfigManager.isProtected(relative));
        assertTrue(ConfigManager.isProtected(Paths.get("private/login/credentials.json")));
        assertTrue(ConfigManager.isProtected(Paths.get("private/test/../login/credentials.json")));
        assertFalse(ConfigManager.isProtected(Paths.get("spark108/login/credentials.json")));
        assertThrows(IllegalArgumentException.class, () -> ConfigManager.isProtected(config.resolve(relative)));
        assertThrows(IllegalArgumentException.class, () -> ConfigManager.isProtected(Paths.get("../outside.json")));
        assertSame(section, ConfigManager.get("login", "credentials", "private"));
        assertEquals("secretValue", section.get("tokenKey", String.class));

        String catalog = ConfigEditor.catalog(id -> "Login");
        ConfigEditor.Response files = ConfigEditor.decode(catalog);
        assertEquals(Collections.singleton(section.address()), files.protectedFiles);
        assertEquals("Служебные параметры", files.labels.get(section.address()).title());
        assertFalse(catalog.contains("secret"));
        assertFalse(catalog.contains("tokenKey"));
        byte[] before = Files.readAllBytes(config.resolve(relative));
        assertDenied(section, null, null);
        assertDenied(section, "tokenKey", "\"replacement\"");
        assertDenied(section, null, "{\"tokenKey\":\"replacement\",\"secretFlag\":false}");
        assertDenied(section, "unknown", "broken json");
        assertArrayEquals(before, Files.readAllBytes(config.resolve(relative)));
        assertEquals(0, section.revision());
    }

    @Test
    public void rulesAreRecheckedOnSaveAndCanAskForTheRegistrationFlag() {
        ConfigurationSection section = new ConfigurationSection("dynamic")
                .describe("  Отображение  ", null)
                .add("flag", true, "Показывать", "Включает показ");
        ConfigManager.register(section);
        AtomicBoolean deny = new AtomicBoolean();
        AtomicInteger checks = new AtomicInteger();
        Path relative = Paths.get("spark108/dynamic/config.json");
        ConfigManager.addProtectionRule(path -> {
            if (!relative.equals(path)) return false;
            assertFalse(Thread.holdsLock(ConfigManager.class));
            assertFalse(Thread.holdsLock(section));
            checks.incrementAndGet();
            return ConfigManager.isProtected(path) || deny.get();
        });
        String read = ConfigEditor.request(section.address(), -1, null, null);
        ConfigEditor.Response opened = ConfigEditor.decode(ConfigEditor.handle(true, read));
        assertEquals("Показывать", opened.labels.get("flag").title());
        assertEquals("Включает показ", opened.labels.get("flag").description());
        assertTrue(opened.document.contains("Показывать"));
        assertEquals("Отображение", section.display().title());
        assertEquals("", section.display().description());
        assertThrows(IllegalStateException.class, () -> section.describe("Поздно", ""));
        assertThrows(IllegalStateException.class, () -> section.add("extra", 42, "Нет", ""));
        deny.set(true);
        int before = checks.get();
        assertFalse(ConfigManager.isProtected(relative));
        assertEquals(before, checks.get());
        assertDenied(section, "flag", "false");
        assertTrue(section.get("flag", Boolean.class));
        deny.set(false);
        assertNotNull(ConfigEditor.decode(ConfigEditor.handle(true, read)).document);
        ConfigManager.addProtectionRule(path -> {
            if (path.equals(relative)) throw new IllegalStateException("secret error");
            return false;
        });
        assertDenied(section, null, null);
        assertDenied(section, "flag", "false");
        assertTrue(ConfigEditor.decode(ConfigEditor.catalog(id -> id)).protectedFiles.contains(section.address()));
    }

    @Test
    public void listenerCanCloseTheEditorBeforeItReceivesAnUpdatedDocument() {
        ConfigurationSection section = new ConfigurationSection("self_lock").add("locked", false);
        ConfigManager.register(section);
        section.addChangeListener(s -> ConfigManager.addProtectionRule(
                path -> path.equals(Paths.get("spark108/self_lock/config.json")) && s.get("locked", Boolean.class)));
        assertDenied(section, "locked", "true");
        assertTrue(section.get("locked", Boolean.class));
        assertDenied(section, "locked", "false");
    }

    @Test
    public void nicknamesFromDiskOverrideFlagsAndRulesOnlyForMatchingPlayers() throws IOException {
        Path relative = Paths.get("spark108/core/protected.json5");
        Files.createDirectories(config.resolve(relative).getParent());
        Files.write(config.resolve(relative),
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
        Path ruledFile = Paths.get("spark108/custom_rule/config.json5");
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
        Files.write(config.resolve(relative), "{\"allowedNicknames\":[\"Carol\"]}".getBytes(StandardCharsets.UTF_8));
        access.reload();
        assertFalse(ConfigManager.protectedFromCommands(ruled, "Carol"));
        assertTrue(ConfigManager.protectedFromCommands(ruled, "Alice"));
    }

    @Test
    public void editorRequiresServerIdentityAndCommandPermissionAndRechecksOnRevocation() throws IOException {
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
        assertEquals(Collections.singleton(section.address()), denied.protectedFiles);
        assertNull(denied.document);
        assertNull(denied.choices);
        assertNull(denied.labels);
    }

    @Test
    public void commandsHideKeysChoicesAndDefaultsAndSkipProtectedReloads() throws IOException {
        ConfigManager.registerProtectionConfig();
        ConfigManager.get("core", "protected").set("allowedNicknames", "[\"test\"]");
        ConfigurationSection hidden = new ConfigurationSection("commands", "hidden")
                .add("secretFlag", true).add("privateKey", "secretDefault");
        ConfigurationSection visible = new ConfigurationSection("commands").add("visible", true);
        ConfigManager.register(hidden, true);
        ConfigManager.register(visible);
        Operator op = new Operator();
        ConfigCommand command = new ConfigCommand();
        String address = hidden.address();
        for (String action : new String[]{"get " + address + ".secretFlag", "set " + address + ".secretFlag false",
                "reset " + address + ".privateKey", "reset " + address + ".privateKey"}) {
            CommandException failure = assertThrows(CommandException.class,
                    () -> command.processCommand(op, action.split(" ")));
            assertArrayEquals(new Object[]{ConfigEditor.PROTECTED}, failure.getErrorOjbects());
        }
        assertEquals("", op.output.toString());
        for (String action : new String[]{"get", "set", "reset"}) {
            assertTrue(command.addTabCompletionOptions(op, new String[]{action, address + "."}).isEmpty());
            assertTrue(command.addTabCompletionOptions(op, new String[]{action, "spark108.commands.h"}).isEmpty());
        }
        assertTrue(command.addTabCompletionOptions(op, new String[]{"set", address + ".secretFlag", ""}).isEmpty());
        assertEquals(Collections.singletonList(address),
                command.addTabCompletionOptions(op, new String[]{"list", "spark108.commands.h"}));
        assertEquals(Collections.singletonList(visible.address() + ".visible"),
                command.addTabCompletionOptions(op, new String[]{"get", visible.address() + "."}));
        command.processCommand(op, new String[]{"list", "spark108.commands"});
        assertTrue(op.output.toString().contains("hidden — Защищено"));
        op.output.setLength(0);
        command.processCommand(op, new String[]{"list", address});
        assertTrue(op.output.toString().contains(ConfigEditor.PROTECTED));
        assertFalse(op.output.toString().contains("secret"));
        assertFalse(op.output.toString().contains("privateKey"));

        Files.write(config.resolve("spark108/commands/hidden.json5"), "{secretFlag:false}".getBytes(StandardCharsets.UTF_8));
        Files.write(config.resolve("spark108/commands/config.json5"), "{visible:false}".getBytes(StandardCharsets.UTF_8));
        command.processCommand(op, new String[]{"reload"});
        assertEquals(0, hidden.revision());
        assertTrue(hidden.get("secretFlag", Boolean.class));
        assertEquals(1, visible.revision());
        assertFalse(visible.get("visible", Boolean.class));
    }

    private static final class Operator implements ICommandSender {
        final StringBuilder output = new StringBuilder();

        @Override public String getCommandSenderName() { return "test"; }
        @Override public IChatComponent func_145748_c_() { return new ChatComponentText("test"); }
        @Override public void addChatMessage(IChatComponent text) { output.append(text.getUnformattedText()); }
        @Override public boolean canCommandSenderUseCommand(int level, String name) { return true; }
        @Override public ChunkCoordinates getPlayerCoordinates() { return new ChunkCoordinates(0, 0, 0); }
        @Override public World getEntityWorld() { return null; }
    }
}
