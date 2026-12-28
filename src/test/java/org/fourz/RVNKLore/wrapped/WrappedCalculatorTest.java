package org.fourz.RVNKLore.wrapped;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #2871: the stat sums from a vanilla stats file. */
class WrappedCalculatorTest {

    static final Predicate<String> BLOCKS = Set.of("minecraft:stone", "minecraft:oak_planks", "minecraft:torch",
            "minecraft:deepslate", "minecraft:iron_ore")::contains;

    static RawStats sample() throws IOException {
        try (InputStream in = WrappedCalculatorTest.class.getResourceAsStream("/wrapped/sample-stats.json")) {
            return RawStats.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private WrappedStats s;

    @BeforeEach
    void setUp() throws IOException {
        s = WrappedCalculator.compute(UUID.fromString("11111111-1111-1111-1111-111111111111"), sample(), BLOCKS);
    }

    @Test
    void placedIsUsedOverBlockItemsOnly() {
        // stone 3000 + oak_planks 2000 + torch 100; the pickaxe, sword, bread and bucket are not blocks
        assertEquals(5100, s.placed);
    }

    @Test
    void minedAndTopBlock() {
        assertEquals(12020, s.mined);
        assertEquals("minecraft:deepslate", s.topBlock);
        assertEquals(7000, s.topBlockN);
    }

    @Test
    void favouriteToolIsTheMostUsedTool() {
        assertEquals("minecraft:diamond_pickaxe", s.topTool);
        assertEquals(9000, s.topToolN);
    }

    @Test
    void killsLeaveOutPlayers() {
        assertEquals(70, s.kills);
        assertEquals("minecraft:zombie", s.topMob);
        assertEquals(40, s.topMobN);
        assertEquals(6, s.deaths);
        assertEquals("minecraft:creeper", s.topKiller);
        assertEquals(4, s.topKillerN);
    }

    @Test
    void distanceByMode() {
        assertEquals(8_100_000, s.footCm); // walk + sprint + crouch
        assertEquals(200_000, s.swimCm);
        assertEquals(1_000_000, s.boatCm);
        assertEquals(500_000, s.railCm); // minecart
        assertEquals(0, s.horseCm);
        assertEquals(2_000_000, s.wingCm); // aviate
        // every *_one_cm except fall: also fly and climb
        assertEquals(12_250_000, s.totalCm);
    }

    @Test
    void playTimeAndFish() {
        assertEquals(1_800_000, s.playTicks);
        assertEquals(60, s.fish);
    }

    @Test
    void emptyStatsGiveZerosAndNoTops() {
        WrappedStats e = WrappedCalculator.compute(UUID.randomUUID(), RawStats.empty(), BLOCKS);
        assertEquals(0, e.mined);
        assertEquals(0, e.placed);
        assertNull(e.topBlock);
        assertNull(e.topTool);
        assertNull(e.topKiller);
        assertEquals(0, e.totalCm);
    }

    @Test
    void tieGoesToTheKeyThatSortsFirst() {
        RawStats r = RawStats.empty();
        r.put(RawStats.MINED, "minecraft:stone", 10);
        r.put(RawStats.MINED, "minecraft:andesite", 10);
        assertEquals("minecraft:andesite", WrappedCalculator.compute(null, r, BLOCKS).topBlock);
    }

    @Test
    void blockTestThatThrowsCountsAsNotABlock() {
        WrappedStats w = WrappedCalculator.compute(null, RawStats.empty(), k -> {
            throw new IllegalStateException("no registry");
        });
        assertEquals(0, w.placed);
    }

    @Test
    void tools() {
        assertTrue(WrappedCalculator.isTool("minecraft:netherite_axe"));
        assertTrue(WrappedCalculator.isTool("minecraft:shears"));
        assertTrue(WrappedCalculator.isTool("minecraft:bow"));
        assertTrue(WrappedCalculator.isTool("copper_spear"));
        assertFalse(WrappedCalculator.isTool("minecraft:stone"));
        assertFalse(WrappedCalculator.isTool("minecraft:bread"));
        assertFalse(WrappedCalculator.isTool(null));
    }

    @Test
    void oneHourFilter() {
        long hour = WrappedSettings.defaults().minPlayTicks();
        assertEquals(72_000, hour);
        assertFalse(WrappedCalculator.qualifies(withTicks(71_999), hour));
        assertTrue(WrappedCalculator.qualifies(withTicks(72_000), hour));
        assertFalse(WrappedCalculator.qualifies(withTicks(0), 0));
        assertFalse(WrappedCalculator.qualifies(null, hour));
    }

    @Test
    void topPercentOnlyForTheTopHalf() {
        assertEquals(3, WrappedCalculator.topPercent(1, 40));
        assertEquals(10, WrappedCalculator.topPercent(4, 40));
        assertEquals(50, WrappedCalculator.topPercent(20, 40));
        assertEquals(0, WrappedCalculator.topPercent(21, 40));
        assertEquals(0, WrappedCalculator.topPercent(1, 1)); // alone: not "top half"
        assertEquals(1, WrappedCalculator.topPercent(1, 500));
        assertEquals(0, WrappedCalculator.topPercent(0, 10));
    }

    @Test
    void percentilesByPlayTimeWithTiesSharingTheRank() {
        List<WrappedStats> list = new ArrayList<>();
        for (int i = 1; i <= 10; i++) list.add(withTicks(i * 100_000L));
        WrappedStats tie = withTicks(1_000_000L); // ties the best
        list.add(tie);
        WrappedCalculator.assignPercentiles(list);
        // 11 players; the two with 1,000,000 share rank 1 -> ceil(100/11) = 10
        assertEquals(10, list.get(9).pct);
        assertEquals(10, tie.pct);
        // 900,000 has 2 ahead -> rank 3 -> 28
        assertEquals(28, list.get(8).pct);
        // the slowest player is not in the top half
        assertEquals(0, list.get(0).pct);
    }

    @Test
    void totalsOverQualifyingPlayers() {
        WrappedStats a = withTicks(100_000);
        a.mined = 10;
        a.placed = 20;
        a.totalCm = 300;
        WrappedStats b = withTicks(100_000);
        b.mined = 1;
        b.placed = 2;
        b.totalCm = 3;
        a.kills = 5; b.kills = 7;
        a.finds = 2; b.finds = 1;
        a.votes = 19; b.votes = 4;
        WrappedStats.Totals t = WrappedCalculator.totals(List.of(a, b));
        assertEquals(2, t.players);
        assertEquals(11, t.mined);
        assertEquals(22, t.placed);
        assertEquals(303, t.totalCm);
        assertEquals(12, t.kills);
        assertEquals(3, t.finds);
        assertEquals(23, t.votes);
    }

    @Test
    void rawStatsAddsTheNamespaceAndDropsZeros() {
        RawStats r = RawStats.empty();
        r.put("custom", "deaths", 3);
        r.put(RawStats.CUSTOM, "minecraft:jump", 0);
        assertEquals(3, r.custom("minecraft:deaths"));
        assertTrue(r.category(RawStats.CUSTOM).containsKey("minecraft:deaths"));
        assertFalse(r.category(RawStats.CUSTOM).containsKey("minecraft:jump"));
    }

    static WrappedStats withTicks(long ticks) {
        WrappedStats w = new WrappedStats();
        w.uuid = UUID.randomUUID().toString();
        w.playTicks = ticks;
        return w;
    }
}
