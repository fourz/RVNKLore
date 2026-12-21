package org.fourz.RVNKLore.command;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** #2719 helpers for /lore here. */
class LoreHereSubCommandTest {

    @Test
    void distanceToClaimIsZeroInsideAndEdgeDistanceOutside() {
        assertEquals(0.0, LoreHereSubCommand.distanceToClaim(0, 0, 10, 10, 5, 5));
        assertEquals(0.0, LoreHereSubCommand.distanceToClaim(0, 0, 10, 10, 10, 0), "edge counts as inside");
        assertEquals(5.0, LoreHereSubCommand.distanceToClaim(0, 0, 10, 10, 15, 5));
        assertEquals(5.0, LoreHereSubCommand.distanceToClaim(0, 0, 10, 10, 13, 14), "corner: 3-4-5");
        assertEquals(5.0, LoreHereSubCommand.distanceToClaim(-20, -20, -10, -10, -5, -15), "negative coordinates");
    }

    @Test
    void trustNamesReadable() {
        UUID u = UUID.fromString("94c37976-5134-40b0-9e03-722ae6664fea");
        assertEquals("wizardofire", LoreHereSubCommand.trustName(u.toString(), id -> "wizardofire"));
        assertEquals(u.toString(), LoreHereSubCommand.trustName(u.toString(), id -> null), "unknown name keeps the id");
        assertEquals("everyone", LoreHereSubCommand.trustName("public", id -> "x"));
        assertEquals("permission town.member", LoreHereSubCommand.trustName("[town.member]", id -> "x"));
    }
}
