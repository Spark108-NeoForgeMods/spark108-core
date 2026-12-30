package ru.spark108.core.client;

import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;
import ru.spark108.core.ConfigEditor;
import ru.spark108.core.ConfigurationSection;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

public class ConfigBrowserTest {
    @Test
    void protectedRowsNeverRequestAFileAndRevocationClearsAnOpenEditor() {
        String address = "spark108.example.config";
        String protectedId = "spark108.example.restricted";
        ConfigBrowser browser = new ConfigBrowser(Map.of(address, "Example", protectedId, "Example"),
                Map.of(address, new ConfigurationSection.Display("Название", "Описание файла")), Set.of(protectedId));
        assertNull(browser.open(protectedId));
        assertFalse(browser.pending);
        assertFalse(browser.loaded());
        browser.filter("описание");
        assertEquals(1, browser.files.size());
        assertEquals("Название", browser.files.getFirst().title);
        assertTrue(browser.files.getFirst().tooltip().contains("Описание файла"));
        assertTrue(browser.files.getFirst().tooltip().contains("Example"));
        assertNotNull(browser.open(address));
        ConfigEditor.Response file = new ConfigEditor.Response();
        file.document = "{\"flag\":true}";
        file.choices = Map.of("flag", Arrays.asList(new JsonPrimitive(true), new JsonPrimitive(false)));
        file.labels = Map.of("flag", new ConfigurationSection.Display("Показывать", "Описание поля"));
        browser.receive(file);
        assertEquals("Показывать", browser.fields.getFirst().title);
        assertTrue(browser.fields.getFirst().tooltip().contains("flag"));
        assertTrue(browser.fields.getFirst().tooltip().contains("Описание поля"));
        browser.edit("flag");
        browser.cycle();
        browser.save();
        ConfigEditor.Response denied = new ConfigEditor.Response();
        denied.error = ConfigEditor.PROTECTED;
        denied.protectedFiles = Set.of(address);
        browser.receive(denied);
        assertTrue(browser.isProtected(address));
        assertFalse(browser.pending);
        assertFalse(browser.loaded());
        assertFalse(browser.editing());
        assertFalse(browser.dirty());
        assertTrue(browser.draft.isEmpty());
        assertTrue(browser.fields.isEmpty());
        assertTrue(browser.choices.isEmpty());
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
    public void keepsRejectedDraftAndSwitchesBetweenFieldAndDocument() {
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
        assertTrue(browser.draft.contains("\"extra\":\"\\u00a7a\""));
        assertFalse(browser.dirty());
    }
}
