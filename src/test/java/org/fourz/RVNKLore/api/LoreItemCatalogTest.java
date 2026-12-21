package org.fourz.RVNKLore.api;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #2508/#2509/#2734 against SQLite, with the columns the catalogue reads and a table prefix. */
class LoreItemCatalogTest {

    @TempDir Path dir;
    private LoreItemCatalog catalog;
    private String url;

    private void sql(String... s) throws Exception {
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement()) {
            for (String x : s) st.execute(x);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        url = "jdbc:sqlite:" + dir.resolve("lore.db");
        sql("CREATE TABLE rvnklore_lore_item (id INTEGER PRIMARY KEY, name TEXT, lore_entry_id TEXT, material TEXT,"
                + " item_type TEXT, rarity TEXT, item_properties TEXT, created_by TEXT, created_at TIMESTAMP,"
                + " updated_at TIMESTAMP, is_public TINYINT(1) NOT NULL DEFAULT 0, published_by VARCHAR(64), published_at TIMESTAMP NULL)",
            "CREATE TABLE rvnklore_lore_submission (id INTEGER PRIMARY KEY, entry_id TEXT, content_version INTEGER)",
            "INSERT INTO rvnklore_lore_item VALUES (1, 'The Raven', 'e1', 'WRITTEN_BOOK', 'STANDARD', 'RARE',"
                + " '{\"pages\":[\"§6Once upon\",\"a midnight dreary\"],\"author\":\"Edgar Allan Poe\"}', 'rvnk_api',"
                + " '2026-07-18 10:00:00', '2026-12-20 10:00:00', 0, NULL, NULL)",
            "INSERT INTO rvnklore_lore_item VALUES (2, 'Fisher''s Log', 'e2', 'written_book', 'STANDARD', 'COMMON',"
                + " '{\"pages\":[\"Cod: 3\"]}', 'A Ravenport Fisher', '2026-12-01 10:00:00', '2026-12-01 10:00:00', 0, NULL, NULL)",
            "INSERT INTO rvnklore_lore_item VALUES (3, 'Pumpkin Hat', 'e3', 'CARVED_PUMPKIN', 'STANDARD', 'COMMON',"
                + " '{}', 'Archivist', '2026-10-01 10:00:00', '2026-10-01 10:00:00', 0, NULL, NULL)",
            "INSERT INTO rvnklore_lore_submission VALUES (1, 'e1', 1)",
            "INSERT INTO rvnklore_lore_submission VALUES (2, 'e1', 3)");
        catalog = new LoreItemCatalog(() -> DriverManager.getConnection(url), t -> "rvnklore_" + t);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(Map<String, Object> list) {
        return (List<Map<String, Object>>) list.get("items");
    }

    @Test
    void listsBooksLightByDefault() throws Exception {
        Map<String, Object> out = catalog.list(LoreItemCatalog.Filter.from(Map.of("material", "written_book")));
        assertEquals(2, out.get("total"), "material filter ignores case");
        Map<String, Object> raven = items(out).stream().filter(m -> m.get("id").equals(1)).findFirst().orElseThrow();
        assertEquals("Edgar Allan Poe", raven.get("author"), "item_properties.author wins over created_by");
        assertEquals("rvnk_api", raven.get("createdBy"));
        assertEquals(3, raven.get("version"), "MAX(content_version)");
        assertEquals(2, raven.get("pageCount"));
        assertFalse(raven.containsKey("pages"), "pages only with pages=true");
        assertEquals("A Ravenport Fisher", items(out).stream().filter(m -> m.get("id").equals(2)).findFirst().orElseThrow().get("author"));
        assertNull(items(out).stream().filter(m -> m.get("id").equals(2)).findFirst().orElseThrow().get("version"), "no submission rows");
    }

    @Test
    void searchPagingAndPages() throws Exception {
        Map<String, Object> q = catalog.list(LoreItemCatalog.Filter.from(Map.of("q", "DREARY", "pages", "true")));
        assertEquals(1, q.get("total"), "searches page text");
        assertEquals(List.of("§6Once upon", "a midnight dreary"), items(q).get(0).get("pages"));
        Map<String, Object> page = catalog.list(LoreItemCatalog.Filter.from(Map.of("limit", "1", "offset", "1")));
        assertEquals(3, page.get("total"));
        assertEquals(1, items(page).size());
        assertEquals(500, LoreItemCatalog.Filter.from(Map.of("limit", "99999")).limit(), "limit is capped");
    }

    @Test
    void publishFlagAndFields() throws Exception {
        assertEquals(0, catalog.list(LoreItemCatalog.Filter.from(Map.of("public", "true"))).get("total"), "nothing public by default");
        Map<String, Object> m = catalog.publish(1, true, "staff-uuid", Instant.parse("2026-12-21T12:00:00Z"));
        assertNotNull(m);
        assertEquals(true, m.get("isPublic"));
        assertEquals("staff-uuid", m.get("publishedBy"));
        assertNotNull(m.get("publishedAt"));
        assertEquals(1, catalog.list(LoreItemCatalog.Filter.from(Map.of("public", "true"))).get("total"));
        Map<String, Object> fields = catalog.fields(1);
        assertTrue(fields.containsKey("createdAt") && fields.containsKey("updatedAt") && fields.containsKey("version"));
        assertFalse(fields.containsKey("name"), "fields() adds to an item map, it does not repeat it");
        Map<String, Object> off = catalog.publish(1, false, "staff-uuid", Instant.now());
        assertEquals(false, off.get("isPublic"));
        assertNull(off.get("publishedBy"));
        assertNull(catalog.publish(999, true, "x", Instant.now()), "unknown id");
        assertTrue(catalog.fields(999).isEmpty());
    }
}
