package org.fourz.RVNKLore.wrapped;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Turns vanilla stats into the Wrapped numbers (#2871). Pure: no Bukkit, no database.
 *
 * <ul>
 *   <li>placed = the sum of {@code minecraft:used} over block items (placing a block uses its item)</li>
 *   <li>distance: foot = walk + sprint + crouch; rail = minecart; wing = aviate (elytra); the total is
 *       every {@code *_one_cm} stat except {@code fall_one_cm}</li>
 *   <li>top entries: the highest count; a tie goes to the key that sorts first</li>
 * </ul>
 */
public final class WrappedCalculator {

    public static final String PLAYER = "minecraft:player";
    public static final long TICKS_PER_HOUR = 20L * 3600L;

    private static final Set<String> TOOL_NAMES = Set.of("minecraft:shears", "minecraft:fishing_rod",
            "minecraft:flint_and_steel", "minecraft:bow", "minecraft:crossbow", "minecraft:trident",
            "minecraft:mace", "minecraft:brush", "minecraft:carrot_on_a_stick", "minecraft:warped_fungus_on_a_stick");
    private static final String[] TOOL_SUFFIXES = {"_pickaxe", "_axe", "_shovel", "_hoe", "_sword", "_spear"};

    private WrappedCalculator() {
    }

    /**
     * @param isBlockItem true for an item key whose use places a block ({@code Material#isBlock})
     */
    public static WrappedStats compute(UUID player, RawStats raw, Predicate<String> isBlockItem) {
        WrappedStats s = new WrappedStats();
        s.uuid = player == null ? null : player.toString();
        long play = raw.custom("play_time");
        s.playTicks = play > 0 ? play : raw.custom("play_one_minute"); // pre-1.17 name

        Map<String, Long> mined = raw.category(RawStats.MINED);
        s.mined = sum(mined, k -> true);
        Map.Entry<String, Long> topBlock = top(mined, k -> true);
        if (topBlock != null) {
            s.topBlock = topBlock.getKey();
            s.topBlockN = topBlock.getValue();
        }

        Map<String, Long> used = raw.category(RawStats.USED);
        s.placed = sum(used, k -> safeTest(isBlockItem, k));
        Map.Entry<String, Long> tool = top(used, WrappedCalculator::isTool);
        if (tool != null) {
            s.topTool = tool.getKey();
            s.topToolN = tool.getValue();
        }

        Map<String, Long> killed = raw.category(RawStats.KILLED);
        s.kills = sum(killed, k -> !PLAYER.equals(k));
        Map.Entry<String, Long> mob = top(killed, k -> !PLAYER.equals(k));
        if (mob != null) {
            s.topMob = mob.getKey();
            s.topMobN = mob.getValue();
        }
        s.deaths = raw.custom("deaths");
        Map.Entry<String, Long> killer = top(raw.category(RawStats.KILLED_BY), k -> true);
        if (killer != null) {
            s.topKiller = killer.getKey();
            s.topKillerN = killer.getValue();
        }

        s.footCm = raw.custom("walk_one_cm") + raw.custom("sprint_one_cm") + raw.custom("crouch_one_cm");
        s.swimCm = raw.custom("swim_one_cm");
        s.boatCm = raw.custom("boat_one_cm");
        s.railCm = raw.custom("minecart_one_cm");
        s.horseCm = raw.custom("horse_one_cm");
        s.wingCm = raw.custom("aviate_one_cm");
        s.totalCm = sum(raw.category(RawStats.CUSTOM),
                k -> k.endsWith("_one_cm") && !k.equals("minecraft:fall_one_cm"));

        s.fish = raw.custom("fish_caught");
        return s;
    }

    /** A tool, weapon or other held item with uses: pickaxes, axes, shovels, hoes, swords, spears, bows, ... */
    public static boolean isTool(String key) {
        if (key == null) {
            return false;
        }
        String k = RawStats.ns(key);
        if (TOOL_NAMES.contains(k)) {
            return true;
        }
        for (String suffix : TOOL_SUFFIXES) {
            if (k.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    /** Play time at or over the minimum. */
    public static boolean qualifies(WrappedStats s, long minPlayTicks) {
        return s != null && s.playTicks > 0 && s.playTicks >= minPlayTicks;
    }

    /**
     * "Top {pct}%": the rank (1 + players with more play time) as a percent of all, rounded up,
     * at least 1. Only the top half shows it, so anything over 50 is stored as 0.
     */
    public static int topPercent(int rank, int players) {
        if (players <= 0 || rank <= 0) {
            return 0;
        }
        int pct = (int) Math.ceil(100.0 * rank / players);
        pct = Math.max(1, pct);
        return pct <= 50 ? pct : 0;
    }

    /** Set {@link WrappedStats#pct} on every player of the list (the qualifying players). */
    public static void assignPercentiles(List<WrappedStats> players) {
        List<WrappedStats> sorted = new ArrayList<>(players);
        sorted.sort(Comparator.comparingLong((WrappedStats w) -> w.playTicks).reversed());
        int n = sorted.size();
        for (int i = 0; i < n; i++) {
            WrappedStats w = sorted.get(i);
            int rank = 1;
            // players ahead with strictly more time; equal time shares the better rank
            for (int j = 0; j < i; j++) {
                if (sorted.get(j).playTicks > w.playTicks) {
                    rank++;
                }
            }
            w.pct = topPercent(rank, n);
        }
    }

    public static WrappedStats.Totals totals(List<WrappedStats> players) {
        WrappedStats.Totals t = new WrappedStats.Totals();
        for (WrappedStats w : players) {
            t.players++;
            t.mined += w.mined;
            t.placed += w.placed;
            t.totalCm += w.totalCm;
            t.kills += w.kills;
            t.finds += w.finds;
            t.votes += w.votes;
        }
        return t;
    }

    private static boolean safeTest(Predicate<String> p, String key) {
        try {
            return p != null && p.test(key);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static long sum(Map<String, Long> values, Predicate<String> keep) {
        long total = 0;
        for (Map.Entry<String, Long> e : values.entrySet()) {
            if (keep.test(e.getKey())) {
                total += e.getValue();
            }
        }
        return total;
    }

    private static Map.Entry<String, Long> top(Map<String, Long> values, Predicate<String> keep) {
        Map.Entry<String, Long> best = null;
        for (Map.Entry<String, Long> e : values.entrySet()) {
            if (!keep.test(e.getKey()) || e.getValue() <= 0) {
                continue;
            }
            if (best == null || e.getValue() > best.getValue()
                    || (e.getValue().equals(best.getValue()) && e.getKey().compareTo(best.getKey()) < 0)) {
                best = e;
            }
        }
        return best;
    }
}
