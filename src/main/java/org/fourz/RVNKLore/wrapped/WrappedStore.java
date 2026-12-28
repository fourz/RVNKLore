package org.fourz.RVNKLore.wrapped;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The Wrapped snapshot table (#2871), in RVNKLore's per-server database: one row per qualifying
 * player plus one {@value #SERVER_KEY} row with the server totals, per season.
 *
 * <p>DDL is plain enough for MySQL and SQLite (no auto-increment, composite key). Not cluster-shared:
 * the stats are this server's world only. Blocking JDBC: call off the main thread.</p>
 */
public final class WrappedStore {

    /** player_uuid of the server-totals row. */
    public static final String SERVER_KEY = "server";

    @FunctionalInterface
    public interface ConnectionSource {
        Connection get() throws SQLException;
    }

    /** One stored row. {@code givenAt} 0 = the join book has not been given yet. */
    public record Row(String playerKey, String json, long takenAt, long givenAt) {
    }

    /** Counts for {@code /lore wrapped status}. */
    public record Status(int players, int given, long takenAt) {
    }

    private final ConnectionSource connections;
    private final String table;
    /** When the table was last checked; re-checked each minute, since a fallback switch can swap the database. */
    private volatile long ensuredAt;

    public WrappedStore(ConnectionSource connections, String table) {
        this.connections = connections;
        this.table = table;
    }

    public String table() {
        return table;
    }

    public static String ddl(String table) {
        return "CREATE TABLE IF NOT EXISTS " + table + " ("
                + "season VARCHAR(32) NOT NULL, "
                + "player_uuid VARCHAR(36) NOT NULL, "
                + "stats_json TEXT NOT NULL, "
                + "taken_at BIGINT NOT NULL, "
                + "given_at BIGINT NOT NULL DEFAULT 0, "
                + "PRIMARY KEY (season, player_uuid))";
    }

    public void ensureTable() throws SQLException {
        try (Connection c = connections.get(); Statement st = c.createStatement()) {
            st.execute(ddl(table));
        }
        ensuredAt = System.currentTimeMillis();
    }

    private void ensure() throws SQLException {
        if (System.currentTimeMillis() - ensuredAt > 60_000L) {
            ensureTable();
        }
    }

    /** The snapshot for this season has been taken (its server row exists). */
    public boolean isTaken(String season) throws SQLException {
        return load(season, SERVER_KEY).isPresent();
    }

    /**
     * Replace the season's rows in one transaction. A player's {@code given_at} is kept across a
     * re-take, so a forced re-snapshot does not give a second join book.
     *
     * @param players player UUID string to stats JSON
     */
    public void save(String season, Map<String, String> players, String totalsJson, long takenAt) throws SQLException {
        ensure();
        try (Connection c = connections.get()) {
            boolean auto = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                Map<String, Long> given = new HashMap<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT player_uuid, given_at FROM " + table + " WHERE season = ?")) {
                    ps.setString(1, season);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            given.put(rs.getString(1), rs.getLong(2));
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + table + " WHERE season = ?")) {
                    ps.setString(1, season);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + table
                        + " (season, player_uuid, stats_json, taken_at, given_at) VALUES (?, ?, ?, ?, ?)")) {
                    for (Map.Entry<String, String> e : players.entrySet()) {
                        bindInsert(ps, season, e.getKey(), e.getValue(), takenAt, given.getOrDefault(e.getKey(), 0L));
                        ps.addBatch();
                    }
                    bindInsert(ps, season, SERVER_KEY, totalsJson, takenAt, 0L);
                    ps.addBatch();
                    ps.executeBatch();
                }
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(auto);
            }
        }
    }

    private static void bindInsert(PreparedStatement ps, String season, String key, String json, long takenAt,
                                   long givenAt) throws SQLException {
        ps.setString(1, season);
        ps.setString(2, key);
        ps.setString(3, json);
        ps.setLong(4, takenAt);
        ps.setLong(5, givenAt);
    }

    public Optional<Row> load(String season, String playerKey) throws SQLException {
        ensure();
        try (Connection c = connections.get();
             PreparedStatement ps = c.prepareStatement("SELECT player_uuid, stats_json, taken_at, given_at FROM "
                     + table + " WHERE season = ? AND player_uuid = ?")) {
            ps.setString(1, season);
            ps.setString(2, playerKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new Row(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(4)));
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Claim the join book: set {@code given_at} only where it is still 0. True for exactly one caller,
     * so a player gets the join book once however many joins race.
     */
    public boolean claimGive(String season, UUID player, long now) throws SQLException {
        ensure();
        try (Connection c = connections.get();
             PreparedStatement ps = c.prepareStatement("UPDATE " + table
                     + " SET given_at = ? WHERE season = ? AND player_uuid = ? AND given_at = 0")) {
            ps.setLong(1, Math.max(1L, now));
            ps.setString(2, season);
            ps.setString(3, player.toString());
            return ps.executeUpdate() == 1;
        }
    }

    /**
     * Clear {@code given_at} so the join book is given again (staff reset, or a claim whose player
     * left before the give).
     *
     * @param player null for every player of the season
     * @return rows changed
     */
    public int resetGiven(String season, UUID player) throws SQLException {
        ensure();
        String sql = "UPDATE " + table + " SET given_at = 0 WHERE season = ? AND player_uuid <> ?"
                + (player == null ? "" : " AND player_uuid = ?");
        try (Connection c = connections.get(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, season);
            ps.setString(2, SERVER_KEY);
            if (player != null) {
                ps.setString(3, player.toString());
            }
            return ps.executeUpdate();
        }
    }

    public Status status(String season) throws SQLException {
        ensure();
        int players = 0;
        int given = 0;
        long takenAt = 0;
        try (Connection c = connections.get();
             PreparedStatement ps = c.prepareStatement("SELECT player_uuid, taken_at, given_at FROM " + table
                     + " WHERE season = ?")) {
            ps.setString(1, season);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (SERVER_KEY.equals(rs.getString(1))) {
                        takenAt = rs.getLong(2);
                    } else {
                        players++;
                        if (rs.getLong(3) > 0) given++;
                    }
                }
            }
        }
        return new Status(players, given, takenAt);
    }

    /** Seasons with a snapshot, newest taken first (for status). */
    public List<String> seasons() throws SQLException {
        ensure();
        List<String> out = new java.util.ArrayList<>();
        try (Connection c = connections.get();
             PreparedStatement ps = c.prepareStatement("SELECT season FROM " + table
                     + " WHERE player_uuid = ? ORDER BY taken_at DESC")) {
            ps.setString(1, SERVER_KEY);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getString(1));
            }
        }
        return out;
    }
}
