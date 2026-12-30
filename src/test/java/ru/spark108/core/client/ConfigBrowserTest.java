package ru.spark108.core.client;

import com.google.gson.JsonPrimitive;
import org.junit.Test;
import ru.spark108.core.ConfigEditor;
import ru.spark108.core.ConfigurationSection;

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
