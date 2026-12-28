package org.fourz.RVNKLore.wrapped;

import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.data.DatabaseConnection;
import org.fourz.rvnkcore.RVNKCore;
import org.fourz.rvnkcore.api.model.VoteStats;
import org.fourz.rvnkcore.api.service.IVoteService;
import org.fourz.rvnkcore.database.connection.ConnectionProvider;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The Ravenkraft lines of the Wrapped book (#2871): votes, lore finds, badges, charter stamps,
 * trades and settlement. Blocking: run off the main thread.
 *
 * <p>Each source is read on its own; a missing service or table leaves only that value absent
 * (its line is left out), with one warning.</p>
 *
 * <ul>
 *   <li>votes: RVNKCore {@code IVoteService.getStats} - {@code monthTotal} (December at the cutoff)
 *       and {@code bestDayStreak}</li>
 *   <li>lore finds: RVNKLore's per-server {@code lore_discovery}, distinct entries found since
 *       {@code wrapped.since}</li>
 *   <li>badges: RVNKLore's {@code player_achievement} (cluster pool), completed since {@code wrapped.since}</li>
 *   <li>charter stamps: {@code rvnk_charter_stamp} (RVNKEvents, on RVNKCore's database), not revoked,
 *       not a title, earned since {@code wrapped.since}</li>
 *   <li>trades: {@code barter_trade_records} (BarterShops, on RVNKCore's database), completed, as
 *       buyer or seller, not with yourself, since {@code wrapped.since}</li>
 *   <li>settlement: RVNKCore {@code ISettlementStore.listForPlayer}, a non-estate one first</li>
 * </ul>
 */
public final class WrappedExtras {

    private final RVNKLore plugin;
    private final Consumer<String> warn;

    public WrappedExtras(RVNKLore plugin, Consumer<String> warn) {
        this.plugin = plugin;
        this.warn = warn;
    }

    public void fill(Collection<WrappedStats> players, long sinceMillis) {
        Map<String, WrappedStats> byUuid = new HashMap<>();
        for (WrappedStats w : players) {
            byUuid.put(w.uuid, w);
        }
        if (byUuid.isEmpty()) {
            return;
        }
        Timestamp since = new Timestamp(sinceMillis);
        votes(byUuid);
        DatabaseConnection local = plugin.getDatabaseManager() == null ? null
                : plugin.getDatabaseManager().getDatabaseConnection();
        DatabaseConnection cluster = plugin.getDatabaseManager() == null ? null
                : plugin.getDatabaseManager().getClusterConnection();
        if (local != null) {
            countDistinct("lore finds", local::getConnection,
                    "SELECT player_uuid, entry_id, discovered_at FROM " + local.table(DatabaseConnection.TABLE_LORE_DISCOVERY),
                    since, byUuid, (w, n) -> w.finds = n);
        }
        if (cluster != null) {
            countRows("badges", cluster::getConnection,
                    "SELECT player_uuid, completed_at FROM " + cluster.table(DatabaseConnection.TABLE_PLAYER_ACHIEVEMENT)
                            + " WHERE completed = 1",
                    sinceMillis, true, byUuid, (w, n) -> w.badges = n);
        }
        ConnectionProvider core = coreProvider();
        if (core != null) {
            countRows("charter stamps", core::getConnection,
                    "SELECT player_uuid, earned_at FROM rvnk_charter_stamp WHERE revoked_at IS NULL"
                            + " AND stamp NOT LIKE 'title:%'",
                    sinceMillis, false, byUuid, (w, n) -> w.stamps = n);
            trades(core, since, byUuid);
        }
        settlements(byUuid);
    }

    private interface Conn {
        Connection get() throws SQLException;
    }

    private interface Setter {
        void set(WrappedStats w, long n);
    }

    private void votes(Map<String, WrappedStats> byUuid) {
        IVoteService votes;
        try {
            votes = RVNKCore.getServiceSafe(IVoteService.class);
        } catch (Throwable t) {
            votes = null;
        }
        if (votes == null || !votes.isAvailable()) {
            warn.accept("Wrapped: vote service not available - vote lines left out");
            return;
        }
        int failed = 0;
        for (WrappedStats w : byUuid.values()) {
            try {
                Optional<VoteStats> st = votes.getStats(UUID.fromString(w.uuid)).get(5, TimeUnit.SECONDS);
                if (st.isPresent()) {
                    w.votes = Math.max(0, st.get().monthTotal());
                    w.streak = Math.max(0, st.get().bestDayStreak());
                }
            } catch (Exception e) {
                failed++;
            }
        }
        if (failed > 0) {
            warn.accept("Wrapped: vote stats failed for " + failed + " player(s)");
        }
    }

    private void countDistinct(String what, Conn conn, String sql, Timestamp since, Map<String, WrappedStats> byUuid,
                               Setter setter) {
        Map<String, Set<String>> found = new HashMap<>();
        try (Connection c = conn.get(); PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String p = rs.getString(1);
                if (p == null || !byUuid.containsKey(p.toLowerCase(Locale.ROOT))) continue;
                Timestamp at = rs.getTimestamp(3);
                if (at != null && at.before(since)) continue;
                found.computeIfAbsent(p.toLowerCase(Locale.ROOT), k -> new HashSet<>()).add(rs.getString(2));
            }
        } catch (Exception e) {
            warn.accept("Wrapped: " + what + " not read (" + e.getMessage() + ") - line left out");
            return;
        }
        for (Map.Entry<String, Set<String>> e : found.entrySet()) {
            setter.set(byUuid.get(e.getKey()), e.getValue().size());
        }
    }

    /** Count rows per player whose time (column 2: epoch millis or a timestamp) is at or after since. */
    private void countRows(String what, Conn conn, String sql, long sinceMillis, boolean millisColumn,
                           Map<String, WrappedStats> byUuid, Setter setter) {
        Map<String, Long> counts = new HashMap<>();
        try (Connection c = conn.get(); PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String p = rs.getString(1);
                if (p == null) continue;
                p = p.toLowerCase(Locale.ROOT);
                if (!byUuid.containsKey(p)) continue;
                long at;
                if (millisColumn) {
                    at = rs.getLong(2);
                } else {
                    Timestamp ts = rs.getTimestamp(2);
                    at = ts == null ? Long.MAX_VALUE : ts.getTime();
                }
                if (at < sinceMillis) continue;
                counts.merge(p, 1L, Long::sum);
            }
        } catch (Exception e) {
            warn.accept("Wrapped: " + what + " not read (" + e.getMessage() + ") - line left out");
            return;
        }
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            setter.set(byUuid.get(e.getKey()), e.getValue());
        }
    }

    private void trades(ConnectionProvider core, Timestamp since, Map<String, WrappedStats> byUuid) {
        Map<String, Long> counts = new HashMap<>();
        String sql = "SELECT buyer_uuid, seller_uuid FROM barter_trade_records WHERE status = 'COMPLETED'"
                + " AND buyer_uuid <> seller_uuid AND completed_at >= ?";
        try (Connection c = core.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, since);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    for (int col = 1; col <= 2; col++) {
                        String p = rs.getString(col);
                        if (p != null && byUuid.containsKey(p.toLowerCase(Locale.ROOT))) {
                            counts.merge(p.toLowerCase(Locale.ROOT), 1L, Long::sum);
                        }
                    }
                }
            }
        } catch (Exception e) {
            warn.accept("Wrapped: trades not read (" + e.getMessage() + ") - line left out");
            return;
        }
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            byUuid.get(e.getKey()).trades = e.getValue();
        }
    }

    private void settlements(Map<String, WrappedStats> byUuid) {
        try {
            SettlementNames.fill(byUuid, warn);
        } catch (Throwable t) {
            warn.accept("Wrapped: settlements not read (" + t.getClass().getSimpleName() + ") - line left out");
        }
    }

    private static ConnectionProvider coreProvider() {
        try {
            return RVNKCore.getServiceSafe(ConnectionProvider.class);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Kept apart so an RVNKCore without the settlement classes fails only here. */
    static final class SettlementNames {
        static void fill(Map<String, WrappedStats> byUuid, Consumer<String> warn) {
            org.fourz.rvnkcore.api.settlement.ISettlementStore store =
                    RVNKCore.getServiceSafe(org.fourz.rvnkcore.api.settlement.ISettlementStore.class);
            if (store == null) {
                warn.accept("Wrapped: no settlement store - settlement line left out");
                return;
            }
            for (WrappedStats w : byUuid.values()) {
                try {
                    List<org.fourz.rvnkcore.api.settlement.SettlementDTO> list =
                            store.listForPlayer(UUID.fromString(w.uuid));
                    org.fourz.rvnkcore.api.settlement.SettlementDTO pick = null;
                    for (org.fourz.rvnkcore.api.settlement.SettlementDTO s : list) {
                        if (pick == null || (pick.kind() == org.fourz.rvnkcore.api.settlement.SettlementKind.ESTATE
                                && s.kind() != org.fourz.rvnkcore.api.settlement.SettlementKind.ESTATE)) {
                            pick = s;
                        }
                    }
                    if (pick != null && pick.name() != null) {
                        String kind = pick.kind() == null ? "" : " (" + pick.kind().name().toLowerCase(Locale.ROOT) + ")";
                        w.settlement = pick.name() + kind;
                    }
                } catch (RuntimeException e) {
                    // this player only
                }
            }
        }
    }
}
