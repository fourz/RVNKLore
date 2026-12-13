package org.fourz.RVNKLore.integration.vote;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Vote milestones (#2601): parse, pay on the reaching vote only, once per player. */
class VoteMilestonesTest {

    private static VoteMilestones of(Map<?, ?>... m) {
        return VoteMilestones.parse(List.of(m));
    }

    @Test
    @DisplayName("pays on the vote that reaches the total, never before or after")
    void exactTotal() {
        VoteMilestones m = of(Map.of("id", "votes_10", "total", 10, "item", "Field Notes"));
        assertTrue(m.due(9, Set.of()).isEmpty());
        assertEquals("votes_10", m.due(10, Set.of()).get(0).id());
        assertTrue(m.due(11, Set.of()).isEmpty(), "never back-paid past the total");
    }

    @Test
    @DisplayName("an already-paid milestone does not pay again")
    void oncePerPlayer() {
        VoteMilestones m = of(Map.of("id", "votes_10", "total", 10, "item", "7"));
        assertTrue(m.due(10, Set.of("votes_10")).isEmpty());
    }

    @Test
    @DisplayName("bad entries are skipped and reported; good ones survive")
    void badEntries() {
        VoteMilestones m = of(
                Map.of("id", "Bad Id", "total", 5, "item", "x"),
                Map.of("id", "no_total", "total", "ten", "item", "x"),
                Map.of("id", "zero", "total", 0, "item", "x"),
                Map.of("id", "no_item", "total", 5),
                Map.of("id", "ok", "total", 5, "item", "Relic"),
                Map.of("id", "ok", "total", 6, "item", "Dup"));
        assertEquals(1, m.all().size());
        assertEquals("ok", m.all().get(0).id());
        assertEquals(5, m.errors().size());
    }

    @Test
    @DisplayName("empty or missing config means no milestones")
    void empty() {
        assertTrue(VoteMilestones.parse(null).isEmpty());
        assertTrue(VoteMilestones.parse(List.of()).isEmpty());
        assertTrue(VoteMilestones.none().isEmpty());
    }

    @Test
    @DisplayName("paid list round-trips through its stored string")
    void paidParse() {
        assertEquals(Set.of("a", "b_2"), VoteRewardListener.parsePaid("a, b_2,,"));
        assertTrue(VoteRewardListener.parsePaid(null).isEmpty());
    }
}
