package org.fourz.RVNKLore.handler.event;

import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** #2546: a repeatable quest boss tagged rvnk_no_lore makes no "Wither Slain" entry or broadcast. */
class BossKillLoreHandlerTest {

    @Test
    void untaggedBossesAreRecorded() {
        assertTrue(BossKillLoreHandler.records(EntityType.WITHER, Set.of()));
        assertTrue(BossKillLoreHandler.records(EntityType.ENDER_DRAGON, Set.of("other")));
        assertTrue(BossKillLoreHandler.records(EntityType.WITHER, null));
    }

    @Test
    void taggedBossesAndNonBossesAreNot() {
        assertFalse(BossKillLoreHandler.records(EntityType.WITHER, Set.of(BossKillLoreHandler.NO_LORE_TAG, "sb_frozen")));
        assertFalse(BossKillLoreHandler.records(EntityType.ZOMBIE, Set.of()));
    }
}
