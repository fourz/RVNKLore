package org.fourz.RVNKLore.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.rvnkcore.util.log.LogManager;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Durable journal of writes made while the plugin was running on its SQLite fallback, replayed to
 * the primary database on recovery (#1833).
 *
 * <p><b>Why a statement journal rather than a dirty-row set.</b> Recording {@code (table, primary
 * key)} would need the key value pulled out of each statement's parameters, whose position differs
 * per call site. Recording the statement itself sidesteps that entirely, and it preserves
 * <em>ordering</em> — an INSERT followed by an UPDATE followed by a DELETE must replay in that
 * order, which a set of dirty rows cannot express. Deletes in particular have no representation in a
 * dirty-row model, and they are 17 of RVNKLore's 57 write statements.</p>
 *
 * <p><b>Why this is safe to replay blindly.</b> Only per-server tables are journalled — shared
 * content tables are refused writes during fallback (the #1833 fail-closed decision), because an
 * outage here is a connectivity outage and the authoritative tier keeps writing those rows
 * throughout. Per-server rows have no other writer, so a replayed statement cannot clobber anyone.
 * {@link LoreTableScope} is the single place that classification lives.</p>
 *
 * <p>The journal is written to disk on every append so an outage spanning a restart still
 * reconciles, and entries are cleared only after a confirmed write to the primary.</p>
 */
public class FallbackWriteLog {

    /** Attempts before an entry is quarantined rather than retried forever (#1833 operator call). */
    private static final int MAX_ATTEMPTS = 3;

    private final RVNKLore plugin;
    private final LogManager logger;
    private final File journalFile;
    private final File quarantineFile;
    private final Gson gson = new GsonBuilder().create();

    private final List<JournalEntry> pending = new ArrayList<>();
    private final AtomicBoolean replayInProgress = new AtomicBoolean(false);

    public FallbackWriteLog(RVNKLore plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "FallbackWriteLog");
        File dataFolder = plugin.getDataFolder();
        this.journalFile = new File(dataFolder, ".reconcile-pending");
        this.quarantineFile = new File(dataFolder, ".reconcile-failed");
        load();
    }

    // ==================== Recording ====================

    /**
     * Wrap a PreparedStatement so parameter binds are captured as the caller's setter runs.
     *
     * <p>A dynamic proxy is used rather than a hand-written delegate because PreparedStatement has
     * well over a hundred methods; only the {@code setX(int, ...)} family needs intercepting and
     * everything else passes straight through.</p>
     *
     * @param real    the statement actually being executed
     * @param sink    receives each captured bind
     * @return a proxy to hand to the caller's PreparedStatementSetter
     */
    static PreparedStatement recordingProxy(PreparedStatement real, List<Bind> sink) {
        InvocationHandler handler = (proxy, method, args) -> {
            String name = method.getName();
            if (name.startsWith("set") && args != null && args.length >= 2 && args[0] instanceof Integer) {
                sink.add(new Bind((Integer) args[0], name, args[1]));
            } else if ("setNull".equals(name) && args != null && args.length >= 2 && args[0] instanceof Integer) {
                sink.add(new Bind((Integer) args[0], "setNull", args[1]));
            }
            try {
                return method.invoke(real, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
        };
        return (PreparedStatement) Proxy.newProxyInstance(
                FallbackWriteLog.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                handler);
    }

    /**
     * Journal a write that was applied to the fallback store.
     *
     * <p>No-op for shared tables — those are refused before reaching here — and for statements whose
     * target table cannot be determined, which are logged rather than silently dropped.</p>
     *
     * @param sql   the executed statement
     * @param binds the parameters captured while executing it
     */
    public synchronized void record(String sql, List<Bind> binds) {
        String table = extractTable(sql);
        if (table == null) {
            logger.warning("Fallback write could not be journalled - no table parsed from: "
                    + abbreviate(sql) + ". It will NOT be reconciled on recovery.");
            return;
        }
        if (LoreTableScope.isShared(table)) {
            // Reachable in the normal, non-clustered case: with clustering off nothing is genuinely
            // shared, the gate stays open, and these writes are per-server in effect — so they must
            // be journalled like any other or they would be lost on recovery.
            //
            // If clustering IS on, the gate should have refused this write upstream. Journal it
            // anyway and say so loudly: preserving the data and flagging the bypass is a better
            // failure than dropping it silently, which is the exact loss this class exists to stop.
            if (plugin.getDatabaseManager() != null && plugin.getDatabaseManager().isClusterEnabled()) {
                logger.warning("A shared-table write (" + table + ") reached the fallback store while"
                        + " clustering is enabled - the #1833 gate should have refused it. Journalling"
                        + " it so nothing is lost, but replaying it may conflict with the authoritative"
                        + " tier; review before recovery.");
            }
        }
        pending.add(new JournalEntry(sql, binds, extractColumns(sql), table));
        persist();
    }

    /** @return number of journalled writes awaiting replay. */
    public synchronized int pendingCount() {
        return pending.size();
    }

    /** @return true if there is nothing to reconcile. */
    public synchronized boolean isEmpty() {
        return pending.isEmpty();
    }

    // ==================== Replay ====================

    /**
     * Replay every journalled write onto the recovered primary connection.
     *
     * <p>Must be called while the primary is live and <b>before</b> the fallback connection is
     * closed, so a failure can still leave the journal intact for the next attempt. Entries are
     * removed only after the write succeeds; an entry that fails {@link #MAX_ATTEMPTS} times is
     * quarantined to {@code .reconcile-failed} and dropped from the pending set, so the loop
     * converges instead of warning about the same row forever.</p>
     *
     * <p><b>Dependency-aware (#1833).</b> Recorded order is preserved but is not sufficient on its
     * own: a child row can commit while its parent is still failing, and if the parent is eventually
     * abandoned the child is left orphaned. So within each pass, a child whose parent failed is
     * <em>held back</em> — skipped without consuming one of its own attempts — and if the parent is
     * quarantined its dependents are quarantined alongside it. Holding back rather than cascading at
     * quarantine time is what actually closes the hole: {@link #MAX_ATTEMPTS} is counted across
     * recovery events, so a parent that quarantines on pass three had already let its children commit
     * on pass one. See {@link LoreTableDependencies}.</p>
     *
     * @param primary the recovered primary connection
     * @return a short human-readable summary, or null if there was nothing to do
     */
    public String replayTo(Connection primary) {
        List<JournalEntry> snapshot;
        synchronized (this) {
            if (pending.isEmpty()) {
                return null;
            }
            if (!replayInProgress.compareAndSet(false, true)) {
                return null;
            }
            snapshot = new ArrayList<>(pending);
        }
        int replayed = 0;
        int quarantined = 0;
        int cascaded = 0;
        int held = 0;
        int stillPending = 0;
        int alreadyPresent = 0;
        // #2105: parent rows found already in the primary under another id. Dependents are rewritten
        // to point at that id before they are applied, so they are kept rather than orphaned.
        Map<String, String> remapped = new HashMap<>();
        // Parent rows that failed this pass — their dependents must wait rather than orphan themselves.
        Set<String> unresolvedParents = new HashSet<>();
        // Parent rows abandoned this pass — their dependents are unreconcilable and follow them out.
        Set<String> abandonedParents = new HashSet<>();
        try {
            logger.warning("Primary database recovered - replaying " + snapshot.size()
                    + " outage-era write(s)");
            for (JournalEntry entry : snapshot) {
                String blockingParent = entry.firstRefIn(abandonedParents);
                if (blockingParent != null) {
                    // The parent was just abandoned; applying this would create the orphan #1833's
                    // verification found. Quarantine it with the parent named, so the pair can be
                    // reviewed together in .reconcile-failed.
                    quarantine(entry, new SQLException("parent row was quarantined in the same "
                            + "reconcile pass (" + blockingParent + ") - replaying this would orphan it"));
                    synchronized (this) {
                        pending.remove(entry);
                    }
                    cascaded++;
                    continue;
                }
                blockingParent = entry.firstRefIn(unresolvedParents);
                if (blockingParent != null) {
                    // Deliberately does NOT increment attempts — a dependent must not burn its retry
                    // budget waiting on a parent that has budget of its own left.
                    held++;
                    logger.warning("Holding back " + abbreviate(entry.sql) + " - its parent row ("
                            + blockingParent + ") has not reconciled yet; it will retry on the next "
                            + "recovery without consuming an attempt");
                    continue;
                }
                if (entry.remapRefs(remapped)) {
                    logger.info("Pointing " + abbreviate(entry.sql) + " at the parent row already in the "
                            + "primary database (#2105)");
                }
                try {
                    apply(primary, entry);
                    synchronized (this) {
                        pending.remove(entry);
                    }
                    replayed++;
                } catch (Exception e) {
                    if (isDuplicateKey(e)) {
                        // #2105: a duplicate key means the row is already there. Terminal and benign: no
                        // retry attempt is used. A parent is looked up by its unique key so that its
                        // dependents can follow it; one that cannot be found falls through to a failure.
                        String ownKey = entry.parentKey();
                        String existingId = ownKey == null ? null : findExistingId(primary, entry);
                        if (ownKey == null || existingId != null) {
                            if (existingId != null && !existingId.equals(entry.valueOf("id"))) {
                                remapped.put(ownKey, existingId);
                            }
                            quarantine(entry, new SQLException(ALREADY_PRESENT + e.getMessage()));
                            synchronized (this) {
                                pending.remove(entry);
                            }
                            alreadyPresent++;
                            continue;
                        }
                    }
                    entry.attempts++;
                    String ownKey = entry.parentKey();
                    if (entry.attempts >= MAX_ATTEMPTS) {
                        quarantine(entry, e);
                        synchronized (this) {
                            pending.remove(entry);
                        }
                        quarantined++;
                        if (ownKey != null) {
                            abandonedParents.add(ownKey);
                        }
                    } else {
                        stillPending++;
                        if (ownKey != null) {
                            unresolvedParents.add(ownKey);
                        }
                        logger.warning("Replay failed (attempt " + entry.attempts + "/" + MAX_ATTEMPTS
                                + ") for " + abbreviate(entry.sql) + ": " + e.getMessage());
                    }
                }
            }
            persist();
        } finally {
            replayInProgress.set(false);
        }

        String summary = "Reconcile: " + replayed + " replayed"
                + (alreadyPresent > 0 ? ", " + alreadyPresent + " already present (duplicate key, nothing lost; noted in "
                        + quarantineFile.getName() + ")" : "")
                + (quarantined > 0 ? ", " + quarantined + " quarantined to .reconcile-failed" : "")
                + (cascaded > 0 ? ", " + cascaded + " quarantined as dependents of an abandoned parent" : "")
                + (held > 0 ? ", " + held + " held back pending a parent row" : "")
                + (stillPending > 0 ? ", " + stillPending + " still pending" : "");
        if (quarantined > 0 || cascaded > 0) {
            logger.error(summary + " - quarantined writes were NOT applied; inspect "
                    + quarantineFile.getName(), null);
        } else if (stillPending > 0 || held > 0) {
            logger.warning(summary);
        } else {
            logger.info(summary);
        }
        return summary;
    }

    /** Quarantine reason prefix for a write dropped because the row is already in the primary (#2105). */
    static final String ALREADY_PRESENT = "ALREADY PRESENT - the primary database already holds this row "
            + "(duplicate key); dropped as a duplicate, not lost: ";

    /**
     * True for a unique or primary key collision (#2105): MySQL/MariaDB error 1062, SQLState 23505, or
     * SQLite's "UNIQUE constraint failed". A foreign key failure (also SQLState 23000) is NOT a duplicate.
     */
    static boolean isDuplicateKey(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql) {
                if (sql.getErrorCode() == 1062 || "23505".equals(sql.getSQLState())) return true;
            }
            String m = t.getMessage();
            if (m != null && (m.contains("Duplicate entry") || m.contains("UNIQUE constraint failed")
                    || m.contains("PRIMARY KEY constraint failed"))) {
                return true;
            }
            if (t.getCause() == t) break;
        }
        return false;
    }

    private static final java.util.regex.Pattern IDENT = java.util.regex.Pattern.compile("[A-Za-z0-9_]+");

    /**
     * The id of the row already in the primary that a parent insert collided with: its own id if that
     * row exists, else the row matching a unique index whose columns are all bound in the insert.
     * Null when nothing matches or the lookup fails.
     */
    private String findExistingId(Connection primary, JournalEntry entry) {
        String table = entry.table;
        if (table == null || !IDENT.matcher(table).matches()) return null;
        try {
            String ownId = entry.valueOf("id");
            if (ownId != null && firstId(primary, table, List.of("id"), List.of(ownId)) != null) {
                return ownId;
            }
            DatabaseMetaData md = primary.getMetaData();
            Map<String, List<String>> indexes = new java.util.LinkedHashMap<>();
            for (String name : new String[] {table, table.toLowerCase(Locale.ROOT), table.toUpperCase(Locale.ROOT)}) {
                try (ResultSet rs = md.getIndexInfo(primary.getCatalog(), null, name, true, false)) {
                    while (rs.next()) {
                        String index = rs.getString("INDEX_NAME");
                        String column = rs.getString("COLUMN_NAME");
                        if (index == null || column == null) continue;
                        indexes.computeIfAbsent(index, k -> new ArrayList<>()).add(column.toLowerCase(Locale.ROOT));
                    }
                }
                if (!indexes.isEmpty()) break;
            }
            for (List<String> cols : indexes.values()) {
                if (cols.equals(List.of("id"))) continue;
                List<String> values = new ArrayList<>();
                for (String c : cols) {
                    String v = IDENT.matcher(c).matches() ? entry.valueOf(c) : null;
                    if (v == null) { values = null; break; }
                    values.add(v);
                }
                if (values == null) continue;
                String id = firstId(primary, table, cols, values);
                if (id != null) return id;
            }
        } catch (SQLException e) {
            logger.warning("Could not look up the existing row for " + abbreviate(entry.sql) + ": " + e.getMessage());
        }
        return null;
    }

    private static String firstId(Connection c, String table, List<String> cols, List<String> values) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT id FROM ").append(table).append(" WHERE ");
        for (int i = 0; i < cols.size(); i++) {
            if (i > 0) sql.append(" AND ");
            sql.append(cols.get(i)).append(" = ?");
        }
        try (PreparedStatement st = c.prepareStatement(sql.toString())) {
            for (int i = 0; i < values.size(); i++) st.setString(i + 1, values.get(i));
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private void apply(Connection primary, JournalEntry entry) throws SQLException {
        try (PreparedStatement stmt = primary.prepareStatement(entry.sql)) {
            for (Bind bind : entry.binds) {
                bind.applyTo(stmt);
            }
            stmt.executeUpdate();
        }
    }

    // ==================== Persistence ====================

    private synchronized void persist() {
        try {
            File parent = journalFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                logger.warning("Could not create data folder for the reconcile journal");
            }
            if (pending.isEmpty()) {
                if (journalFile.exists() && !journalFile.delete()) {
                    logger.warning("Could not remove the now-empty reconcile journal");
                }
                return;
            }
            JsonArray arr = new JsonArray();
            for (JournalEntry e : pending) {
                arr.add(e.toJson());
            }
            Files.write(journalFile.toPath(), gson.toJson(arr).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            logger.error("Failed to persist the reconcile journal - outage-era writes may be lost "
                    + "if the server restarts before recovery", e);
        }
    }

    private synchronized void load() {
        if (!journalFile.exists()) {
            return;
        }
        try {
            String raw = new String(Files.readAllBytes(journalFile.toPath()), StandardCharsets.UTF_8);
            JsonArray arr = JsonParser.parseString(raw).getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                pending.add(JournalEntry.fromJson(arr.get(i).getAsJsonObject()));
            }
            if (!pending.isEmpty()) {
                logger.warning("Loaded " + pending.size() + " un-reconciled write(s) from a previous "
                        + "outage - they will replay when the primary database recovers");
            }
        } catch (Exception e) {
            logger.error("Could not read the reconcile journal; it will be left in place for manual "
                    + "inspection rather than discarded", e);
            pending.clear();
        }
    }

    private synchronized void quarantine(JournalEntry entry, Exception cause) {
        try {
            JsonObject o = entry.toJson();
            o.addProperty("failureReason", String.valueOf(cause.getMessage()));
            String line = gson.toJson(o) + System.lineSeparator();
            Files.write(quarantineFile.toPath(), line.getBytes(StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            logger.error("Could not quarantine an unreconcilable write; it is being dropped: "
                    + abbreviate(entry.sql), e);
        }
    }

    // ==================== Helpers ====================

    /**
     * Pull the target table out of an INSERT/UPDATE/DELETE.
     *
     * <p>Returns null for anything it cannot classify, which the caller treats as a loud failure
     * rather than a silent skip — an unjournalled write is exactly the data loss this exists to
     * prevent.</p>
     */
    static String extractTable(String sql) {
        if (sql == null) {
            return null;
        }
        String s = sql.trim().replaceAll("\\s+", " ");
        String upper = s.toUpperCase(Locale.ROOT);
        int idx;
        if (upper.startsWith("INSERT INTO ")) {
            idx = "INSERT INTO ".length();
        } else if (upper.startsWith("INSERT OR REPLACE INTO ")) {
            idx = "INSERT OR REPLACE INTO ".length();
        } else if (upper.startsWith("UPDATE ")) {
            idx = "UPDATE ".length();
        } else if (upper.startsWith("DELETE FROM ")) {
            idx = "DELETE FROM ".length();
        } else {
            return null;
        }
        String rest = s.substring(idx).trim();
        int end = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == ' ' || c == '(' || c == ';') {
                end = i;
                break;
            }
        }
        String table = rest.substring(0, end).replace("`", "").replace("\"", "").trim();
        return table.isEmpty() ? null : table;
    }

    /**
     * Pull the column list out of an {@code INSERT INTO t (a, b, c) VALUES (?, ?, ?)}.
     *
     * <p>Only INSERTs are parsed, and that is sufficient: creating an orphan requires inserting a
     * child row, so dependency tracking only ever needs to read a foreign key off an INSERT. UPDATEs
     * and DELETEs return an empty list and replay exactly as they did before, with no dependency
     * handling — an UPDATE cannot bring a row into existence.</p>
     *
     * <p>Positional binds map one-to-one onto this list. A trailing {@code ON DUPLICATE KEY UPDATE}
     * adds further binds beyond it, which is harmless: the leading N still align with the columns.</p>
     *
     * @param sql the executed statement
     * @return lowercase column names in declaration order, empty if not a parsable INSERT
     */
    static List<String> extractColumns(String sql) {
        List<String> cols = new ArrayList<>();
        if (sql == null) {
            return cols;
        }
        String s = sql.trim().replaceAll("\\s+", " ");
        String upper = s.toUpperCase(Locale.ROOT);
        if (!upper.startsWith("INSERT ")) {
            return cols;
        }
        int open = s.indexOf('(');
        if (open < 0) {
            return cols;
        }
        int depth = 0;
        int close = -1;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    close = i;
                    break;
                }
            }
        }
        if (close < 0) {
            return cols;
        }
        // Guard against parsing a VALUES tuple as a column list, which would silently misalign every
        // index — only accept a group with no placeholders in it.
        String inner = s.substring(open + 1, close);
        if (inner.contains("?")) {
            return cols;
        }
        for (String raw : inner.split(",")) {
            String col = raw.trim().replace("`", "").replace("\"", "").toLowerCase(Locale.ROOT);
            if (!col.isEmpty()) {
                cols.add(col);
            }
        }
        return cols;
    }

    private static String abbreviate(String sql) {
        if (sql == null) {
            return "(null)";
        }
        String one = sql.replaceAll("\\s+", " ").trim();
        return one.length() <= 120 ? one : one.substring(0, 117) + "...";
    }

    // ==================== Model ====================

    /** A single captured parameter bind. */
    static final class Bind {
        final int index;
        final String setter;
        final Object value;

        Bind(int index, String setter, Object value) {
            this.index = index;
            this.setter = setter;
            this.value = value;
        }

        void applyTo(PreparedStatement stmt) throws SQLException {
            switch (setter) {
                case "setNull":
                    stmt.setNull(index, value instanceof Number ? ((Number) value).intValue()
                            : java.sql.Types.NULL);
                    break;
                case "setInt":
                    stmt.setInt(index, ((Number) value).intValue());
                    break;
                case "setLong":
                    stmt.setLong(index, ((Number) value).longValue());
                    break;
                case "setDouble":
                    stmt.setDouble(index, ((Number) value).doubleValue());
                    break;
                case "setBoolean":
                    stmt.setBoolean(index, Boolean.parseBoolean(String.valueOf(value)));
                    break;
                case "setTimestamp":
                    stmt.setTimestamp(index, new java.sql.Timestamp(((Number) value).longValue()));
                    break;
                default:
                    // setString and anything else round-trips as text; the column type drives coercion.
                    if (value == null) {
                        stmt.setNull(index, java.sql.Types.VARCHAR);
                    } else {
                        stmt.setString(index, String.valueOf(value));
                    }
            }
        }

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("i", index);
            o.addProperty("s", setter);
            if (value == null) {
                o.add("v", null);
            } else if (value instanceof java.sql.Timestamp) {
                o.addProperty("s2", "setTimestamp");
                o.addProperty("v", ((java.sql.Timestamp) value).getTime());
            } else if (value instanceof Number) {
                o.addProperty("v", (Number) value);
            } else if (value instanceof Boolean) {
                o.addProperty("v", (Boolean) value);
            } else {
                o.addProperty("v", String.valueOf(value));
            }
            return o;
        }

        static Bind fromJson(JsonObject o) {
            int i = o.get("i").getAsInt();
            String s = o.has("s2") ? o.get("s2").getAsString() : o.get("s").getAsString();
            Object v = null;
            if (o.has("v") && !o.get("v").isJsonNull()) {
                com.google.gson.JsonPrimitive p = o.get("v").getAsJsonPrimitive();
                if (p.isNumber()) {
                    v = p.getAsNumber();
                } else if (p.isBoolean()) {
                    v = p.getAsBoolean();
                } else {
                    v = p.getAsString();
                }
            }
            return new Bind(i, s, v);
        }
    }

    /** One journalled statement plus its captured binds. */
    static final class JournalEntry {
        final String sql;
        final List<Bind> binds;
        /** Column names for an INSERT, positionally aligned with {@link #binds}; empty otherwise. */
        final List<String> columns;
        /** Target table as recorded, bare or prefixed. */
        final String table;
        int attempts;

        JournalEntry(String sql, List<Bind> binds, List<String> columns, String table) {
            this.sql = sql;
            this.binds = binds == null ? new ArrayList<>() : new ArrayList<>(binds);
            this.columns = columns == null ? new ArrayList<>() : columns;
            this.table = table;
        }

        /**
         * Value of a named column, read from the positionally-aligned binds.
         *
         * @param column lowercase column name
         * @return the bound value as a string, or null if the column is absent or unbound
         */
        private String valueOf(String column) {
            int idx = columns.indexOf(column);
            if (idx < 0) {
                return null;
            }
            // Binds are 1-based and may arrive out of order, so match on the recorded index rather
            // than assuming the setter calls happened left to right.
            for (Bind b : binds) {
                if (b.index == idx + 1) {
                    return b.value == null ? null : String.valueOf(b.value);
                }
            }
            return null;
        }

        /**
         * This row's own identity as a parent, for dependents to match against.
         *
         * @return {@code parentTable#id}, or null if this row cannot be anyone's parent
         */
        String parentKey() {
            if (table == null || !LoreTableDependencies.isParent(table)) {
                return null;
            }
            String id = valueOf("id");
            if (id == null) {
                return null;
            }
            return LoreTableDependencies.canonicalParent(table) + "#" + id;
        }

        /**
         * Parent rows this row depends on, one key per declared foreign key that is actually bound.
         *
         * @return keys in {@code parentTable#id} form; empty when this row has no parents
         */
        List<String> parentRefs() {
            List<String> refs = new ArrayList<>();
            if (table == null || columns.isEmpty()) {
                return refs;
            }
            for (LoreTableDependencies.Dep dep : LoreTableDependencies.parentsOf(table)) {
                String value = valueOf(dep.column);
                if (value != null) {
                    refs.add(LoreTableDependencies.canonicalParent(dep.parentTable) + "#" + value);
                }
            }
            return refs;
        }

        /**
         * Rewrite foreign-key binds whose parent row was found in the primary under another id (#2105).
         * Changes the entry itself, so a later retry and the persisted journal keep the new id.
         *
         * @param remapped {@code parentTable#oldId} to the id already in the primary
         * @return true when a bind changed
         */
        boolean remapRefs(Map<String, String> remapped) {
            if (remapped.isEmpty() || table == null || columns.isEmpty()) {
                return false;
            }
            boolean changed = false;
            for (LoreTableDependencies.Dep dep : LoreTableDependencies.parentsOf(table)) {
                String value = valueOf(dep.column);
                if (value == null) continue;
                String to = remapped.get(LoreTableDependencies.canonicalParent(dep.parentTable) + "#" + value);
                if (to == null) continue;
                int idx = columns.indexOf(dep.column) + 1;
                for (int i = 0; i < binds.size(); i++) {
                    Bind b = binds.get(i);
                    if (b.index == idx) {
                        binds.set(i, new Bind(idx, b.setter, to));
                        changed = true;
                    }
                }
            }
            return changed;
        }

        /**
         * First parent reference present in the given set.
         *
         * @param keys parent keys to test against
         * @return the matching key, or null if this row depends on none of them
         */
        String firstRefIn(Set<String> keys) {
            if (keys.isEmpty()) {
                return null;
            }
            for (String ref : parentRefs()) {
                if (keys.contains(ref)) {
                    return ref;
                }
            }
            return null;
        }

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("sql", sql);
            o.addProperty("attempts", attempts);
            if (table != null) {
                o.addProperty("table", table);
            }
            if (!columns.isEmpty()) {
                JsonArray cols = new JsonArray();
                for (String c : columns) {
                    cols.add(c);
                }
                o.add("columns", cols);
            }
            JsonArray arr = new JsonArray();
            for (Bind b : binds) {
                arr.add(b.toJson());
            }
            o.add("binds", arr);
            return o;
        }

        static JournalEntry fromJson(JsonObject o) {
            List<Bind> binds = new ArrayList<>();
            JsonArray arr = o.getAsJsonArray("binds");
            for (int i = 0; i < arr.size(); i++) {
                binds.add(Bind.fromJson(arr.get(i).getAsJsonObject()));
            }
            String sql = o.get("sql").getAsString();
            // Journals written before #1833's dependency awareness carry neither field. Re-derive both
            // from the SQL rather than treating an older entry as dependency-free, which would let it
            // replay with exactly the orphaning behaviour this change removes.
            List<String> columns = new ArrayList<>();
            if (o.has("columns")) {
                JsonArray cols = o.getAsJsonArray("columns");
                for (int i = 0; i < cols.size(); i++) {
                    columns.add(cols.get(i).getAsString());
                }
            } else {
                columns = extractColumns(sql);
            }
            String table = o.has("table") ? o.get("table").getAsString() : extractTable(sql);
            JournalEntry e = new JournalEntry(sql, binds, columns, table);
            e.attempts = o.has("attempts") ? o.get("attempts").getAsInt() : 0;
            return e;
        }
    }
}
