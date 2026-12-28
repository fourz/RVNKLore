package org.fourz.RVNKLore.lore.item.collection.progress;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * Per-player collection state in SQL (#2870): which entries a player has collected, their progress
 * row, the one-time completion stamp, reward claims and collection unlocks.
 *
 * <p>Tables (all cluster-shared player progress, see {@code LoreTableScope}):</p>
 * <ul>
 *   <li>{@code player_collection_items} - one row per collected entry ({@code entry_uuid}).</li>
 *   <li>{@code player_collection_progress} - fraction plus {@code completed_at}, set once.</li>
 *   <li>{@code player_reward_claim} - claims of {@code collection_reward} rows.</li>
 *   <li>{@code player_collection_state} - keyed flags: claims of the collection's own inline
 *       rewards and collection unlocks. New in 1.0.169.</li>
 * </ul>
 *
 * <p>Every "once" here is decided in SQL, not in memory: completion is a conditional
 * {@code UPDATE ... WHERE completed_at IS NULL}, a claim is an insert against a unique key. Two
 * servers sharing the tables therefore cannot both pay. Blocking: call off the main thread.</p>
 */
public final class CollectionProgressStore {

    /** State key: the collection's inline lore-item reward ({@code collection.reward_entry_id}) was paid. */
    public static final String KEY_INLINE_LORE_ITEM = "claim:lore_item";
    /** State key: the collection's inline achievement reward ({@code collection.reward_achievement_id}) was paid. */
    public static final String KEY_INLINE_ACHIEVEMENT = "claim:achievement";
    /** State key: completed and claimed under the old claim command, before 1.0.169 (backfilled). */
    public static final String KEY_LEGACY_CLAIMED = "claim:legacy";
    /** State key: the player unlocked this locked collection. */
    public static final String KEY_UNLOCKED = "unlocked";

    /** A player's stored progress row for one collection. {@code completedAt} 0 = not complete. */
    public record ProgressRow(double progress, long completedAt) {
        public boolean completed() { return completedAt > 0; }
    }

    private final CollectionSql sql;
    private final UnaryOperator<String> table;

    /**
     * @param sql   SQL access
     * @param table maps a base table name to the real (prefixed) one
     */
    public CollectionProgressStore(CollectionSql sql, UnaryOperator<String> table) {
        this.sql = sql;
        this.table = table;
    }

    /**
     * DDL for {@code player_collection_state}. Key columns are sized to stay under MyISAM's
     * 1000-byte index limit in utf8mb4, since the host default engine is MyISAM (#1840).
     */
    public static String stateTableDdl(String tableName, String autoIncPK, String constraintPrefix) {
        return "CREATE TABLE IF NOT EXISTS " + tableName + " ("
                + "id " + autoIncPK + ", "
                + "player_uuid CHAR(36) NOT NULL, "
                + "collection_id VARCHAR(100) NOT NULL, "
                + "state_key VARCHAR(64) NOT NULL, "
                + "created_at BIGINT NOT NULL, "
                + "CONSTRAINT uq_" + constraintPrefix + "player_collection_state UNIQUE (player_uuid, collection_id, state_key)"
                + ")";
    }

    /**
     * One-time backfill run when {@code player_collection_state} is first created: a player who
     * completed a collection under the old claim command was paid its inline rewards then, with no
     * record of it. Mark those as claimed so the new claim path does not pay them again.
     */
    public static String legacyBackfillSql(String stateTable, String progressTable) {
        return "INSERT INTO " + stateTable + " (player_uuid, collection_id, state_key, created_at) "
                + "SELECT player_id, collection_id, '" + KEY_LEGACY_CLAIMED + "', completed_at FROM " + progressTable
                + " WHERE completed_at IS NOT NULL AND completed_at > 0";
    }

    private String t(String base) {
        return table.apply(base);
    }

    /** @return the numeric collection.id, or -1 when the collection has no row. */
    public int collectionDbId(String collectionId) throws SQLException {
        return sql.query("SELECT id FROM " + t("collection") + " WHERE collection_id = ?",
                ps -> ps.setString(1, collectionId),
                rs -> rs.next() ? rs.getInt(1) : -1);
    }

    /**
     * Lock or open a collection. A targeted UPDATE, never saveCollection: that one is a REPLACE,
     * which on MySQL deletes and re-inserts the row under a new numeric id and orphans the
     * collection's collection_item and player_collection_items rows.
     *
     * @return true when the row was found
     */
    public boolean setLocked(String collectionId, boolean locked) throws SQLException {
        return sql.update("UPDATE " + t("collection") + " SET is_locked = ? WHERE collection_id = ?",
                ps -> {
                    ps.setBoolean(1, locked);
                    ps.setString(2, collectionId);
                }) > 0;
    }

    /** Entries the player has collected in this collection (any entry, required or not). */
    public Set<UUID> collectedEntries(UUID player, int collectionDbId) throws SQLException {
        return sql.query("SELECT entry_uuid FROM " + t("player_collection_items")
                        + " WHERE player_uuid = ? AND collection_id = ? AND entry_uuid IS NOT NULL",
                ps -> {
                    ps.setString(1, player.toString());
                    ps.setInt(2, collectionDbId);
                },
                rs -> {
                    Set<UUID> out = new HashSet<>();
                    while (rs.next()) {
                        try {
                            out.add(UUID.fromString(rs.getString(1)));
                        } catch (IllegalArgumentException ignored) {
                            // not a UUID: skip
                        }
                    }
                    return out;
                });
    }

    /**
     * Record that the player collected an entry. Idempotent.
     *
     * <p>{@code player_collection_items} is unique on (player, collection, item_id). Entry rows have
     * no real lore_item id, and the old writer used item_id 0 for every entry, so a second entry in
     * the same collection hit the unique key and was never recorded. Entry rows now take 0, -1, -2,
     * ... per player and collection (MIN - 1, the same scheme collection_item uses), which stays
     * clear of real, positive item ids and of the old 0 rows.</p>
     *
     * @return true when a new row was written; false when it was already recorded
     */
    public boolean recordEntry(UUID player, int collectionDbId, UUID entryId) throws SQLException {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (hasEntry(player, collectionDbId, entryId)) {
                return false;
            }
            Integer min = sql.query("SELECT MIN(item_id) FROM " + t("player_collection_items")
                            + " WHERE player_uuid = ? AND collection_id = ? AND item_id <= 0",
                    ps -> {
                        ps.setString(1, player.toString());
                        ps.setInt(2, collectionDbId);
                    },
                    rs -> {
                        if (!rs.next()) return null;
                        int v = rs.getInt(1);
                        return rs.wasNull() ? null : v;
                    });
            int itemId = min == null ? 0 : min - 1;
            try {
                sql.update("INSERT INTO " + t("player_collection_items")
                                + " (player_uuid, collection_id, item_id, entry_uuid) VALUES (?, ?, ?, ?)",
                        ps -> {
                            ps.setString(1, player.toString());
                            ps.setInt(2, collectionDbId);
                            ps.setInt(3, itemId);
                            ps.setString(4, entryId.toString());
                        });
                return true;
            } catch (SQLException e) {
                // Another server took this item_id between the MIN and the INSERT: look again.
                if (attempt == 2) throw e;
            }
        }
        return false;
    }

    private boolean hasEntry(UUID player, int collectionDbId, UUID entryId) throws SQLException {
        return sql.query("SELECT 1 FROM " + t("player_collection_items")
                        + " WHERE player_uuid = ? AND collection_id = ? AND entry_uuid = ?",
                ps -> {
                    ps.setString(1, player.toString());
                    ps.setInt(2, collectionDbId);
                    ps.setString(3, entryId.toString());
                },
                rs -> rs.next());
    }

    /** Write the progress fraction. Portable upsert: UPDATE, then INSERT, then UPDATE on a race. */
    public void saveProgress(UUID player, String collectionId, double progress, long now) throws SQLException {
        double p = Math.max(0.0, Math.min(1.0, progress));
        String update = "UPDATE " + t("player_collection_progress")
                + " SET progress = ?, last_updated = ? WHERE player_id = ? AND collection_id = ?";
        CollectionSql.Binder bindUpdate = ps -> {
            ps.setDouble(1, p);
            ps.setLong(2, now);
            ps.setString(3, player.toString());
            ps.setString(4, collectionId);
        };
        if (sql.update(update, bindUpdate) > 0) {
            return;
        }
        try {
            sql.update("INSERT INTO " + t("player_collection_progress")
                            + " (player_id, collection_id, progress, last_updated) VALUES (?, ?, ?, ?)",
                    ps -> {
                        ps.setString(1, player.toString());
                        ps.setString(2, collectionId);
                        ps.setDouble(3, p);
                        ps.setLong(4, now);
                    });
        } catch (SQLException e) {
            if (sql.update(update, bindUpdate) == 0) throw e;
        }
    }

    /**
     * Stamp completion. Only the first caller wins: the update matches only while
     * {@code completed_at} is still null, so a second trigger (or a second server) gets false.
     *
     * @return true for exactly one call per player and collection
     */
    public boolean markCompletedOnce(UUID player, String collectionId, long now) throws SQLException {
        saveProgress(player, collectionId, 1.0, now);
        return sql.update("UPDATE " + t("player_collection_progress")
                        + " SET completed_at = ?, progress = 1.0, last_updated = ?"
                        + " WHERE player_id = ? AND collection_id = ? AND (completed_at IS NULL OR completed_at = 0)",
                ps -> {
                    ps.setLong(1, now);
                    ps.setLong(2, now);
                    ps.setString(3, player.toString());
                    ps.setString(4, collectionId);
                }) == 1;
    }

    /** All stored progress rows for a player, by string collection id. */
    public Map<String, ProgressRow> progressRows(UUID player) throws SQLException {
        return sql.query("SELECT collection_id, progress, completed_at FROM " + t("player_collection_progress")
                        + " WHERE player_id = ?",
                ps -> ps.setString(1, player.toString()),
                rs -> {
                    Map<String, ProgressRow> out = new HashMap<>();
                    while (rs.next()) {
                        long done = rs.getLong(3);
                        if (rs.wasNull()) done = 0;
                        out.put(rs.getString(1), new ProgressRow(rs.getDouble(2), done));
                    }
                    return out;
                });
    }

    public ProgressRow progressRow(UUID player, String collectionId) throws SQLException {
        return progressRows(player).getOrDefault(collectionId, new ProgressRow(0.0, 0));
    }

    // ---- player_collection_state -------------------------------------------------------------

    /** @return true when the key was newly added; false when it was already there. */
    public boolean addState(UUID player, String collectionId, String key, long now) throws SQLException {
        if (hasState(player, collectionId, key)) {
            return false;
        }
        try {
            return sql.update("INSERT INTO " + t("player_collection_state")
                            + " (player_uuid, collection_id, state_key, created_at) VALUES (?, ?, ?, ?)",
                    ps -> {
                        ps.setString(1, player.toString());
                        ps.setString(2, collectionId);
                        ps.setString(3, key);
                        ps.setLong(4, now);
                    }) > 0;
        } catch (SQLException e) {
            // Unique key: someone else added it first.
            if (hasState(player, collectionId, key)) return false;
            throw e;
        }
    }

    public boolean hasState(UUID player, String collectionId, String key) throws SQLException {
        return sql.query("SELECT 1 FROM " + t("player_collection_state")
                        + " WHERE player_uuid = ? AND collection_id = ? AND state_key = ?",
                ps -> {
                    ps.setString(1, player.toString());
                    ps.setString(2, collectionId);
                    ps.setString(3, key);
                },
                rs -> rs.next());
    }

    public void removeState(UUID player, String collectionId, String key) throws SQLException {
        sql.update("DELETE FROM " + t("player_collection_state")
                        + " WHERE player_uuid = ? AND collection_id = ? AND state_key = ?",
                ps -> {
                    ps.setString(1, player.toString());
                    ps.setString(2, collectionId);
                    ps.setString(3, key);
                });
    }

    // ---- player_reward_claim -----------------------------------------------------------------

    /** Reserve a collection_reward row for the player. @return false when already claimed. */
    public boolean reserveRewardClaim(int rewardId, UUID player, long now) throws SQLException {
        if (hasRewardClaim(rewardId, player)) {
            return false;
        }
        try {
            return sql.update("INSERT INTO " + t("player_reward_claim")
                            + " (reward_id, player_uuid, claimed_at) VALUES (?, ?, ?)",
                    ps -> {
                        ps.setInt(1, rewardId);
                        ps.setString(2, player.toString());
                        ps.setLong(3, now);
                    }) > 0;
        } catch (SQLException e) {
            if (hasRewardClaim(rewardId, player)) return false;
            throw e;
        }
    }

    public boolean hasRewardClaim(int rewardId, UUID player) throws SQLException {
        return sql.query("SELECT 1 FROM " + t("player_reward_claim") + " WHERE reward_id = ? AND player_uuid = ?",
                ps -> {
                    ps.setInt(1, rewardId);
                    ps.setString(2, player.toString());
                },
                rs -> rs.next());
    }

    /** Undo a reservation whose payout failed, so the next claim tries again. */
    public void releaseRewardClaim(int rewardId, UUID player) throws SQLException {
        sql.update("DELETE FROM " + t("player_reward_claim") + " WHERE reward_id = ? AND player_uuid = ?",
                ps -> {
                    ps.setInt(1, rewardId);
                    ps.setString(2, player.toString());
                });
    }
}
