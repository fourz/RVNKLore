package org.fourz.RVNKLore.wrapped;

/**
 * The numbers in one player's Wrapped book, stored as JSON in the snapshot row (#2871).
 *
 * <p>A plain class with fields (not a record) so the bundled Gson 2.8 can write and read it. Names
 * are stored as vanilla keys ({@code minecraft:zombie}); the book turns them into display names. A
 * zero or null value is "absent": its book line is left out. No other player's name is stored.</p>
 */
public final class WrappedStats {

    public String uuid;
    public long playTicks;

    public long mined;
    public long placed;
    public String topBlock;
    public long topBlockN;
    public String topTool;
    public long topToolN;

    public long kills;
    public String topMob;
    public long topMobN;
    public long deaths;
    public String topKiller;
    public long topKillerN;

    public long footCm;
    public long swimCm;
    public long boatCm;
    public long railCm;
    public long horseCm;
    public long wingCm;
    public long totalCm;

    public long fish;

    // Ravenkraft extras (0 / null = not available or none)
    public long votes;
    public long streak;
    public long finds;
    public long badges;
    public long stamps;
    public long trades;
    public String settlement;

    /** Top percent by play time among qualifying players; 0 when not in the top half. */
    public int pct;

    /** Server totals over the qualifying players: the snapshot's {@code server} row. */
    public static final class Totals {
        public int players;
        public long mined;
        public long placed;
        public long totalCm;
        /** Results card (#2871): summed over qualifying players after the extras are filled. */
        public long kills;
        public long finds;
        public long votes;
    }
}
