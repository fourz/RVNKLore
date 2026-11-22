package org.fourz.RVNKLore.data;

import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.lore.LoreType;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** #1501: the lore_item insert/upsert writes library book pages to item_properties. */
@DisplayName("Library book item_properties JSON")
class LibraryBookItemPropertiesTest {

    private static LoreEntry entry(List<String> pages) {
        LoreEntry e = new LoreEntry("Arcology by wizardofire", "desc", LoreType.ITEM, "");
        e.addMetadata("material", "WRITTEN_BOOK");
        e.setBookPages(pages);
        return e;
    }

    @Test
    @DisplayName("a 2-page library entry produces item_properties with those 2 pages")
    void twoPages() throws Exception {
        String json = LoreEntryRepository.buildBookItemPropertiesJson(entry(List.of("Page one", "Page \"two\"")));
        assertNotNull(json);
        JSONObject parsed = (JSONObject) new JSONParser().parse(json);
        JSONArray pages = (JSONArray) parsed.get("pages");
        assertEquals(2, pages.size());
        assertEquals("Page one", pages.get(0));
        assertEquals("Page \"two\"", pages.get(1));
        assertEquals(1, parsed.size(), "only the pages key is written");
    }

    @Test
    @DisplayName("an entry with no pages writes no item_properties")
    void noPages() {
        assertNull(LoreEntryRepository.buildBookItemPropertiesJson(entry(null)));
        assertNull(LoreEntryRepository.buildBookItemPropertiesJson(entry(List.of())));
        assertNull(LoreEntryRepository.buildBookItemPropertiesJson(null));
    }
}
