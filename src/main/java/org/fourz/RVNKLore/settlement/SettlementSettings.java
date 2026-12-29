package org.fourz.RVNKLore.settlement;

import org.bukkit.configuration.ConfigurationSection;
import org.fourz.rvnkcore.api.settlement.SettlementKind;

/**
 * {@code settlements.*} in config.yml (#2722). Every key has a code default: existing servers keep
 * their config.yml, so a missing section must still work (#1563).
 */
public record SettlementSettings(boolean enterNotice, boolean exitNotice, int villageFrom, int townFrom, int cityFrom,
                                 int inviteDays, int reconcileMinutes, int maxRadius,
                                 boolean mapLayer, int mapRefreshMinutes) {

    public static final String NAME_RULE = "^[a-zA-Z0-9 -]{3,32}$";

    public static SettlementSettings defaults() {
        return new SettlementSettings(false, false, 2, 5, 10, 7, 30, 256, true, 10);
    }

    public static SettlementSettings from(ConfigurationSection s) {
        SettlementSettings d = defaults();
        if (s == null) return d;
        int village = Math.max(2, s.getInt("kind.village-from", d.villageFrom()));
        int town = Math.max(village + 1, s.getInt("kind.town-from", d.townFrom()));
        int city = Math.max(town + 1, s.getInt("kind.city-from", d.cityFrom()));
        return new SettlementSettings(s.getBoolean("enter-notice", d.enterNotice()),
                s.getBoolean("exit-notice", d.exitNotice()), village, town, city,
                Math.max(1, s.getInt("invite-days", d.inviteDays())),
                Math.max(5, s.getInt("reconcile-minutes", d.reconcileMinutes())),
                Math.max(16, s.getInt("max-radius", d.maxRadius())),
                s.getBoolean("map-layer", d.mapLayer()),
                Math.max(1, s.getInt("map-refresh-minutes", d.mapRefreshMinutes())));
    }

    /**
     * How many points of interest a settlement may have (#2878, Derek 2026-12-28): estate 0,
     * village 0, town 1, city 2. A staff-set faction follows its member count with the same
     * thresholds: below {@code town-from} 0, from {@code town-from} 1, from {@code city-from} 2.
     */
    public int poiLimit(SettlementKind kind, int members) {
        SettlementKind k = kind == SettlementKind.FACTION || kind == null
                ? SettlementKind.byMembers(members, villageFrom, townFrom, cityFrom) : kind;
        return switch (k) {
            case TOWN -> 1;
            case CITY -> 2;
            default -> 0;
        };
    }

    /** A name players may use: 3-32 letters, digits, spaces and hyphens (the CITY lore name rule). */
    public static boolean validName(String name) {
        return name != null && name.trim().matches(NAME_RULE) && !name.trim().isEmpty();
    }
}
