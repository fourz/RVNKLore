package org.fourz.RVNKLore.integration.vote;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Vote heads owed to players who voted while offline (#2605). Most players vote from a website
 * while not logged in; the head is given on their next join on this server.
 *
 * Pure and synchronized; {@link VoteRewardListener} persists it to {@code vote-owed.yml}.
 */
public final class OwedVoteHeads {

    /** Heads given per join at most; the rest stay owed for the next join. */
    public static final int MAX_PER_JOIN = 10;

    private final Map<UUID, Integer> owed = new HashMap<>();

    public synchronized void add(UUID uuid, int n) {
        if (uuid == null || n <= 0) return;
        owed.merge(uuid, n, Integer::sum);
    }

    public synchronized int get(UUID uuid) {
        return owed.getOrDefault(uuid, 0);
    }

    /** Removes and returns up to {@code max} owed heads; the remainder stays owed. */
    public synchronized int take(UUID uuid, int max) {
        int have = owed.getOrDefault(uuid, 0);
        if (have <= 0 || max <= 0) return 0;
        int n = Math.min(have, max);
        if (have - n == 0) owed.remove(uuid); else owed.put(uuid, have - n);
        return n;
    }

    /** Snapshot for saving: uuid string → count. */
    public synchronized Map<String, Integer> toMap() {
        Map<String, Integer> out = new LinkedHashMap<>();
        owed.forEach((k, v) -> out.put(k.toString(), v));
        return out;
    }

    /** Loads from a saved map; skips bad keys and non-positive counts. Returns the number skipped. */
    public synchronized int loadFrom(Map<String, ?> raw) {
        owed.clear();
        int skipped = 0;
        if (raw == null) return 0;
        for (Map.Entry<String, ?> e : raw.entrySet()) {
            try {
                UUID id = UUID.fromString(e.getKey());
                int n = e.getValue() instanceof Number num ? num.intValue() : Integer.parseInt(String.valueOf(e.getValue()));
                if (n > 0) owed.put(id, n); else skipped++;
            } catch (IllegalArgumentException ex) {
                skipped++;
            }
        }
        return skipped;
    }
}
