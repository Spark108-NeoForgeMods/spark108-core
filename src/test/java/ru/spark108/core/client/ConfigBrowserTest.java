package ru.spark108.core.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.Test;
import ru.spark108.core.ConfigEditor;
import ru.spark108.core.ConfigManager;
import ru.spark108.core.ConfigurationSection;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class ConfigBrowserTest {
    @Test
    public void labelsKeepTheOriginalAddressAndLockedFilesNeverRequestValues() {
        String address = "spark108.portal.config";
        String locked = "spark108.portal.private";
        Map<String, String> names = new LinkedHashMap<>();
        names.put(address, "Portal");
        names.put(locked, "Portal");
        ConfigBrowser browser = new ConfigBrowser(names,
                Collections.singletonMap(address, new ConfigurationSection.Display("Портал", "Настройки мира")),
                Collections.singleton(locked));
        assertNull(browser.open(locked));
        assertFalse(browser.pending);
        assertFalse(browser.loaded());
        browser.filter("мира");
        assertEquals(1, browser.files.size());
        ConfigBrowser.Row row = browser.files.get(0);
        assertEquals("Портал", row.title);
        assertTrue(row.tooltip().contains("Portal"));
        assertTrue(row.tooltip().contains("Настройки мира"));
        assertTrue(browser.open(row.id).contains(address));
        ConfigEditor.Response file = new ConfigEditor.Response();
        file.address = address;
        file.document = "{\"flag\":true}";
        file.labels = Collections.singletonMap("flag", new ConfigurationSection.Display("Включено", "Описание поля"));
        file.choices = Collections.singletonMap("flag", Arrays.asList(new JsonPrimitive(true), new JsonPrimitive(false)));
        browser.receive(file);
        assertEquals("Включено", browser.fields.get(0).title);
        browser.edit("flag");
        assertTrue(browser.currentField.tooltip().contains("Описание поля"));
        assertTrue(browser.currentField.tooltip().contains("flag"));
        browser.cycle();
        assertTrue(browser.save().contains("\"key\":\"flag\""));
        ConfigEditor.Response denied = new ConfigEditor.Response();
        denied.address = address;
        denied.error = ConfigEditor.PROTECTED;
        denied.protectedFiles = Collections.singleton(address);
        browser.receive(denied);
        assertTrue(browser.isProtected(address));
        assertFalse(browser.loaded());
        assertFalse(browser.editing());
        assertFalse(browser.pending);
        assertTrue(browser.fields.isEmpty());
        assertTrue(browser.choices.isEmpty());
        assertEquals("", browser.draft);
        assertNull(browser.open(address));
    }

    @Test
    public void showsOneRowPerFileAndFiltersByNameIdOrFile() {
        Map<String, String> catalog = new LinkedHashMap<>();
        catalog.put("spark108.portal.phrase", "Дракон");
        catalog.put("spark108.portal.config", "Дракон");
        catalog.put("second.portal.config", "Дракон");
        ConfigBrowser browser = new ConfigBrowser(catalog);
        assertEquals(3, browser.files.size());
        assertEquals("Дракон", browser.files.get(0).title);
        assertEquals("config.json5", browser.files.get(0).detail);
        assertEquals("config.json5  [second]", browser.files.get(1).detail);
        assertEquals("phrase.json5", browser.files.get(2).detail);
        browser.filter(" PHRASE.json5 ");
        assertEquals(1, browser.files.size());
        browser.filter("драк");
        assertEquals(3, browser.files.size());
        browser.filter("PORTAL");
        assertEquals(3, browser.files.size());
    }

    @Test
    public void keepsRejectedDraftAndSwitchesBetweenFieldAndDocument() throws IOException {
        ConfigEditor.Response file = new ConfigEditor.Response();
        file.address = "spark108.portal.config";
        file.document = "// Комментарий\n{text:'Привет', flag:true, \"extra\":\"§a\",}";
        file.choices = new LinkedHashMap<>();
        file.choices.put("text", Collections.emptyList());
        file.choices.put("flag", Arrays.asList(new JsonPrimitive(true), new JsonPrimitive(false)));
        ConfigBrowser browser = new ConfigBrowser(Collections.singletonMap(file.address, "Portal"));
        browser.open(file.address);
        browser.receive(file);
        assertEquals(2, browser.fields.size());
        browser.edit("flag");
        browser.cycle();
        assertEquals("false", browser.draft);
        browser.save();
        browser.fail("Ошибка");
        assertTrue(browser.dirty());
        assertEquals("false", browser.draft);
        browser.cancel();
        browser.edit("text");
        assertEquals("Привет", browser.draft);
        browser.cancel();
        browser.edit(null);
        assertTrue(browser.raw);
        assertTrue(browser.draft.contains("// Комментарий"));
        assertTrue(browser.draft.contains("\\u00a7a"));
        assertEquals("§a", ConfigManager.parseJson5(browser.draft).get("extra").getAsString());
        assertFalse(browser.dirty());
    }

    private static ConfigEditor.Response searchResult(String query, String modId, String address) {
        ConfigEditor.Response result = new ConfigEditor.Response();
        result.query = query;
        result.modId = modId;
        result.matches = Collections.singleton(address);
        result.protectedFiles = Collections.emptySet();
        return result;
    }

    @Test
    public void selectsUniqueModsAndCombinesLocalNamesWithCurrentSearchResults() {
        String local = "spark108.portal.trade";
        String remote = "custom.portal.options";
        String locked = "spark108.portal.trade_private";
        String other = "spark108.market.common";
        Map<String, String> catalog = new LinkedHashMap<>();
        catalog.put(local, "Дракон");
        catalog.put(remote, "Дракон");
        catalog.put(locked, "Дракон");
        catalog.put(other, "Магазин");
        ConfigBrowser browser = new ConfigBrowser(catalog, null, Collections.singleton(locked));
        browser.enableSearch(true);
        assertEquals(3, browser.mods.size());
        assertEquals("", browser.mods.get(0).id);
        assertEquals("Все моды", browser.mod().title);
        assertEquals(4, browser.files.size());
        browser.selectMod("portal");
        assertEquals("Дракон", browser.mod().title);
        assertEquals("portal", browser.mod().detail);
        assertEquals(3, browser.files.size());
        assertTrue(browser.isProtected(locked));
        browser.filter(" TrAde ");
        assertEquals(1, browser.files.size());
        assertEquals(local, browser.files.get(0).id);
        assertFalse(browser.receiveSearch(searchResult("old", "portal", remote)));
        assertFalse(browser.receiveSearch(searchResult("trade", "", remote)));
        assertEquals(1, browser.files.size());
        ConfigEditor.Response latest = searchResult("trade", "portal", remote);
        latest.protectedFiles = Collections.singleton(locked);
        assertTrue(browser.receiveSearch(latest));
        assertEquals(2, browser.files.size());
        assertTrue(browser.files.stream().anyMatch(row -> row.id.equals(local)));
        assertTrue(browser.files.stream().anyMatch(row -> row.id.equals(remote)));
        browser.selectMod("");
        browser.filter("  ДРАК ");
        assertEquals(2, browser.files.size());
        assertFalse(browser.files.stream().anyMatch(row -> row.id.equals(locked)));
        browser.filter("   ");
        assertEquals(4, browser.files.size());
    }

    @Test
    public void searchRefreshesOnlySelectedModPermissionsAndClosesRevokedDrafts() {
        ConfigEditor.Response file = playersFile();
        String other = "spark108.other.restricted";
        Map<String, String> catalog = new LinkedHashMap<>();
        catalog.put(file.address, "Welcome");
        catalog.put(other, "Other");
        ConfigBrowser browser = new ConfigBrowser(catalog, null, catalog.keySet());
        browser.enableSearch(true);
        browser.selectMod("welcome");
        browser.filter("alice");
        assertTrue(browser.files.isEmpty());
        assertTrue(browser.receiveSearch(searchResult("alice", "welcome", file.address)));
        assertFalse(browser.isProtected(file.address));
        assertTrue(browser.isProtected(other));
        assertEquals(file.address, browser.files.get(0).id);
        assertNotNull(browser.open(file.address));
        browser.receive(file);
        browser.edit("players");
        browser.edit("0");
        browser.edit("name");
        browser.setDraft("Изменение");
        assertTrue(browser.dirty());

        browser.filter("bob");
        ConfigEditor.Response revoked = searchResult("bob", "welcome", file.address);
        revoked.matches = Collections.emptySet();
        revoked.protectedFiles = Collections.singleton(file.address);
        assertTrue(browser.receiveSearch(revoked));
        assertTrue(browser.isProtected(file.address));
        assertTrue(browser.isProtected(other));
        assertFalse(browser.loaded());
        assertFalse(browser.nested());
        assertFalse(browser.editing());
        assertTrue(browser.draft.isEmpty());
        assertTrue(browser.fields.isEmpty());
        assertTrue(browser.files.isEmpty());
    }

    @Test
    public void searchHighlightsOnlyMatchingBranchesDownToTheNestedValue() {
        ConfigEditor.Response file = playersFile();
        ConfigBrowser browser = new ConfigBrowser(Collections.singletonMap(file.address, "Welcome"));
        browser.enableSearch(true);
        browser.filter("  GeM ");
        assertTrue(browser.receiveSearch(searchResult("gem", "", file.address)));
        browser.open(file.address);
        browser.receive(file);
        assertTrue(browser.matches("players"));
        browser.edit("players");
        assertTrue(browser.matches("0"));
        assertFalse(browser.matches("1"));
        browser.edit("0");
        assertTrue(browser.matches("rewards"));
        assertFalse(browser.matches("name"));
        browser.edit("rewards");
        assertTrue(browser.matches("0"));
        browser.edit("0");
        assertTrue(browser.matches("id"));
        assertFalse(browser.matches("amount"));
        browser.filter("AMOUNT");
        assertTrue(browser.matches("amount"));
        assertFalse(browser.matches("id"));
        assertEquals(1, browser.firstMatch());
        browser.filter("");
        assertFalse(browser.matches("amount"));
        assertEquals(-1, browser.firstMatch());
        browser.up();
        browser.up();
        browser.up();
        browser.filter("Bob");
        assertEquals(1, browser.firstMatch());
        browser.filter("1");
        assertFalse(browser.matches("1"));
        assertEquals(-1, browser.firstMatch());
    }

    private static ConfigEditor.Response playersFile() {
        ConfigEditor.Response file = new ConfigEditor.Response();
        file.address = "spark108.welcome.first_players";
        file.document = "// Первая награда\n{enabled:true,\n// Список игроков\n"
                + "players:[{name:'Alice',rewarded:false,'tag.x/~y':'Новичок',"
                + "rewards:[/* Подарок */{id:'gem',amount:3}]},"
                + "{name:'Bob',rewards:[]}],note:'Привет'}";
        file.choices = Collections.singletonMap("players", Collections.emptyList());
        file.labels = Collections.singletonMap("players", new ConfigurationSection.Display("Список игроков", ""));
        return file;
    }

    private static ConfigBrowser openPlayers(ConfigEditor.Response file) {
        ConfigBrowser browser = new ConfigBrowser(Collections.singletonMap(file.address, "Welcome"));
        browser.open(file.address);
        browser.receive(file);
        browser.edit("players");
        assertFalse(browser.editing());
        assertEquals(2, browser.fields.size());
        assertEquals("0", browser.fields.get(0).id);
        assertEquals("1", browser.fields.get(1).id);
        return browser;
    }

    @Test
    public void savingANestedMatchRechecksHighlightsAndRestartsSearch() {
        ConfigEditor.Response file = playersFile();
        ConfigBrowser browser = openPlayers(file);
        browser.enableSearch(true);
        browser.filter("alice");
        assertTrue(browser.receiveSearch(searchResult("alice", "", file.address)));
        assertFalse(browser.searching());
        browser.edit("0");
        assertTrue(browser.matches("name"));
        browser.edit("name");
        browser.setDraft("Carol");
        browser.save();
        file.document = file.document.replace("Alice", "Carol");
        browser.receive(file);
        assertTrue(browser.searching());
        assertFalse(browser.matches("name"));
        browser.up();
        assertFalse(browser.matches("0"));
    }

    @Test
    public void replacingAnUntypedArrayWithANumberReturnsToTheRootFieldList() {
        ConfigEditor.Response file = playersFile();
        ConfigBrowser browser = openPlayers(file);
        browser.edit(null);
        browser.setDraft("42");
        browser.save();
        file.document = "{players:42}";
        browser.receive(file);
        assertFalse(browser.nested());
        assertFalse(browser.editing());
        assertEquals(1, browser.fields.size());
        assertEquals("players", browser.fields.get(0).id);
        assertEquals("42", browser.fields.get(0).detail);
    }

    @Test
    public void formatsPlayersAndWholeDocumentWithoutSendingLineNumbers() throws IOException {
        ConfigEditor.Response file = playersFile();
        ConfigBrowser browser = openPlayers(file);
        browser.edit(null);
        assertTrue(browser.raw);
        assertFalse(browser.dirty());
        assertFormattedPlayers(browser.draft);
        assertFalse(browser.draft.contains("Первая награда"));
        assertFalse(browser.draft.contains("enabled"));
        assertFalse(browser.draft.contains("note"));
        JsonObject fieldRequest = ConfigManager.parseJson5(browser.save());
        assertTrue(fieldRequest.get("key").isJsonPrimitive());
        assertEquals("players", fieldRequest.get("key").getAsString());
        assertEquals(browser.draft, fieldRequest.get("json").getAsString());
        JsonObject wrapped = ConfigManager.parseJson5("{players:\n" + browser.draft + "\n}");
        assertEquals(file.values().get("players"), wrapped.get("players"));

        browser.receive(file);
        assertTrue(browser.raw);
        assertFalse(browser.draft.contains("enabled"));
        browser.cancel();
        assertEquals("0", browser.fields.get(0).id);
        browser.up();
        assertEquals("players", browser.fields.get(0).id);
        browser.edit(null);
        assertTrue(browser.raw);
        assertFalse(browser.dirty());
        assertTrue(browser.draft.contains("// Первая награда"));
        assertFormattedPlayers(browser.draft);
        assertEquals(file.values(), ConfigManager.parseJson5(browser.draft));
        assertEquals(browser.draft, ConfigManager.parseJson5(browser.save()).get("json").getAsString());
    }

    private static String saveNested(ConfigBrowser browser, String... path) throws IOException {
        JsonObject request = ConfigManager.parseJson5(browser.save());
        JsonArray key = request.getAsJsonArray("key");
        assertEquals(path.length, key.size());
        for (int i = 0; i < path.length; i++) {
            assertTrue(key.get(i).getAsJsonPrimitive().isString());
            assertEquals(path[i], key.get(i).getAsString());
        }
        return request.get("json").getAsString();
    }

    @Test
    public void savesNestedPrimitivesAtTheirOwnPathAndClearsItWhenOpeningAnotherFile() throws IOException {
        ConfigEditor.Response file = playersFile();
        ConfigBrowser browser = openPlayers(file);
        browser.edit("0");
        browser.edit("rewarded");
        assertEquals("false", browser.draft);
        browser.cycle();
        assertEquals("true", saveNested(browser, "players", "0", "rewarded"));
        file.document = file.document.replace("rewarded:false", "rewarded:true");
        browser.receive(file);
        assertFalse(browser.editing());
        assertTrue(browser.fields.stream().anyMatch(row -> row.id.equals("tag.x/~y")));
        browser.edit("tag.x/~y");
        assertEquals("Новичок", browser.draft);
        browser.setDraft("Игрок \"А\"");
        String text = saveNested(browser, "players", "0", "tag.x/~y");
        assertEquals("Игрок \"А\"", ConfigManager.parseJson5("{value:" + text + "}").get("value").getAsString());
        file.document = file.document.replace("Новичок", "Игрок \"А\"");
        browser.receive(file);
        browser.edit("rewards");
        browser.edit("0");
        browser.edit("amount");
        assertEquals("3", browser.draft);
        browser.setDraft("8");
        assertEquals("8", saveNested(browser, "players", "0", "rewards", "0", "amount"));
        file.document = file.document.replace("amount:3", "amount:8");
        browser.receive(file);
        assertFalse(browser.editing());
        browser.edit("amount");
        assertEquals("8", browser.draft);

        ConfigEditor.Response other = playersFile();
        other.address = "spark108.welcome.other";
        browser.open(other.address);
        browser.receive(other);
        assertFalse(browser.editing());
        assertEquals("players", browser.fields.get(0).id);
    }

    @Test
    public void editsNestedArrayAndObjectAsJson5AndReturnsToTheirLists() throws IOException {
        ConfigEditor.Response file = playersFile();
        ConfigBrowser browser = openPlayers(file);
        browser.edit("0");
        browser.edit("rewards");
        browser.edit(null);
        assertTrue(browser.raw);
        assertTrue(browser.draft.contains("/* Подарок */"));
        assertFalse(browser.draft.contains("Alice"));
        browser.setDraft("[/* Подарок */{id:'gem',amount:5,},]");
        assertEquals(browser.draft, saveNested(browser, "players", "0", "rewards"));
        file.document = file.document.replace("amount:3", "amount:5");
        browser.receive(file);
        assertTrue(browser.raw);
        assertEquals(5, ConfigManager.parseJson5("{v:\n" + browser.draft + "\n}").getAsJsonArray("v")
                .get(0).getAsJsonObject().get("amount").getAsInt());
        browser.cancel();
        browser.edit("0");
        browser.edit(null);
        assertEquals("gem", ConfigManager.parseJson5(browser.draft).get("id").getAsString());
        browser.setDraft("{id:'coal',amount:5}");
        assertEquals(browser.draft, saveNested(browser, "players", "0", "rewards", "0"));
        file.document = file.document.replace("gem", "coal");
        browser.receive(file);
        assertTrue(browser.raw);
        assertEquals("coal", ConfigManager.parseJson5(browser.draft).get("id").getAsString());
        browser.cancel();
        assertTrue(browser.fields.stream().anyMatch(row -> row.id.equals("amount")));
        browser.up();
        assertEquals("0", browser.fields.get(0).id);
        browser.up();
        assertTrue(browser.fields.stream().anyMatch(row -> row.id.equals("rewards")));
    }

    private static void assertFormattedPlayers(String text) {
        assertTrue(text.contains("// Список игроков"));
        assertEquals(text.indexOf("// Список игроков"), text.lastIndexOf("// Список игроков"));
        assertTrue(text.contains("/* Подарок */"));
        assertTrue(indent(text, "amount") > indent(text, "name"));
        for (String line : text.split("\n")) {
            assertFalse(line.trim().matches("[0-9]+.*"));
        }
    }

    private static int indent(String text, String key) {
        int index = text.indexOf(key);
        assertTrue(index >= 0);
        int start = text.lastIndexOf('\n', index) + 1;
        int content = start;
        while (content < index && Character.isWhitespace(text.charAt(content))) content++;
        assertTrue(content > start);
        return content - start;
    }
}
