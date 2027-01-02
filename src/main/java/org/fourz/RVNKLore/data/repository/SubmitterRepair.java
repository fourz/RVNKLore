package org.fourz.RVNKLore.data.repository;

import org.fourz.RVNKLore.data.DatabaseConnection;
import org.fourz.RVNKLore.util.Submitter;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One-time repair of {@code lore_submission.submitter_uuid} (#2114): the literal {@code Server} becomes
 * {@link Submitter#SYSTEM}, a player name becomes that player's UUID, and everything else stays as it is.
 * A name that matches no player, or more than one, is kept and listed.
 */
public final class SubmitterRepair {

    private static final Pattern NAME_TOKEN = Pattern.compile("[A-Za-z0-9_]{3,16}");

    /** One change: every row holding {@code from} gets {@code to}. */
    public record Change(String from, String to, int rows, String why) {
    }

    /** A value left as it is, and why. */
    public record Kept(String value, int rows, String why) {
    }

    public record Plan(List<Change> changes, List<Kept> kept, int uuidRows) {
        public int changedRows() {
            return changes.stream().mapToInt(Change::rows).sum();
        }

        public int keptRows() {
            return kept.stream().mapToInt(Kept::rows).sum();
        }
    }

    private SubmitterRepair() {
    }

    /**
     * The plan, from the stored values with their row counts and the known players by lower-case name
     * (current and earlier names). Pure, for tests.
     */
    public static Plan plan(Map<String, Integer> counts, Map<String, Set<UUID>> players) {
        List<Change> changes = new ArrayList<>();
        List<Kept> kept = new ArrayList<>();
        int uuidRows = 0;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            String v = e.getKey();
            int n = e.getValue();
            if (v == null || v.isBlank()) {
                changes.add(new Change(v, Submitter.SYSTEM, n, "empty"));
            } else if (Submitter.SYSTEM.equals(v)) {
                uuidRows += n;
            } else if (Submitter.isSystem(v)) {
                changes.add(new Change(v, Submitter.SYSTEM, n, "server"));
            } else if (Submitter.isUuid(v)) {
                uuidRows += n;
            } else if (!Submitter.looksLikePlayerName(v)) {
                kept.add(new Kept(v, n, "author text"));
            } else {
                Set<UUID> ids = players.getOrDefault(v.toLowerCase(Locale.ROOT), Set.of());
                if (ids.size() == 1) {
                    changes.add(new Change(v, ids.iterator().next().toString(), n, "player"));
                } else if (ids.isEmpty()) {
                    kept.add(new Kept(v, n, "no player with this name"));
                } else {
                    kept.add(new Kept(v, n, ids.size() + " players had this name"));
                }
            }
        }
        changes.sort((a, b) -> Integer.compare(b.rows(), a.rows()));
        kept.sort((a, b) -> Integer.compare(b.rows(), a.rows()));
        return new Plan(changes, kept, uuidRows);
    }

    /** Add a player's current name and the names found in its name history. Pure, for tests. */
    public static void addPlayer(Map<String, Set<UUID>> players, UUID id, String currentName, String history) {
        if (id == null) return;
        Set<String> names = new HashSet<>();
        if (currentName != null && Submitter.looksLikePlayerName(currentName)) names.add(currentName);
        if (history != null && !history.isBlank() && !"null".equalsIgnoreCase(history.trim())) {
            Matcher m = NAME_TOKEN.matcher(history);
            while (m.find()) {
                if (!"null".equalsIgnoreCase(m.group())) names.add(m.group());
            }
        }
        for (String n : names) {
            players.computeIfAbsent(n.toLowerCase(Locale.ROOT), k -> new HashSet<>()).add(id);
        }
    }

    /** Row counts per stored value. */
    public static Map<String, Integer> counts(DatabaseConnection lore) throws SQLException {
        Map<String, Integer> out = new LinkedHashMap<>();
        try (Connection c = lore.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT submitter_uuid, COUNT(*) FROM "
                     + lore.table("lore_submission") + " GROUP BY submitter_uuid");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.merge(rs.getString(1), rs.getInt(2), Integer::sum);
        }
        return out;
    }

    /** Known players from RVNKCore's rvnk_players (current name and name history); empty when the table is absent. */
    public static Map<String, Set<UUID>> playersFromCore(DatabaseConnection core) {
        Map<String, Set<UUID>> out = new HashMap<>();
        try (Connection c = core.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT id, current_name, name_history FROM rvnk_players");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                try {
                    addPlayer(out, UUID.fromString(rs.getString(1).trim()), rs.getString(2), rs.getString(3));
                } catch (IllegalArgumentException | NullPointerException ignored) {
                    // a row without a usable id
                }
            }
        } catch (SQLException e) {
            return Collections.emptyMap();
        }
        return out;
    }

    /** Apply the changes in one transaction; returns the rows changed. */
    public static int apply(DatabaseConnection lore, Plan plan) throws SQLException {
        String table = lore.table("lore_submission");
        try (Connection c = lore.getConnection()) {
            boolean auto = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                int rows = 0;
                try (PreparedStatement set = c.prepareStatement("UPDATE " + table + " SET submitter_uuid = ? WHERE submitter_uuid = ?");
                     PreparedStatement setEmpty = c.prepareStatement("UPDATE " + table
                             + " SET submitter_uuid = ? WHERE submitter_uuid IS NULL OR TRIM(submitter_uuid) = ''")) {
                    for (Change ch : plan.changes()) {
                        if (ch.from() == null || ch.from().isBlank()) {
                            setEmpty.setString(1, ch.to());
                            rows += setEmpty.executeUpdate();
                        } else {
                            set.setString(1, ch.to());
                            set.setString(2, ch.from());
                            rows += set.executeUpdate();
                        }
                    }
                }
                c.commit();
                return rows;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(auto);
            }
        }
    }
}
