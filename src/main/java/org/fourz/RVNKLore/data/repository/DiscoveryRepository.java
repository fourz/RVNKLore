package org.fourz.RVNKLore.data.repository;

import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.data.DatabaseConnection;
import org.fourz.RVNKLore.data.DatabaseHelper;
import org.fourz.rvnkcore.util.log.LogManager;

import java.sql.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * Repository implementation for lore_discovery enriched discovery data.
 * Uses HikariCP connection pool with async CompletableFuture pattern.
 */
public class DiscoveryRepository implements IDiscoveryRepository {
    @SuppressWarnings("unused")
    private final RVNKLore plugin;
    private final LogManager logger;
    private final DatabaseConnection dbConnection;
    private final DatabaseHelper dbHelper;

    public DiscoveryRepository(RVNKLore plugin, DatabaseConnection dbConnection) {
        this.plugin = plugin;
        this.dbConnection = dbConnection;
        this.dbHelper = new DatabaseHelper(plugin);
        this.logger = LogManager.getInstance(plugin, "DiscoveryRepository");
    }

    private String t(String baseName) {
        return dbConnection.table(baseName);
    }

    /**
     * The players whose discovery moves from one entry to another (#2893 merge): everyone who found the
     * source but not the target. The unique key allows one row per player and entry, so a player who found
     * both keeps the target's row, and the source row stays on the archived entry. Pure, for tests.
     */
    public static java.util.List<String> movablePlayers(java.util.List<String> fromPlayers, java.util.Set<String> intoPlayers) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String p : fromPlayers) if (!intoPlayers.contains(p) && !out.contains(p)) out.add(p);
        return out;
    }

    /**
     * Moves discoveries of {@code fromId} to {@code intoId} (#2893 merge), skipping players who already
     * discovered {@code intoId}. When the target already has a first discoverer, the moved rows stop being
     * "first". Synchronous; one transaction. Returns the rows moved.
     */
    public int moveDiscoveriesSync(String fromId, String intoId) throws java.sql.SQLException {
        String table = t("lore_discovery");
        try (Connection conn = dbConnection.getConnection()) {
            boolean auto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                java.util.List<String> from = new java.util.ArrayList<>();
                java.util.Set<String> into = new java.util.HashSet<>();
                boolean intoHasFirst = false;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT player_uuid, entry_id, is_first_discovery FROM " + table + " WHERE entry_id IN (?, ?)")) {
                    ps.setString(1, fromId);
                    ps.setString(2, intoId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (fromId.equals(rs.getString(2))) from.add(rs.getString(1));
                            else {
                                into.add(rs.getString(1));
                                if (rs.getBoolean(3)) intoHasFirst = true;
                            }
                        }
                    }
                }
                int moved = 0;
                String sql = "UPDATE " + table + " SET entry_id = ?"
                        + (intoHasFirst ? ", is_first_discovery = ?" : "")
                        + " WHERE entry_id = ? AND player_uuid = ?";
                try (PreparedStatement up = conn.prepareStatement(sql)) {
                    for (String player : movablePlayers(from, into)) {
                        int i = 1;
                        up.setString(i++, intoId);
                        if (intoHasFirst) up.setBoolean(i++, false);
                        up.setString(i++, fromId);
                        up.setString(i, player);
                        moved += up.executeUpdate();
                    }
                }
                conn.commit();
                return moved;
            } catch (java.sql.SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(auto);
            }
        }
    }

    @Override
    public CompletableFuture<Boolean> recordDiscovery(UUID playerUuid, String entryId,
                                                       String triggerType, String world,
                                                       Double x, Double y, Double z,
                                                       boolean isFirstDiscovery) {
        return CompletableFuture.supplyAsync(() -> {
            // Check for duplicate first
            String checkSql = "SELECT COUNT(*) FROM " + t("lore_discovery") +
                    " WHERE player_uuid = ? AND entry_id = ?";

            try (Connection conn = dbConnection.getConnection()) {
                try (PreparedStatement checkStmt = conn.prepareStatement(checkSql)) {
                    checkStmt.setString(1, playerUuid.toString());
                    checkStmt.setString(2, entryId);
                    try (ResultSet rs = checkStmt.executeQuery()) {
                        if (rs.next() && rs.getInt(1) > 0) {
                            return true; // Already recorded
                        }
                    }
                }

                String insertSql = "INSERT INTO " + t("lore_discovery") +
                        " (player_uuid, entry_id, trigger_type, world, x, y, z, is_first_discovery)" +
                        " VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

                // executeUpdateOn, not executeUpdate: the duplicate check above ran on `conn`, and
                // the insert must stay on that same connection rather than take a fresh one from
                // the pool (#1838).
                return dbHelper.executeUpdateOn(conn, insertSql, stmt -> {
                    stmt.setString(1, playerUuid.toString());
                    stmt.setString(2, entryId);
                    stmt.setString(3, triggerType);
                    stmt.setString(4, world);
                    if (x != null) {
                        stmt.setDouble(5, x);
                        stmt.setDouble(6, y);
                        stmt.setDouble(7, z);
                    } else {
                        stmt.setNull(5, Types.DOUBLE);
                        stmt.setNull(6, Types.DOUBLE);
                        stmt.setNull(7, Types.DOUBLE);
                    }
                    stmt.setBoolean(8, isFirstDiscovery);
                }) > 0;
            } catch (SQLException e) {
                logger.error("Failed to record discovery: player=" + playerUuid + ", entry=" + entryId, e);
                return false;
            }
        });
    }

    @Override
    public CompletableFuture<Boolean> hasDiscovered(UUID playerUuid, String entryId) {
        return CompletableFuture.supplyAsync(() -> {
            String sql = "SELECT COUNT(*) FROM " + t("lore_discovery") +
                    " WHERE player_uuid = ? AND entry_id = ?";

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, playerUuid.toString());
                stmt.setString(2, entryId);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() && rs.getInt(1) > 0;
                }
            } catch (SQLException e) {
                logger.error("Failed to check discovery: " + playerUuid + ", " + entryId, e);
                return false;
            }
        });
    }

    @Override
    public CompletableFuture<List<String>> getDiscoveredEntryIds(UUID playerUuid) {
        return CompletableFuture.supplyAsync(() -> {
            List<String> ids = new ArrayList<>();
            String sql = "SELECT entry_id FROM " + t("lore_discovery") +
                    " WHERE player_uuid = ? ORDER BY discovered_at";

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, playerUuid.toString());
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        ids.add(rs.getString("entry_id"));
                    }
                }
            } catch (SQLException e) {
                logger.error("Failed to get discoveries for player: " + playerUuid, e);
            }
            return ids;
        });
    }

    @Override
    public CompletableFuture<UUID> getFirstDiscoverer(String entryId) {
        return CompletableFuture.supplyAsync(() -> {
            String sql = "SELECT player_uuid FROM " + t("lore_discovery") +
                    " WHERE entry_id = ? AND is_first_discovery = TRUE LIMIT 1";

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, entryId);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (rs.next()) {
                        return UUID.fromString(rs.getString("player_uuid"));
                    }
                }
            } catch (SQLException e) {
                logger.error("Failed to get first discoverer for entry: " + entryId, e);
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Map<String, UUID>> loadAllFirstDiscoverers() {
        return CompletableFuture.supplyAsync(() -> {
            Map<String, UUID> discoverers = new HashMap<>();
            String sql = "SELECT entry_id, player_uuid FROM " + t("lore_discovery") +
                    " WHERE is_first_discovery = TRUE";

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql);
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    discoverers.put(
                        rs.getString("entry_id"),
                        UUID.fromString(rs.getString("player_uuid"))
                    );
                }
                logger.debug("Loaded " + discoverers.size() + " first discoverers from database");
            } catch (SQLException e) {
                logger.error("Failed to load first discoverers", e);
            }
            return discoverers;
        });
    }

    @Override
    public CompletableFuture<Integer> countPlayerDiscoveries(UUID playerUuid) {
        return CompletableFuture.supplyAsync(() -> {
            String sql = "SELECT COUNT(*) FROM " + t("lore_discovery") +
                    " WHERE player_uuid = ?";

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, playerUuid.toString());
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            } catch (SQLException e) {
                logger.error("Failed to count discoveries for: " + playerUuid, e);
                return 0;
            }
        });
    }

    @Override
    public CompletableFuture<Integer> countFirstDiscoveries(UUID playerUuid) {
        return CompletableFuture.supplyAsync(() -> {
            String sql = "SELECT COUNT(*) FROM " + t("lore_discovery") +
                    " WHERE player_uuid = ? AND is_first_discovery = TRUE";

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, playerUuid.toString());
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            } catch (SQLException e) {
                logger.error("Failed to count first discoveries for: " + playerUuid, e);
                return 0;
            }
        });
    }
}
