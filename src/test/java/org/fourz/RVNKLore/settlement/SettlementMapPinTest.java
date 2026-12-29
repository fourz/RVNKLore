package org.fourz.RVNKLore.settlement;

import org.fourz.RVNKLore.settlement.SettlementMapModel.Drawing;
import org.fourz.RVNKLore.settlement.SettlementMapModel.PoiMarker;
import org.fourz.rvnkcore.api.settlement.SettlementClaimDTO;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;
import org.fourz.rvnkcore.api.settlement.SettlementKind;
import org.fourz.rvnkcore.api.settlement.SettlementMemberDTO;
import org.fourz.rvnkcore.api.settlement.SettlementPinDTO;
import org.fourz.rvnkcore.api.settlement.SettlementPoiDTO;
import org.fourz.rvnkcore.api.settlement.SettlementRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** #2878: the founder's pin, its icon and the point of interest markers in the map plan. */
@DisplayName("Settlement map pins")
class SettlementMapPinTest {

    private static final UUID F = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final ClaimInfo SMALL = new ClaimInfo(1, "world", F, "F", 0, 0, 9, 9);
    private static final ClaimInfo BIG = new ClaimInfo(2, "world", F, "F", 100, 100, 199, 199);
    private static final Function<Long, Optional<ClaimInfo>> LAND = id -> Optional.ofNullable(Map.of(1L, SMALL, 2L, BIG).get(id));

    private static SettlementDTO s(SettlementPinDTO pin, String icon, List<SettlementPoiDTO> pois) {
        return new SettlementDTO(5, "Willis Landing", SettlementKind.CITY, true, F, null, 1L,
                List.of(new SettlementMemberDTO(F, SettlementRole.FOUNDER, 1L)),
                List.of(new SettlementClaimDTO(1, "world", F, F, 1L), new SettlementClaimDTO(2, "world", F, F, 1L)),
                pin, icon, null, pois);
    }

    private static SettlementPoiDTO poi(int id, String name, String icon, long claim, int x, int z, String loreId) {
        return new SettlementPoiDTO(id, 5, name, icon, "world", x, z, claim, loreId, F, 1L);
    }

    private static Drawing plan(SettlementDTO s, Function<String, Optional<String>> lore) {
        return SettlementMapModel.plan(s, LAND, w -> true, lore).orElseThrow();
    }

    @Test
    @DisplayName("no pin: the centre of the largest claim, with the default or chosen icon")
    void automatic() {
        Drawing d = plan(s(null, null, null), id -> Optional.empty());
        assertTrue(d.pin().automatic());
        assertEquals(150.0, d.pin().x());
        assertEquals("house", d.pin().icon());
        assertEquals("tower", plan(s(null, "tower", null), id -> Optional.empty()).pin().icon());
    }

    @Test
    @DisplayName("a founder's pin stands at its block, in the small claim too; off its claim it falls back to automatic")
    void founderPin() {
        Drawing d = plan(s(new SettlementPinDTO("world", 3, 4, 1), "church", null), id -> Optional.empty());
        assertFalse(d.pin().automatic());
        assertEquals(3.5, d.pin().x());
        assertEquals(4.5, d.pin().z());
        assertEquals("church", d.pin().icon());
        assertArrayEquals(new int[] {3, 4}, SettlementMapModel.block(d.pin()));
        // the claim was resized and no longer holds the spot
        Drawing off = plan(s(new SettlementPinDTO("world", 50, 50, 1), null, null), id -> Optional.empty());
        assertTrue(off.pin().automatic());
        // the pin's claim is no member any more
        Drawing gone = plan(s(new SettlementPinDTO("world", 3, 4, 9), null, null), id -> Optional.empty());
        assertTrue(gone.pin().automatic());
    }

    @Test
    @DisplayName("points of interest: own markers with name and icon; popup names the settlement, the approved lore, no coordinates")
    void poiMarkers() {
        Drawing d = plan(s(null, null, List.of(poi(7, "Old Mill", "factory", 2, 120, 130, "lm-7"),
                poi(8, "Dock", null, 1, 5, 5, "lm-8"), poi(9, "Lost", null, 1, 500, 500, null))),
                id -> id.equals("lm-7") ? Optional.of("Old Mill") : Optional.empty());
        assertEquals(2, d.pois().size(), "a point off its claim is not drawn");
        PoiMarker mill = d.pois().get(0);
        assertEquals("rvnklore_settlement_5_poi_7", mill.markerId());
        assertEquals("Old Mill", mill.label());
        assertEquals("factory", mill.icon());
        assertEquals(120.5, mill.x());
        assertEquals("house", d.pois().get(1).icon());
        assertTrue(mill.popup().contains("Willis Landing"));
        assertTrue(mill.popup().contains("Lore: Old Mill"));
        assertFalse(d.pois().get(1).popup().contains("Lore:"), "pending lore is not named");
        for (PoiMarker p : d.pois()) {
            assertFalse(p.popup().contains("120"), p.popup());
            assertFalse(p.popup().contains("130"), p.popup());
        }
        assertFalse(d.popup().matches(".*\\d+, ?\\d+.*"), d.popup());
    }
}
