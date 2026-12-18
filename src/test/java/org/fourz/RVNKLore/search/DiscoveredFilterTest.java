package org.fourz.RVNKLore.search;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** #2686: --discovered / --undiscovered filter on the searching player's discoveries, not on approval. */
class DiscoveredFilterTest {

    @Test
    void noFilterMatchesEverything() {
        assertTrue(LoreSearchService.matchesDiscovered("a", null, null));
        assertTrue(LoreSearchService.matchesDiscovered("a", null, Set.of()));
    }

    @Test
    void discoveredMatchesOnlyThePlayersIds() {
        Set<String> ids = Set.of("a", "b");
        assertTrue(LoreSearchService.matchesDiscovered("a", true, ids));
        assertFalse(LoreSearchService.matchesDiscovered("c", true, ids));
    }

    @Test
    void undiscoveredIsTheComplement() {
        Set<String> ids = Set.of("a");
        assertFalse(LoreSearchService.matchesDiscovered("a", false, ids));
        assertTrue(LoreSearchService.matchesDiscovered("c", false, ids));
    }

    @Test
    void aFilterWithoutAPlayerMatchesNothing() {
        assertFalse(LoreSearchService.matchesDiscovered("a", true, null));
        assertFalse(LoreSearchService.matchesDiscovered("a", false, null));
    }

    @Test
    void criteriaCarryTheIds() {
        SearchCriteria c = new SearchCriteria.Builder().discovered(true).discoveredEntryIds(java.util.List.of("x")).build();
        assertTrue(c.hasDiscoveredFilter());
        assertEquals(Set.of("x"), c.getDiscoveredEntryIds());
        assertNull(new SearchCriteria.Builder().build().getDiscoveredEntryIds());
    }
}
