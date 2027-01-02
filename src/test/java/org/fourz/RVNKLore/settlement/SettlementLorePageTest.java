package org.fourz.RVNKLore.settlement;

import org.fourz.RVNKLore.command.LoreSettlementSubCommandAccess;
import org.fourz.RVNKLore.data.repository.DiscoveryRepository;
import org.fourz.RVNKLore.integration.dynmap.LoreMarkerManager;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** #2893: a settlement's lore page is carried by the settlement marker; staff can link and merge pages. */
class SettlementLorePageTest {

    static final String NN = "A villager town in Wyoming, named New Narita by wizardofire on the world's first day (2026-12-20).";
    static final String QK = "A settlement founded by wizardofire on 2027-01-01.";

    @Test
    void loreLineCarriesNameAndDescription() {
        assertEquals("Qorktown\n" + QK, SettlementMapModel.loreLine("Qorktown", QK));
        assertEquals("Qorktown", SettlementMapModel.loreLine("Qorktown", "  "));
        assertArrayEquals(new String[] {"Qorktown", QK}, SettlementMapModel.splitLore("Qorktown\n" + QK));
        assertArrayEquals(new String[] {"Qorktown", null}, SettlementMapModel.splitLore("Qorktown"));
    }

    @Test
    void shortenCutsAtAWordWithAnEllipsis() {
        String long300 = "word ".repeat(60).strip();
        String s = SettlementMapModel.shorten(long300, SettlementMapModel.DESCRIPTION_MAX);
        assertTrue(s.length() <= SettlementMapModel.DESCRIPTION_MAX);
        assertTrue(s.endsWith("\u2026"));
        assertFalse(s.contains("wor\u2026"), "cut at a word");
        assertEquals(QK, SettlementMapModel.shorten(QK, SettlementMapModel.DESCRIPTION_MAX));
    }

    @Test
    void joinPutsTheSourceFirstAndIsIdempotent() {
        assertEquals(NN + " " + QK, LoreSettlementSubCommandAccess.join(NN, QK));
        assertEquals(NN + " " + QK, LoreSettlementSubCommandAccess.join(NN, NN + " " + QK), "already merged: unchanged");
        assertEquals(QK, LoreSettlementSubCommandAccess.join("", QK));
        assertEquals(NN, LoreSettlementSubCommandAccess.join(NN, null));
    }

    @Test
    void discoveriesMoveExceptForPlayersWhoFoundBoth() {
        // 2027-01-01: wizardofire had discovered Qorktown on approval; 15 others moved
        assertEquals(List.of("linatic", "flaytoy"),
                DiscoveryRepository.movablePlayers(List.of("wizardofire", "linatic", "flaytoy", "linatic"), Set.of("wizardofire")));
        assertEquals(List.of(), DiscoveryRepository.movablePlayers(List.of(), Set.of("x")));
    }

    @Test
    void aSettlementPageHasNoCityIconOfItsOwn() {
        LoreEntry page = new LoreEntry();
        page.addMetadata(BukkitSettlementHooks.META_SETTLEMENT_ID, "1");
        assertTrue(LoreMarkerManager.isSettlementPage(page));

        LoreEntry dissolved = new LoreEntry();
        dissolved.addMetadata(BukkitSettlementHooks.META_SETTLEMENT_ID, "1");
        dissolved.addMetadata("settlement_dissolved", "1798800000000");
        assertFalse(LoreMarkerManager.isSettlementPage(dissolved), "a dissolved settlement's page gets its icon back");

        LoreEntry poi = new LoreEntry();
        poi.addMetadata(BukkitSettlementHooks.META_SETTLEMENT_ID, "1");
        poi.addMetadata(BukkitSettlementHooks.META_POI_ID, "7");
        assertFalse(LoreMarkerManager.isSettlementPage(poi), "points of interest keep their own rule (#2878)");

        assertFalse(LoreMarkerManager.isSettlementPage(new LoreEntry()));
    }
}
