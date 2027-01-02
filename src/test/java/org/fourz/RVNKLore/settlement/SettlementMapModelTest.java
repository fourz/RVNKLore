package org.fourz.RVNKLore.settlement;

import org.fourz.RVNKLore.settlement.SettlementMapModel.Drawing;
import org.fourz.RVNKLore.settlement.SettlementMapModel.Rect;
import org.fourz.rvnkcore.api.settlement.SettlementClaimDTO;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;
import org.fourz.rvnkcore.api.settlement.SettlementKind;
import org.fourz.rvnkcore.api.settlement.SettlementMemberDTO;
import org.fourz.rvnkcore.api.settlement.SettlementRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** The pure part of the settlement map layer (#2723): no Dynmap, no server. */
@DisplayName("Settlement map model")
class SettlementMapModelTest {

    private static final UUID FOUNDER = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID MEMBER = UUID.fromString("66666666-7777-8888-9999-000000000000");

    private static SettlementDTO settlement(int id, String name, SettlementKind kind, String loreId,
                                            int members, long... claimIds) {
        List<SettlementMemberDTO> m = new java.util.ArrayList<>();
        m.add(new SettlementMemberDTO(FOUNDER, SettlementRole.FOUNDER, 1L));
        for (int i = 1; i < members; i++) m.add(new SettlementMemberDTO(i == 1 ? MEMBER : UUID.randomUUID(), SettlementRole.MEMBER, 2L));
        List<SettlementClaimDTO> c = new java.util.ArrayList<>();
        for (long cid : claimIds) c.add(new SettlementClaimDTO(cid, "world", FOUNDER, FOUNDER, 1L));
        return new SettlementDTO(id, name, kind, false, FOUNDER, loreId, 1L, m, c);
    }

    private static ClaimInfo claim(long id, String world, int minX, int minZ, int maxX, int maxZ) {
        return new ClaimInfo(id, world, FOUNDER, "Founder", minX, minZ, maxX, maxZ);
    }

    private static Function<Long, Optional<ClaimInfo>> claims(ClaimInfo... list) {
        Map<Long, ClaimInfo> m = new HashMap<>();
        for (ClaimInfo c : list) m.put(c.id(), c);
        return id -> Optional.ofNullable(m.get(id));
    }

    private static final Function<String, Optional<String>> NO_LORE = id -> Optional.empty();

    @Test
    @DisplayName("colour is stable, 24-bit, and differs for neighbouring ids")
    void colourStable() {
        assertEquals(SettlementMapModel.colour(7), SettlementMapModel.colour(7));
        Set<Integer> seen = new HashSet<>();
        for (int id = 1; id <= 40; id++) {
            int c = SettlementMapModel.colour(id);
            assertTrue(c >= 0 && c <= 0xFFFFFF, "24-bit colour for " + id);
            assertNotEquals(c, SettlementMapModel.colour(id + 1), "neighbours " + id);
            seen.add(c);
        }
        assertEquals(40, seen.size(), "40 ids give 40 colours");
        assertTrue(SettlementMapModel.colour(-3) >= 0, "negative id still gives a colour");
    }

    @Test
    @DisplayName("hsv conversion hits the primaries")
    void hsvPrimaries() {
        assertEquals(0xFF0000, SettlementMapModel.hsvToRgb(0.0, 1.0, 1.0));
        assertEquals(0x00FF00, SettlementMapModel.hsvToRgb(1.0 / 3, 1.0, 1.0));
        assertEquals(0x0000FF, SettlementMapModel.hsvToRgb(2.0 / 3, 1.0, 1.0));
    }

    @Test
    @DisplayName("label has name, kind and member count")
    void labelText() {
        assertEquals("Oakvale (Village, 3 members)",
                SettlementMapModel.label(settlement(1, "Oakvale", SettlementKind.VILLAGE, null, 3, 10)));
        assertEquals("Hill House (Estate, 1 member)",
                SettlementMapModel.label(settlement(2, "Hill House", SettlementKind.ESTATE, null, 1, 11)));
    }

    @Test
    @DisplayName("popup: name, kind, members; lore name only when approved; no uuids")
    void popupText() {
        SettlementDTO s = settlement(1, "Oakvale", SettlementKind.TOWN, "lore-1", 5, 10);
        String plain = SettlementMapModel.popup(s, null);
        assertTrue(plain.contains("Oakvale"));
        assertTrue(plain.contains("Town"));
        assertTrue(plain.contains("5 members"));
        assertFalse(plain.contains("Lore:"));
        assertFalse(plain.contains(FOUNDER.toString()));
        assertFalse(plain.contains(MEMBER.toString()));

        String withLore = SettlementMapModel.popup(s, "Oakvale");
        assertTrue(withLore.contains("Lore: Oakvale"));
    }

    @Test
    @DisplayName("popup shows the lore page's description under its name (#2893)")
    void popupCarriesLoreText() {
        SettlementDTO s = settlement(1, "Qorktown", SettlementKind.ESTATE, null, 1, 10);
        String html = SettlementMapModel.popup(s, SettlementMapModel.loreLine("Qorktown", "A villager <town>."));
        assertTrue(html.contains("Lore: Qorktown</span>"));
        assertTrue(html.contains("A villager &lt;town&gt;."));
    }

    @Test
    @DisplayName("popup escapes html in names")
    void popupEscapes() {
        String html = SettlementMapModel.popup(settlement(1, "<b>&\"x", SettlementKind.CITY, null, 1, 10), "<i>");
        assertFalse(html.contains("<b>&"));
        assertTrue(html.contains("&lt;b&gt;&amp;&quot;x"));
        assertTrue(html.contains("Lore: &lt;i&gt;"));
    }

    @Test
    @DisplayName("rectangle covers the whole last block")
    void rectFromBounds() {
        Rect r = SettlementMapModel.rect(claim(1, "world", -10, 20, 5, 30));
        assertArrayEquals(new double[] {-10, 6}, r.xs());
        assertArrayEquals(new double[] {20, 31}, r.zs());
    }

    @Test
    @DisplayName("marker ids")
    void markerIds() {
        assertEquals("rvnklore_settlements", SettlementMapModel.SET_ID);
        assertEquals("rvnklore_settlement_4", SettlementMapModel.pinId(4));
        assertEquals("rvnklore_settlement_4_claim_99", SettlementMapModel.areaId(4, 99));
    }

    @Test
    @DisplayName("plan: one area per drawn claim, same colour, pin on the largest claim")
    void planDraws() {
        SettlementDTO s = settlement(3, "Oakvale", SettlementKind.VILLAGE, null, 2, 10, 11);
        Drawing d = SettlementMapModel.plan(s,
                claims(claim(10, "world", 0, 0, 9, 9), claim(11, "world", 100, 100, 139, 119)),
                w -> true, NO_LORE).orElseThrow();
        assertEquals(2, d.areas().size());
        assertEquals(SettlementMapModel.colour(3), d.colour());
        assertEquals("rvnklore_settlement_3_claim_10", d.areas().get(0).markerId());
        assertEquals("rvnklore_settlement_3", d.pin().markerId());
        assertEquals(120.0, d.pin().x());
        assertEquals(110.0, d.pin().z());
        assertEquals("world", d.pin().world());
    }

    @Test
    @DisplayName("plan skips claims GriefPrevention no longer has, and unknown worlds")
    void planSkips() {
        SettlementDTO s = settlement(3, "Oakvale", SettlementKind.VILLAGE, null, 2, 10, 11, 12);
        Drawing d = SettlementMapModel.plan(s,
                claims(claim(10, "world", 0, 0, 9, 9), claim(11, "lab_world", 0, 0, 99, 99)),
                w -> w.equals("world"), NO_LORE).orElseThrow();
        assertEquals(1, d.areas().size(), "claim 12 missing, claim 11 on an unknown world");
        assertEquals("rvnklore_settlement_3_claim_10", d.areas().get(0).markerId());
        assertEquals("world", d.pin().world());
    }

    @Test
    @DisplayName("plan gives nothing when no claim can be drawn")
    void planEmpty() {
        SettlementDTO s = settlement(3, "Oakvale", SettlementKind.VILLAGE, null, 2, 10);
        assertTrue(SettlementMapModel.plan(s, claims(claim(10, "gone", 0, 0, 9, 9)), w -> false, NO_LORE).isEmpty());
        assertTrue(SettlementMapModel.plan(s, claims(), w -> true, NO_LORE).isEmpty());
        assertTrue(SettlementMapModel.plan(null, claims(), w -> true, NO_LORE).isEmpty());
    }

    @Test
    @DisplayName("plan names the lore page only when the lookup says approved")
    void planLore() {
        SettlementDTO s = settlement(3, "Oakvale", SettlementKind.VILLAGE, "lore-3", 2, 10);
        Function<Long, Optional<ClaimInfo>> c = claims(claim(10, "world", 0, 0, 9, 9));
        assertFalse(SettlementMapModel.plan(s, c, w -> true, NO_LORE).orElseThrow().popup().contains("Lore:"));
        assertTrue(SettlementMapModel.plan(s, c, w -> true,
                id -> id.equals("lore-3") ? Optional.of("Oakvale") : Optional.empty())
                .orElseThrow().popup().contains("Lore: Oakvale"));
    }

    @Test
    @DisplayName("settings: map layer on and 10 minutes by default, floor of 1 minute")
    void settingsDefaults() {
        assertTrue(SettlementSettings.defaults().mapLayer());
        assertEquals(10, SettlementSettings.defaults().mapRefreshMinutes());
        assertTrue(SettlementSettings.from(null).mapLayer());
        org.bukkit.configuration.file.YamlConfiguration y = new org.bukkit.configuration.file.YamlConfiguration();
        y.set("map-layer", false);
        y.set("map-refresh-minutes", 0);
        SettlementSettings s = SettlementSettings.from(y);
        assertFalse(s.mapLayer());
        assertEquals(1, s.mapRefreshMinutes());
    }
}
