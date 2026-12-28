package org.fourz.RVNKLore.wrapped;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The Bukkit side of the stats (#2871): live stats for an online player, the stats folder, and the
 * block-item test for "placed".
 *
 * <p>An online player's stats file can be minutes behind (it is written on save), so the snapshot
 * reads online players through {@link Player#getStatistic} on the main thread, and only offline
 * players from their files.</p>
 */
public final class BukkitStats {

    /** Bukkit untyped statistics to their vanilla {@code minecraft:custom} keys. */
    private static final Map<Statistic, String> CUSTOM = new EnumMap<>(Statistic.class);

    static {
        CUSTOM.put(Statistic.PLAY_ONE_MINUTE, "play_time");
        CUSTOM.put(Statistic.DEATHS, "deaths");
        CUSTOM.put(Statistic.FISH_CAUGHT, "fish_caught");
        CUSTOM.put(Statistic.WALK_ONE_CM, "walk_one_cm");
        CUSTOM.put(Statistic.SPRINT_ONE_CM, "sprint_one_cm");
        CUSTOM.put(Statistic.CROUCH_ONE_CM, "crouch_one_cm");
        CUSTOM.put(Statistic.SWIM_ONE_CM, "swim_one_cm");
        CUSTOM.put(Statistic.BOAT_ONE_CM, "boat_one_cm");
        CUSTOM.put(Statistic.MINECART_ONE_CM, "minecart_one_cm");
        CUSTOM.put(Statistic.HORSE_ONE_CM, "horse_one_cm");
        CUSTOM.put(Statistic.AVIATE_ONE_CM, "aviate_one_cm");
        CUSTOM.put(Statistic.FLY_ONE_CM, "fly_one_cm");
        CUSTOM.put(Statistic.CLIMB_ONE_CM, "climb_one_cm");
        CUSTOM.put(Statistic.FALL_ONE_CM, "fall_one_cm");
        CUSTOM.put(Statistic.WALK_ON_WATER_ONE_CM, "walk_on_water_one_cm");
        CUSTOM.put(Statistic.WALK_UNDER_WATER_ONE_CM, "walk_under_water_one_cm");
        CUSTOM.put(Statistic.PIG_ONE_CM, "pig_one_cm");
        CUSTOM.put(Statistic.STRIDER_ONE_CM, "strider_one_cm");
        CUSTOM.put(Statistic.HAPPY_GHAST_ONE_CM, "happy_ghast_one_cm");
        CUSTOM.put(Statistic.NAUTILUS_ONE_CM, "nautilus_one_cm");
    }

    private BukkitStats() {
    }

    /** Live stats of an online player. Main thread. */
    public static RawStats live(Player p) {
        RawStats raw = RawStats.empty();
        for (Map.Entry<Statistic, String> e : CUSTOM.entrySet()) {
            try {
                raw.put(RawStats.CUSTOM, e.getValue(), p.getStatistic(e.getKey()));
            } catch (RuntimeException ignored) {
                // not on this server version
            }
        }
        for (Material m : Material.values()) {
            if (m.isLegacy()) continue;
            String key;
            try {
                key = m.getKey().toString();
            } catch (RuntimeException e) {
                continue;
            }
            if (m.isBlock()) {
                read(raw, RawStats.MINED, key, () -> p.getStatistic(Statistic.MINE_BLOCK, m));
            }
            if (m.isItem()) {
                read(raw, RawStats.USED, key, () -> p.getStatistic(Statistic.USE_ITEM, m));
            }
        }
        for (EntityType t : EntityType.values()) {
            if (t == EntityType.UNKNOWN || !t.isAlive()) continue;
            String key;
            try {
                key = t.getKey().toString();
            } catch (RuntimeException e) {
                continue;
            }
            read(raw, RawStats.KILLED, key, () -> p.getStatistic(Statistic.KILL_ENTITY, t));
            read(raw, RawStats.KILLED_BY, key, () -> p.getStatistic(Statistic.ENTITY_KILLED_BY, t));
        }
        return raw;
    }

    private interface IntRead {
        int get();
    }

    private static void read(RawStats raw, String cat, String key, IntRead r) {
        try {
            raw.put(cat, key, r.get());
        } catch (RuntimeException ignored) {
            // this material or entity has no such statistic
        }
    }

    /** {@code Material#isBlock} for an item key: placing it places a block. */
    public static boolean isBlockItem(String key) {
        Material m = Material.matchMaterial(key);
        return m != null && !m.isLegacy() && m.isBlock();
    }

    /**
     * The stats folder of the main level. 26.x keeps it at {@code <level>/players/stats}; older
     * layouts at {@code <level>/stats}. {@code wrapped.stats-dir} overrides it (relative to the
     * server folder). Main thread (reads the world list).
     */
    public static Optional<File> statsDir(String override) {
        File container = Bukkit.getWorldContainer();
        List<File> candidates = new ArrayList<>();
        if (override != null && !override.isBlank()) {
            File o = new File(override);
            candidates.add(o.isAbsolute() ? o : new File(container, override));
        }
        List<World> worlds = Bukkit.getWorlds();
        if (!worlds.isEmpty()) {
            World main = worlds.get(0);
            candidates.add(new File(new File(container, main.getName()), "players/stats"));
            candidates.add(new File(main.getWorldFolder(), "players/stats"));
            candidates.add(new File(new File(container, main.getName()), "stats"));
            candidates.add(new File(main.getWorldFolder(), "stats"));
        }
        for (File f : candidates) {
            if (f.isDirectory()) {
                return Optional.of(f);
            }
        }
        return Optional.empty();
    }

    public static RawStats readFile(File f) throws IOException {
        return RawStats.parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
    }
}
