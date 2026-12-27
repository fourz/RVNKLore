package org.fourz.RVNKLore.settlement;

import org.fourz.RVNKLore.settlement.SettlementEnterNotice.Kind;
import org.fourz.RVNKLore.settlement.SettlementEnterNotice.Notice;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.fourz.RVNKLore.settlement.SettlementEnterNotice.decide;
import static org.junit.jupiter.api.Assertions.*;

/** #2722 enter notice and #2862 leave notice: when each shows. */
class SettlementNoticeTest {

    private final SettlementCache.Entry a = new SettlementCache.Entry(1, "Willis Landing", "TOWN");
    private final SettlementCache.Entry b = new SettlementCache.Entry(2, "Dape Cove", "VILLAGE");

    @Test
    @DisplayName("into a settlement from open land: Entering")
    void enter() {
        assertEquals(new Notice(Kind.ENTER, "Willis Landing"), decide(null, a, true, true));
    }

    @Test
    @DisplayName("claim to claim inside one settlement: nothing")
    void sameVisit() {
        assertNull(decide(a, a, true, true));
    }

    @Test
    @DisplayName("out to open land: Leaving, only when the exit switch is on")
    void leave() {
        assertEquals(new Notice(Kind.LEAVE, "Willis Landing"), decide(a, null, true, true));
        assertNull(decide(a, null, true, false));
    }

    @Test
    @DisplayName("straight from one settlement into another: only Entering the new one")
    void settlementToSettlement() {
        assertEquals(new Notice(Kind.ENTER, "Dape Cove"), decide(a, b, true, true));
        assertNull(decide(a, b, false, true), "no Leaving line when the player is already in the next one");
    }

    @Test
    @DisplayName("enter switch off: no Entering; open land to open land: nothing")
    void offAndNothing() {
        assertNull(decide(null, a, false, true));
        assertNull(decide(null, null, true, true));
    }

    @Test
    @DisplayName("settings: exit-notice defaults to off")
    void defaults() {
        assertFalse(SettlementSettings.defaults().exitNotice());
        assertFalse(SettlementSettings.defaults().enterNotice());
    }
}
