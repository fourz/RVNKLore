package org.fourz.RVNKLore.integration.griefprevention;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** #2718: every reader takes the claim_ids the faction commands write. */
class ClaimIdsTest {

    @Test
    void readsTheCommaListTheCommandsWrite() {
        assertEquals(List.of(12L, 40L, 7L), List.copyOf(ClaimIds.of("12,40, 7", null)));
    }

    @Test
    void legacySingleClaimIdStillCounts() {
        assertEquals(Set.of(5L), ClaimIds.of(null, "5"));
        assertEquals(Set.of(5L, 9L), ClaimIds.of("9", "5"));
    }

    @Test
    void badPartsAreSkippedNotFatal() {
        assertEquals(Set.of(3L), ClaimIds.of("x, 3,,", "nope"));
        assertTrue(ClaimIds.of(null, null).isEmpty());
        assertTrue(ClaimIds.of("", " ").isEmpty());
    }
}
