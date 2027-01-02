package ru.spark108.core;

import com.google.gson.JsonElement;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ConfigSearchTest {
    @Test
    public void findsNestedKeysAndDecodedValuesWithoutMatchingJsonSyntax() throws IOException {
        Json5Reader reader = new Json5Reader("{outer:[{SpawnID:'И\\u0413РА'}, 0x1f, true, null]}");
        JsonElement value = reader.readObject().get("outer");
        for (String query : new String[]{"awnid", "игр", "31", "rue", "ull"}) {
            assertTrue(ConfigSearch.matches(value, "/outer", reader.comments, query));
        }
        for (String query : new String[]{"outer", "\\u0413", "0x1f", "{", "[]"}) {
            assertFalse(ConfigSearch.matches(value, "/outer", reader.comments, query));
        }
    }

    @Test
    public void findsOnlyCommentsInsideTheSelectedPointer() throws IOException {
        Json5Reader reader = new Json5Reader("{ /* Верх */ list:[{'a/b~c': 1 /* ЗАМЕТКА */},\n"
                + " /* Второй */ false,\n /* Конец */],\n /* Сосед */ other: 2}");
        JsonElement value = reader.readObject().get("list");
        for (String query : new String[]{"верх", "замет", "второй", "конец"}) {
            assertTrue(ConfigSearch.matches(value, "/list", reader.comments, query));
        }
        assertFalse(ConfigSearch.matches(value, "/list", reader.comments, "сосед"));
        JsonElement item = value.getAsJsonArray().get(0);
        assertTrue(ConfigSearch.matches(item, "/list/0", reader.comments, "заметка"));
        assertFalse(ConfigSearch.matches(item, "/list/0", reader.comments, "второй"));
        assertFalse(ConfigSearch.matches(item, "/list/1", reader.comments, "заметка"));
    }
}
