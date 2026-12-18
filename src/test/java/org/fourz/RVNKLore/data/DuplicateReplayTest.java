package org.fourz.RVNKLore.data;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** #2105 duplicate-key replay and #2100 approval status at insert. */
class DuplicateReplayTest {

    @Test
    void duplicateKeysAreRecognised() {
        assertTrue(FallbackWriteLog.isDuplicateKey(new SQLIntegrityConstraintViolationException(
                "Duplicate entry 'grotsnouts_last_stand-QUEST' for key 'uq_rvnklore_lore_entry_name_type'", "23000", 1062)));
        assertTrue(FallbackWriteLog.isDuplicateKey(new SQLException("x", "23505")));
        assertTrue(FallbackWriteLog.isDuplicateKey(new SQLException("[SQLITE_CONSTRAINT_UNIQUE] UNIQUE constraint failed: lore_entry.name")));
        assertTrue(FallbackWriteLog.isDuplicateKey(new RuntimeException("wrapped", new SQLException("y", "23000", 1062))));
    }

    @Test
    void foreignKeyAndOtherFailuresAreNotDuplicates() {
        assertFalse(FallbackWriteLog.isDuplicateKey(new SQLIntegrityConstraintViolationException(
                "Cannot add or update a child row: a foreign key constraint fails", "23000", 1452)));
        assertFalse(FallbackWriteLog.isDuplicateKey(new SQLException("Communications link failure", "08S01")));
        assertFalse(FallbackWriteLog.isDuplicateKey(null));
    }

    private static FallbackWriteLog.JournalEntry submission(String entryId) {
        List<FallbackWriteLog.Bind> binds = new ArrayList<>();
        binds.add(new FallbackWriteLog.Bind(1, "setString", entryId));
        binds.add(new FallbackWriteLog.Bind(2, "setString", "Server"));
        return new FallbackWriteLog.JournalEntry(
                "INSERT INTO rvnklore_lore_submission (entry_id, submitter_uuid) VALUES (?, ?)",
                binds, List.of("entry_id", "submitter_uuid"), "rvnklore_lore_submission");
    }

    @Test
    void aDependentFollowsItsParentToTheExistingId() {
        FallbackWriteLog.JournalEntry child = submission("828dd0cf");
        String key = child.parentRefs().get(0);
        assertTrue(key.endsWith("#828dd0cf"), key);

        assertTrue(child.remapRefs(Map.of(key, "9208c30a")));
        assertEquals("9208c30a", child.binds.get(0).value);
        assertEquals("Server", child.binds.get(1).value, "other binds are untouched");
        assertTrue(child.toJson().toString().contains("9208c30a"), "the persisted journal keeps the new id");
    }

    @Test
    void anUnrelatedDependentIsNotChanged() {
        FallbackWriteLog.JournalEntry child = submission("80c3956e");
        assertFalse(child.remapRefs(Map.of("lore_entry#828dd0cf", "9208c30a")));
        assertFalse(child.remapRefs(Map.of()));
        assertEquals("80c3956e", child.binds.get(0).value);
    }

    @Test
    void approvalStatusIsWrittenAtInsert() {
        assertEquals("APPROVED", LoreEntryRepository.approvalStatusForInsert("APPROVED"));
        assertEquals("APPROVED", LoreEntryRepository.approvalStatusForInsert(" approved "));
        assertEquals("REJECTED", LoreEntryRepository.approvalStatusForInsert("REJECTED"));
        assertEquals("PENDING", LoreEntryRepository.approvalStatusForInsert("PENDING"));
        assertEquals("PENDING", LoreEntryRepository.approvalStatusForInsert(null));
        assertEquals("PENDING", LoreEntryRepository.approvalStatusForInsert("weird"));
    }
}
