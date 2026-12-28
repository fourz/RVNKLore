package org.fourz.RVNKLore.wrapped;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #2871: the snapshot table on SQLite - taken once, the join book given once. */
class WrappedStoreTest {

    private static final String SEASON = "2026-12-31T23:59";
    private static final UUID A = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID B = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");

    @TempDir
    Path dir;

    private WrappedStore store;

    @BeforeEach
    void setUp() throws Exception {
        String url = "jdbc:sqlite:" + dir.resolve("lore.db");
        store = new WrappedStore(() -> DriverManager.getConnection(url), "rvnklore_wrapped_snapshot");
        store.ensureTable();
    }

    private void saveTwo(long takenAt) throws Exception {
        Map<String, String> rows = new LinkedHashMap<>();
        rows.put(A.toString(), "{\"mined\":1}");
        rows.put(B.toString(), "{\"mined\":2}");
        store.save(SEASON, rows, "{\"players\":2}", takenAt);
    }

    @Test
    void notTakenUntilSaved() throws Exception {
        assertFalse(store.isTaken(SEASON));
        saveTwo(1000L);
        assertTrue(store.isTaken(SEASON));
        assertFalse(store.isTaken("2027-12-31T23:59"));
        WrappedStore.Status st = store.status(SEASON);
        assertEquals(2, st.players());
        assertEquals(0, st.given());
        assertEquals(1000L, st.takenAt());
        assertEquals("{\"players\":2}", store.load(SEASON, WrappedStore.SERVER_KEY).orElseThrow().json());
    }

    @Test
    void joinBookIsGivenOnce() throws Exception {
        saveTwo(1000L);
        assertTrue(store.claimGive(SEASON, A, 5000L));
        assertFalse(store.claimGive(SEASON, A, 6000L), "second join gives nothing");
        assertEquals(5000L, store.load(SEASON, A.toString()).orElseThrow().givenAt());
        assertEquals(1, store.status(SEASON).given());
    }

    @Test
    void aPlayerWithoutARowGetsNothing() throws Exception {
        saveTwo(1000L);
        assertFalse(store.claimGive(SEASON, UUID.randomUUID(), 5000L));
        assertFalse(store.claimGive("other-season", A, 5000L));
    }

    @Test
    void retakeKeepsGivenAndReplacesNumbers() throws Exception {
        saveTwo(1000L);
        store.claimGive(SEASON, A, 5000L);
        Map<String, String> rows = new LinkedHashMap<>();
        rows.put(A.toString(), "{\"mined\":10}");
        store.save(SEASON, rows, "{\"players\":1}", 2000L);
        WrappedStore.Row a = store.load(SEASON, A.toString()).orElseThrow();
        assertEquals("{\"mined\":10}", a.json());
        assertEquals(5000L, a.givenAt());
        assertTrue(store.load(SEASON, B.toString()).isEmpty());
        assertEquals(2000L, store.status(SEASON).takenAt());
    }

    @Test
    void resetLetsTheJoinBookBeGivenAgain() throws Exception {
        saveTwo(1000L);
        store.claimGive(SEASON, A, 5000L);
        store.claimGive(SEASON, B, 5000L);
        assertEquals(1, store.resetGiven(SEASON, A));
        assertTrue(store.claimGive(SEASON, A, 7000L));
        assertEquals(2, store.resetGiven(SEASON, null));
        assertEquals(0, store.status(SEASON).given());
    }

    @Test
    void ddlIsPlainSql() {
        String ddl = WrappedStore.ddl("rvnklore_wrapped_snapshot");
        assertTrue(ddl.startsWith("CREATE TABLE IF NOT EXISTS rvnklore_wrapped_snapshot ("));
        assertTrue(ddl.contains("PRIMARY KEY (season, player_uuid)"));
        assertFalse(ddl.contains("AUTO_INCREMENT"));
    }
}
