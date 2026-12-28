package org.fourz.RVNKLore.lore.item.collection.progress;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** #2870: the progress store on SQLite. */
class CollectionProgressStoreTest {

    private static final UUID P = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID E1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID E2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID E3 = UUID.fromString("00000000-0000-0000-0000-000000000003");

    @TempDir
    Path dir;

    private CollectionTestDb db;
    private CollectionProgressStore store;
    private int col;

    @BeforeEach
    void setUp() throws Exception {
        db = new CollectionTestDb(dir);
        store = db.store();
        col = db.addCollection("relics");
    }

    @Test
    void severalEntriesInOneCollectionAreAllRecorded() throws Exception {
        // The old writer used item_id 0 for every entry, so the second entry hit the unique key.
        assertTrue(store.recordEntry(P, col, E1));
        assertTrue(store.recordEntry(P, col, E2));
        assertTrue(store.recordEntry(P, col, E3));
        assertEquals(Set.of(E1, E2, E3), store.collectedEntries(P, col));
    }

    @Test
    void recordingTheSameEntryTwiceWritesOneRow() throws Exception {
        assertTrue(store.recordEntry(P, col, E1));
        assertFalse(store.recordEntry(P, col, E1));
        assertEquals(1, db.count("SELECT COUNT(*) FROM player_collection_items"));
    }

    @Test
    void anOldItemIdZeroRowDoesNotBlockNewEntries() throws Exception {
        db.exec("INSERT INTO player_collection_items (player_uuid, collection_id, item_id, entry_uuid) VALUES ('"
                + P + "', " + col + ", 0, '" + E1 + "')");
        assertTrue(store.recordEntry(P, col, E2));
        assertEquals(Set.of(E1, E2), store.collectedEntries(P, col));
    }

    @Test
    void completionIsStampedOnce() throws Exception {
        assertTrue(store.markCompletedOnce(P, "relics", 1000L));
        assertFalse(store.markCompletedOnce(P, "relics", 2000L));
        assertEquals(1000L, store.progressRow(P, "relics").completedAt());
        assertEquals(1.0, store.progressRow(P, "relics").progress());
    }

    @Test
    void saveProgressInsertsThenUpdates() throws Exception {
        store.saveProgress(P, "relics", 0.25, 1L);
        store.saveProgress(P, "relics", 0.5, 2L);
        assertEquals(0.5, store.progressRow(P, "relics").progress());
        assertFalse(store.progressRow(P, "relics").completed());
        assertEquals(1, db.count("SELECT COUNT(*) FROM player_collection_progress"));
    }

    @Test
    void stateKeysAndRewardClaimsAreAddedOnce() throws Exception {
        assertTrue(store.addState(P, "relics", CollectionProgressStore.KEY_UNLOCKED, 1L));
        assertFalse(store.addState(P, "relics", CollectionProgressStore.KEY_UNLOCKED, 2L));
        store.removeState(P, "relics", CollectionProgressStore.KEY_UNLOCKED);
        assertFalse(store.hasState(P, "relics", CollectionProgressStore.KEY_UNLOCKED));

        assertTrue(store.reserveRewardClaim(7, P, 1L));
        assertFalse(store.reserveRewardClaim(7, P, 2L));
        store.releaseRewardClaim(7, P);
        assertTrue(store.reserveRewardClaim(7, P, 3L), "a released claim can be taken again");
    }

    @Test
    void legacyBackfillMarksEarlierCompletionsClaimed() throws Exception {
        store.markCompletedOnce(P, "relics", 5000L);
        store.saveProgress(UUID.randomUUID(), "relics", 0.5, 1L);
        db.exec(CollectionProgressStore.legacyBackfillSql("player_collection_state", "player_collection_progress"));
        assertTrue(store.hasState(P, "relics", CollectionProgressStore.KEY_LEGACY_CLAIMED));
        assertEquals(1, db.count("SELECT COUNT(*) FROM player_collection_state"));
    }

    @Test
    void lockIsATargetedUpdate() throws Exception {
        assertTrue(store.setLocked("relics", true));
        assertEquals(1, db.count("SELECT is_locked FROM collection WHERE collection_id = 'relics'"));
        assertEquals(col, store.collectionDbId("relics"), "the numeric id must not change");
        assertFalse(store.setLocked("nope", true));
    }
}
