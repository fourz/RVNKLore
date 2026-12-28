package org.fourz.RVNKLore.wrapped;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * One player's vanilla statistics, keyed as in the stats file: category
 * ({@code minecraft:mined}, {@code minecraft:used}, {@code minecraft:killed},
 * {@code minecraft:killed_by}, {@code minecraft:custom}) to stat key to value (#2871).
 *
 * <p>Built from {@code <level>/players/stats/<uuid>.json} for offline players and from the Bukkit API
 * for online ones ({@link BukkitStats}), so both give the same shape.</p>
 */
public final class RawStats {

    public static final String MINED = "minecraft:mined";
    public static final String USED = "minecraft:used";
    public static final String KILLED = "minecraft:killed";
    public static final String KILLED_BY = "minecraft:killed_by";
    public static final String CUSTOM = "minecraft:custom";

    private final Map<String, Map<String, Long>> categories = new HashMap<>();

    public static RawStats empty() {
        return new RawStats();
    }

    /**
     * Parse a vanilla stats file: {@code {"stats": {"minecraft:mined": {"minecraft:stone": 12}}, "DataVersion": 1}}.
     * Unknown or malformed parts are skipped; a file that is not JSON throws.
     */
    public static RawStats parse(String json) {
        RawStats out = new RawStats();
        JsonElement root = JsonParser.parseString(json);
        if (!root.isJsonObject()) {
            return out;
        }
        JsonElement stats = root.getAsJsonObject().get("stats");
        if (stats == null || !stats.isJsonObject()) {
            return out;
        }
        for (Map.Entry<String, JsonElement> cat : stats.getAsJsonObject().entrySet()) {
            if (!cat.getValue().isJsonObject()) {
                continue;
            }
            JsonObject values = cat.getValue().getAsJsonObject();
            for (Map.Entry<String, JsonElement> v : values.entrySet()) {
                try {
                    out.put(cat.getKey(), v.getKey(), v.getValue().getAsLong());
                } catch (RuntimeException ignored) {
                    // not a number
                }
            }
        }
        return out;
    }

    /** Add a value; keys without a namespace get {@code minecraft:}. Zero and negative values are dropped. */
    public void put(String category, String key, long value) {
        if (value <= 0 || category == null || key == null) {
            return;
        }
        categories.computeIfAbsent(ns(category), k -> new HashMap<>()).merge(ns(key), value, Long::sum);
    }

    /** The values of one category, never null. */
    public Map<String, Long> category(String category) {
        Map<String, Long> m = categories.get(ns(category));
        return m == null ? Collections.emptyMap() : Collections.unmodifiableMap(m);
    }

    public long get(String category, String key) {
        Long v = category(category).get(ns(key));
        return v == null ? 0L : v;
    }

    public long custom(String key) {
        return get(CUSTOM, key);
    }

    static String ns(String key) {
        String k = key.trim().toLowerCase(java.util.Locale.ROOT);
        return k.indexOf(':') >= 0 ? k : "minecraft:" + k;
    }
}
