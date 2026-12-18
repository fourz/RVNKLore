package org.fourz.RVNKLore.discovery;

import org.fourz.RVNKLore.lore.LoreEntry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** #2610: every discovery trigger requires an approved entry; #1649 adds ITEM_ACQUIRE. */
class DiscoveryApprovalGateTest {

    @Test
    void onlyAnApprovedEntryIsDiscoverable() {
        LoreEntry e = new LoreEntry();
        assertFalse(DiscoveryManager.isDiscoverable(e), "a new entry is PENDING");
        e.setApproved(true);
        assertTrue(DiscoveryManager.isDiscoverable(e), "approval takes effect at once, no restart");
        e.setApprovalStatus("REJECTED");
        assertFalse(DiscoveryManager.isDiscoverable(e));
        assertFalse(DiscoveryManager.isDiscoverable(null));
    }

    @Test
    void itemAcquireFitsTheTriggerColumn() {
        DiscoveryTriggerType t = DiscoveryTriggerType.valueOf("ITEM_ACQUIRE");
        assertTrue(t.name().length() <= 30, "lore_discovery.trigger_type is VARCHAR(30)");
    }
}
