package org.fourz.RVNKLore.wings;

/**
 * The elytra tier rules (#2730), decided in the 2026-12-20 workshop. No Bukkit here, so they test on
 * their own.
 *
 * <ul>
 *   <li>Tiers I-V set a pair's maximum durability: 72, 144, 216, 288, 432. V is vanilla; I is 6x less.</li>
 *   <li>Upgrades cost 10, 20, 35, 50 (I->II ... IV->V), in wizbucks or vote points (1 of each per vote).</li>
 *   <li>A repair to 100% costs 1 per {@link #REPAIR_UNIT} missing durability, rounded up.</li>
 * </ul>
 */
public final class WingsTiers {

    public static final int MIN = 1;
    public static final int MAX = 5;
    public static final int VANILLA_MAX_DURABILITY = 432;
    public static final int REPAIR_UNIT = 24;

    private static final int[] DURABILITY = {72, 144, 216, 288, 432};
    private static final int[] UPGRADE_COST = {10, 20, 35, 50};
    private static final String[] ROMAN = {"I", "II", "III", "IV", "V"};

    private WingsTiers() {}

    public static int clamp(int tier) {
        return Math.max(MIN, Math.min(MAX, tier));
    }

    /** Maximum durability of a tier. */
    public static int maxDurability(int tier) {
        return DURABILITY[clamp(tier) - 1];
    }

    public static String roman(int tier) {
        return ROMAN[clamp(tier) - 1];
    }

    /** Cost to go from {@code tier} to the next one, or -1 at the top tier. */
    public static int upgradeCost(int tier) {
        int t = clamp(tier);
        return t >= MAX ? -1 : UPGRADE_COST[t - 1];
    }

    /** Cost to bring {@code damage} back to zero: 1 per {@link #REPAIR_UNIT}, rounded up; 0 when undamaged. */
    public static int repairCost(int damage) {
        if (damage <= 0) return 0;
        return (damage + REPAIR_UNIT - 1) / REPAIR_UNIT;
    }

    /**
     * Damage after a change of maximum durability, keeping the same share used. Never reaches the new
     * maximum (an elytra at max damage would break), never below zero.
     */
    public static int rescaleDamage(int damage, int oldMax, int newMax) {
        if (damage <= 0 || oldMax <= 0) return 0;
        int scaled = (int) Math.round((double) damage * newMax / oldMax);
        return Math.max(0, Math.min(newMax - 1, scaled));
    }
}
