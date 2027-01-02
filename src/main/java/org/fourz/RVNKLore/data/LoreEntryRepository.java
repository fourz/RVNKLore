package org.fourz.RVNKLore.data;

import org.fourz.RVNKLore.util.Submitter;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.data.DatabaseHelper;
import org.fourz.rvnkcore.data.FallbackTracker;
import org.fourz.rvnkcore.util.log.LogManager;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.lore.LoreType;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;

import java.sql.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * Repository for Lore Entry database operations
 *
 * This repository manages the creation, retrieval, and updating of lore entries
 * using the lore_entry, lore_submission, and specialized tables (e.g., lore_item).
 *
 * All methods return CompletableFuture<T> for async operations per RVNKCore standard.
 *
 * Authorship (#899, #2114): submitter_uuid holds one of three kinds, see {@link org.fourz.RVNKLore.util.Submitter}:
 * a player's UUID (shown as the current name, so a rename never breaks attribution); the nil UUID
 * {@code 00000000-0000-0000-0000-000000000000} for server-made entries (shown as "Server"); or the
 * text of a named author who is not a player (an in-story author such as "The Hat", or a tool label
 * such as "rest-mint"), shown as written. New code never stores a player name; the one-time repair
 * {@code /lore debug submitters} maps old name rows to UUIDs and "Server" rows to the nil UUID.
 */
public class LoreEntryRepository implements ILoreEntryRepository {
    @SuppressWarnings("unused")
    private final RVNKLore plugin;
    private final LogManager logger;
    private final DatabaseConnection dbConnection;
    private final DatabaseHelper dbHelper;
    private final JSONParser jsonParser;
    private final FallbackTracker fallbackTracker;

    public LoreEntryRepository(RVNKLore plugin, DatabaseConnection dbConnection) {
        this.plugin = plugin;
        this.dbConnection = dbConnection;
        this.dbHelper = new DatabaseHelper(plugin);
        this.logger = LogManager.getInstance(plugin, "LoreEntryRepository");
        this.jsonParser = new JSONParser();
        this.fallbackTracker = new FallbackTracker(
                plugin.getConfig().getInt("database.fallback.maxFailuresBeforeFallback", 3),
                plugin.getConfig().getInt("database.fallback.recoveryTimeMinutes", 5) * 60 * 1000L,
                LogManager.getInstance(plugin, "FallbackTracker"));
    }

    /** Helper to get prefixed table name */
    private String t(String baseName) {
        return dbConnection.table(baseName);
    }

    /**
     * Add a new lore entry to the database with submission and specialized records.
     *
     * This method inserts data in three steps within a single transaction:
     * 1. Inserts the base lore_entry record
     * 2. Inserts specialized type-specific record (e.g., lore_item for ITEM type)
     * 3. Creates the initial lore_submission version record
     *
     * @param entry The lore entry to add
     * @return CompletableFuture that completes with true if successful, false otherwise
     */
    @Override
    public CompletableFuture<Boolean> addLoreEntry(LoreEntry entry) {
        return CompletableFuture.supplyAsync(() -> {
            // A missing material on an ITEM entry is a validation problem, not a DB failure.
            // Reject it up front with a single WARN so it doesn't reach insertLoreItem, throw,
            // and get logged as a full ERROR stack trace on every occurrence (#1417).
            if (entry.getType() == LoreType.ITEM) {
                String material = entry.getMetadata("material");
                if (material == null || material.trim().isEmpty()) {
                    logger.warning("Skipping ITEM lore entry without a material: " + entry.getName());
                    return false;
                }
            }
            try (Connection conn = dbConnection.getConnection()) {
                conn.setAutoCommit(false);

                try {
                    // Step 1: Insert base lore_entry record
                    String entryId = insertLoreEntry(entry, conn);
                    if (entryId == null) {
                        throw new SQLException("Failed to insert base lore entry record");
                    }

                    // Step 2: Insert specialized type-specific record if applicable
                    if (entry.getType() == LoreType.ITEM) {
                        boolean itemInserted = insertLoreItem(entryId, entry, conn);
                        if (!itemInserted) {
                            throw new SQLException("Failed to insert lore item record");
                        }
                    }

                    // Step 3: Create initial submission version
                    boolean submissionCreated = insertLoreSubmission(entryId, entry, conn, 1);
                    if (!submissionCreated) {
                        throw new SQLException("Failed to create initial submission record");
                    }

                    // All operations succeeded, commit transaction
                    conn.commit();
                    return true;
                } catch (SQLException e) {
                    conn.rollback();
                    if (e instanceof java.sql.SQLIntegrityConstraintViolationException) {
                        logger.debug("Duplicate entry rejected: " + entry.getName() + " (" + entry.getType() + ")");
                    } else {
                        logger.error("Failed to add lore entry to database", e);
                    }
                    return false;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                logger.error("Transaction error when adding lore entry", e);
                return false;
            }
        });
    }

    /**
     * Update an entry and its current submission
     *
     * @param entry The lore entry to update
     * @return CompletableFuture that completes with true if successful, false otherwise
     */
    @Override
    public CompletableFuture<Boolean> updateLoreEntry(LoreEntry entry) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = dbConnection.getConnection()) {
                conn.setAutoCommit(false);

                try {
                    // Step 1: Update base lore_entry record
                    String updateEntrySql = "UPDATE " + t("lore_entry") + " SET name = ? WHERE id = ?";
                    int rowsAffected = dbHelper.executeUpdateOn(conn, updateEntrySql, stmt -> {
                        stmt.setString(1, entry.getName());
                        stmt.setString(2, entry.getId());
                    });
                    if (rowsAffected == 0) {
                        throw new SQLException("Failed to update lore entry record");
                    }

                    // Step 2: Update specialized record if applicable
                    if (entry.getType() == LoreType.ITEM) {
                        String updateItemSql = "UPDATE " + t("lore_item") + " SET name = ?, nbt_data = ? WHERE lore_entry_id = ?";
                        dbHelper.executeUpdateOn(conn, updateItemSql, stmt -> {
                            stmt.setString(1, entry.getName());
                            stmt.setString(2, entry.getNbtData());
                            stmt.setString(3, entry.getId());
                        });
                    }

                    // Step 3: Get next version number
                    int nextVersion = getNextVersionNumber(entry.getId(), conn);

                    // Step 4: Mark existing current version as not current
                    String updateCurrentSql = "UPDATE " + t("lore_submission") + " SET is_current_version = FALSE " +
                                              "WHERE entry_id = ? AND is_current_version = TRUE";
                    dbHelper.executeUpdateOn(conn, updateCurrentSql, stmt -> stmt.setString(1, entry.getId()));

                    // Step 5: Create new submission version with incremented version number
                    boolean submissionCreated = insertLoreSubmission(entry.getId(), entry, conn, nextVersion);
                    if (!submissionCreated) {
                        throw new SQLException("Failed to create new submission version");
                    }

                    // All operations succeeded, commit transaction
                    conn.commit();
                    return true;
                } catch (SQLException e) {
                    conn.rollback();
                    logger.error("Failed to update lore entry in database", e);
                    return false;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                logger.error("Transaction error when updating lore entry", e);
                return false;
            }
        });
    }

    /**
     * Delete a lore entry by ID
     *
     * @param id The UUID of the entry to delete
     * @return CompletableFuture that completes with true if successful, false otherwise
     */
    @Override
    public CompletableFuture<Boolean> deleteLoreEntry(UUID id) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = dbConnection.getConnection()) {
                conn.setAutoCommit(false);

                try {
                    // lore_submission and lore_item still cascade — they stay co-located with
                    // lore_entry in the cluster pool, so their FKs are untouched.
                    //
                    // lore_location, lore_discovery and lore_map do NOT cascade any more. Their FKs
                    // into lore_entry were dropped in #1839 because a foreign key cannot span
                    // databases and those tables stay per-server for the #1834 split. Their rows
                    // must be removed here or they orphan. Local rows go first: if the entry delete
                    // then fails and rolls back, we have removed satellite rows for an entry that
                    // still exists, which a re-run repairs — the reverse would leave orphans
                    // pointing at nothing with no way to find them.
                    String entryIdText = id.toString();
                    dbHelper.executeUpdateOn(conn, "DELETE FROM " + t("lore_location")
                            + " WHERE entry_id = ?", stmt -> stmt.setString(1, entryIdText));
                    dbHelper.executeUpdateOn(conn, "DELETE FROM " + t("lore_discovery")
                            + " WHERE entry_id = ?", stmt -> stmt.setString(1, entryIdText));
                    // Matches the old ON DELETE SET NULL: the map survives, it just loses its link.
                    dbHelper.executeUpdateOn(conn, "UPDATE " + t("lore_map")
                            + " SET lore_entry_id = NULL WHERE lore_entry_id = ?",
                            stmt -> stmt.setString(1, entryIdText));

                    String sql = "DELETE FROM " + t("lore_entry") + " WHERE id = ?";

                    {
                        int rowsAffected = dbHelper.executeUpdateOn(conn, sql,
                                stmt -> stmt.setString(1, id.toString()));

                        if (rowsAffected == 0) {
                            logger.warning("No lore entry found with ID: " + id);
                            conn.rollback();
                            return false;
                        }

                        conn.commit();
                        return true;
                    }
                } catch (SQLException e) {
                    conn.rollback();
                    logger.error("Failed to delete lore entry: " + id, e);
                    return false;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                logger.error("Transaction error when deleting lore entry: " + id, e);
                return false;
            }
        });
    }

    /**
     * Get a lore entry by its ID
     *
     * @param id The ID of the lore entry to retrieve
     * @return CompletableFuture that completes with Optional containing the lore entry, or empty if not found
     */
    @Override
    public CompletableFuture<Optional<LoreEntry>> getLoreEntryById(String id) {
        return CompletableFuture.supplyAsync(() -> {
            String sql = "SELECT e.id, e.entry_type, e.name, s.content, s.submitter_uuid, " +
                         "s.approval_status, s.status, s.visibility, s.created_at " +
                         "FROM " + t("lore_entry") + " e " +
                         "JOIN " + t("lore_submission") + " s ON e.id = s.entry_id " +
                         "WHERE e.id = ? AND s.is_current_version = TRUE";

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql)) {

                stmt.setString(1, id);

                try (ResultSet rs = stmt.executeQuery()) {
                    if (rs.next()) {
                        return Optional.of(resultSetToLoreEntry(rs, conn));
                    }
                }
            } catch (SQLException e) {
                logger.error("Error retrieving lore entry by ID: " + id, e);
            }

            return Optional.empty();
        });
    }

    /**
     * Get all lore entries from the database
     *
     * @return CompletableFuture that completes with a list of all lore entries
     */
    @Override
    public CompletableFuture<List<LoreEntry>> getAllLoreEntries() {
        return CompletableFuture.supplyAsync(() -> {
            List<LoreEntry> entries = new ArrayList<>();

            // FIXED bug-03: Added DISTINCT to prevent duplicate entries
            String sql = "SELECT DISTINCT e.id, e.entry_type, e.name, s.content, s.submitter_uuid, " +
                         "s.approval_status, s.status, s.visibility, s.created_at " +
                         "FROM " + t("lore_entry") + " e " +
                         "JOIN " + t("lore_submission") + " s ON e.id = s.entry_id " +
                         "WHERE s.is_current_version = TRUE AND s.status != 'ARCHIVED'";

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql);
                 ResultSet rs = stmt.executeQuery()) {

                while (rs.next()) {
                    entries.add(resultSetToLoreEntry(rs, conn));
                }
            } catch (SQLException e) {
                logger.error("Error retrieving all lore entries", e);
            }

            return entries;
        });
    }

    /**
     * Get lore entries by type
     *
     * @param type The type of lore entries to retrieve
     * @return CompletableFuture that completes with a list of matching lore entries
     */
    @Override
    public CompletableFuture<List<LoreEntry>> getLoreEntriesByType(LoreType type) {
        return CompletableFuture.supplyAsync(() -> {
            List<LoreEntry> entries = new ArrayList<>();

            // FIXED bug-03: Added DISTINCT to prevent duplicate entries
            String sql = "SELECT DISTINCT e.id, e.entry_type, e.name, s.content, s.submitter_uuid, " +
                         "s.approval_status, s.status, s.visibility, s.created_at " +
                         "FROM " + t("lore_entry") + " e " +
                         "JOIN " + t("lore_submission") + " s ON e.id = s.entry_id " +
                         "WHERE e.entry_type = ? AND s.is_current_version = TRUE AND s.status != 'ARCHIVED'";

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql)) {

                stmt.setString(1, type.name());

                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        entries.add(resultSetToLoreEntry(rs, conn));
                    }
                }
            } catch (SQLException e) {
                logger.error("Error retrieving lore entries by type: " + type, e);
            }

            return entries;
        });
    }

    /**
     * Search lore entries by keyword in name or description
     *
     * @param keyword The keyword to search for
     * @return CompletableFuture that completes with a list of matching lore entries
     */
    @Override
    public CompletableFuture<List<LoreEntry>> searchLoreEntries(String keyword) {
        return CompletableFuture.supplyAsync(() -> {
            List<LoreEntry> entries = new ArrayList<>();

            if (keyword == null || keyword.trim().isEmpty()) {
                return entries;
            }

            String escaped = keyword.trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
            String searchPattern = "%" + escaped + "%";

            // FIXED bug-03: Added DISTINCT to prevent duplicate entries
            String sql = "SELECT DISTINCT e.id, e.entry_type, e.name, s.content, s.submitter_uuid, " +
                         "s.approval_status, s.status, s.visibility, s.created_at " +
                         "FROM " + t("lore_entry") + " e " +
                         "JOIN " + t("lore_submission") + " s ON e.id = s.entry_id " +
                         "WHERE s.is_current_version = TRUE AND s.status != 'ARCHIVED' " +
                         "AND (e.name LIKE ? ESCAPE '\\' OR s.content LIKE ? ESCAPE '\\')";

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql)) {

                stmt.setString(1, searchPattern);
                stmt.setString(2, searchPattern);

                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        entries.add(resultSetToLoreEntry(rs, conn));
                    }
                }
            } catch (SQLException e) {
                logger.error("Error searching lore entries for: " + keyword, e);
            }

            return entries;
        });
    }

    /**
     * Get the total count of lore entries
     *
     * @return CompletableFuture that completes with the count of entries
     */
    @Override
    public CompletableFuture<Integer> getEntryCount() {
        return CompletableFuture.supplyAsync(() -> {
            int count = 0;
            String sql = "SELECT COUNT(*) FROM " + t("lore_entry");

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql);
                 ResultSet rs = stmt.executeQuery()) {

                if (rs.next()) {
                    count = rs.getInt(1);
                }
            } catch (SQLException e) {
                logger.error("Error counting lore entries", e);
            }

            return count;
        });
    }

    /**
     * Get all submissions for a lore entry
     *
     * @param entryId The ID of the lore entry
     * @return CompletableFuture that completes with a list of submission metadata
     */
    @Override
    public CompletableFuture<List<Map<String, Object>>> getLoreSubmissions(String entryId) {
        return CompletableFuture.supplyAsync(() -> {
            List<Map<String, Object>> submissions = new ArrayList<>();

            String sql = "SELECT id, content_version, submitter_uuid, created_at, " +
                         "approval_status, is_current_version " +
                         "FROM " + t("lore_submission") + " " +
                         "WHERE entry_id = ? " +
                         "ORDER BY content_version DESC";

            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql)) {

                stmt.setString(1, entryId);

                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> submission = new HashMap<>();
                        submission.put("id", rs.getInt("id"));
                        submission.put("version", rs.getInt("content_version"));
                        submission.put("submitter", rs.getString("submitter_uuid"));
                        submission.put("date", rs.getTimestamp("created_at"));
                        submission.put("status", rs.getString("approval_status"));
                        submission.put("isCurrent", rs.getBoolean("is_current_version"));

                        submissions.add(submission);
                    }
                }
            } catch (SQLException e) {
                logger.error("Error retrieving lore submissions for entry: " + entryId, e);
            }

            return submissions;
        });
    }

    /**
     * Approve a lore entry
     *
     * @param entryId The ID of the entry to approve
     * @param approvedBy The UUID of the player who approved the entry
     * @return CompletableFuture that completes with true if successful, false otherwise
     */
    @Override
    public CompletableFuture<Boolean> rejectLoreEntry(String entryId) {
        return rejectLoreEntry(entryId, null);
    }

    @Override
    public CompletableFuture<Boolean> rejectLoreEntry(String entryId, String reason) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = dbConnection.getConnection()) {
                conn.setAutoCommit(false);
                try {
                    String sql = "UPDATE " + t("lore_submission") + " " +
                                 "SET approval_status = 'REJECTED', approved_at = CURRENT_TIMESTAMP, rejection_reason = ? " +
                                 "WHERE entry_id = ? AND is_current_version = TRUE";
                    int rowsAffected = dbHelper.executeUpdateOn(conn, sql, stmt -> {
                        stmt.setString(1, reason);
                        stmt.setString(2, entryId);
                    });
                    if (rowsAffected == 0) {
                        throw new java.sql.SQLException("No current submission found for entry: " + entryId);
                    }
                    conn.commit();
                    return true;
                } catch (java.sql.SQLException e) {
                    conn.rollback();
                    logger.error("Failed to reject lore entry: " + entryId, e);
                    return false;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (java.sql.SQLException e) {
                logger.error("Database connection error rejecting lore entry: " + entryId, e);
                return false;
            }
        });
    }

    public CompletableFuture<Boolean> approveLoreEntry(String entryId, String approvedBy) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = dbConnection.getConnection()) {
                conn.setAutoCommit(false);

                try {
                    String sql = "UPDATE " + t("lore_submission") + " " +
                                 "SET approval_status = 'APPROVED', approved_by = ?, approved_at = CURRENT_TIMESTAMP " +
                                 "WHERE entry_id = ? AND is_current_version = TRUE";

                    int rowsAffected = dbHelper.executeUpdateOn(conn, sql, stmt -> {
                        stmt.setString(1, approvedBy);
                        stmt.setString(2, entryId);
                    });
                    if (rowsAffected == 0) {
                        throw new SQLException("No current submission found for entry: " + entryId);
                    }

                    conn.commit();
                    return true;
                } catch (SQLException e) {
                    conn.rollback();
                    logger.error("Failed to approve lore entry: " + entryId, e);
                    return false;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                logger.error("Transaction error when approving lore entry: " + entryId, e);
                return false;
            }
        });
    }

    /**
     * Check if the repository is operating in fallback mode.
     * Delegates to the FallbackTracker which manages failure counting and recovery.
     *
     * @return true if in fallback mode due to database connectivity issues
     */
    @Override
    public boolean isInFallbackMode() {
        return fallbackTracker.isInFallbackMode();
    }

    // ==================== Private Helper Methods ====================

    /**
     * Insert a base lore entry record
     *
     * @param entry The lore entry to insert
     * @param conn  The database connection
     * @return The generated entry ID string, or null if insert failed
     * @throws SQLException If a database error occurs
     */
    private String insertLoreEntry(LoreEntry entry, Connection conn) throws SQLException {
        // Use provided UUID string as primary key
        String sql = "INSERT INTO " + t("lore_entry") + " (id, entry_type, name) VALUES (?, ?, ?)";
        try {
            int affected = dbHelper.executeUpdateOn(conn, sql, stmt -> {
                stmt.setString(1, entry.getId());
                stmt.setString(2, entry.getType().name());
                stmt.setString(3, entry.getName());
            });
            return affected > 0 ? entry.getId() : null;
        } catch (java.sql.SQLIntegrityConstraintViolationException e) {
            entry.addMetadata("validation_errors",
                "A " + entry.getType().name() + " entry named '" + entry.getName() + "' already exists.");
            throw e;
        }
    }

    /**
     * Insert a lore item record for entries of type ITEM
     *
     * @param entryId The parent lore entry UUID
     * @param entry   The lore entry containing item data
     * @param conn    The database connection
     * @return true if successful, false otherwise
     * @throws SQLException If a database error occurs
     */
    private boolean insertLoreItem(String entryId, LoreEntry entry, Connection conn) throws SQLException {
        String material = entry.getMetadata("material");
        if (material == null || material.trim().isEmpty()) {
            logger.warning("Material is required for lore item entry: " + entry.getName());
            throw new SQLException("Material is required for lore item entry");
        }
        String itemType = entry.getMetadata("item_type") != null ? entry.getMetadata("item_type") : "STANDARD";
        String rarity = entry.getMetadata("rarity") != null ? entry.getMetadata("rarity") : "COMMON";
        boolean obtainable = entry.getMetadata("is_obtainable") == null || Boolean.parseBoolean(entry.getMetadata("is_obtainable"));
        String nbtData = entry.getNbtData();
        // Library lectern books carry their page text; store it where minted books keep theirs (#1501).
        String itemProperties = buildBookItemPropertiesJson(entry);

        // Upsert: update if a row already exists for this lore_entry_id (handles orphaned rows
        // from prior incomplete transactions), otherwise insert fresh.
        String checkSql = "SELECT COUNT(*) FROM " + t("lore_item") + " WHERE lore_entry_id = ?";
        try (PreparedStatement check = conn.prepareStatement(checkSql)) {
            check.setString(1, entryId);
            try (ResultSet rs = check.executeQuery()) {
                if (rs.next() && rs.getInt(1) > 0) {
                    logger.debug("lore_item row exists for entry " + entryId + " - updating instead of inserting");
                    // item_properties is written only when this entry carries book pages, so an
                    // upsert of an unrelated item never clobbers properties set elsewhere (#1501).
                    String updateSql = "UPDATE " + t("lore_item") +
                        " SET name = ?, material = ?, item_type = ?, rarity = ?, is_obtainable = ?, nbt_data = ?" +
                        (itemProperties != null ? ", item_properties = ?" : "") +
                        " WHERE lore_entry_id = ?";
                    return dbHelper.executeUpdateOn(conn, updateSql, stmt -> {
                        int i = 1;
                        stmt.setString(i++, entry.getName());
                        stmt.setString(i++, material);
                        stmt.setString(i++, itemType);
                        stmt.setString(i++, rarity);
                        stmt.setBoolean(i++, obtainable);
                        stmt.setString(i++, nbtData);
                        if (itemProperties != null) stmt.setString(i++, itemProperties);
                        stmt.setString(i, entryId);
                    }) > 0;
                }
            }
        }

        String sql = "INSERT INTO " + t("lore_item") +
            " (lore_entry_id, name, material, item_type, rarity, is_obtainable, nbt_data, item_properties)" +
            " VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        return dbHelper.executeUpdateOn(conn, sql, stmt -> {
            stmt.setString(1, entryId);
            stmt.setString(2, entry.getName());
            stmt.setString(3, material);
            stmt.setString(4, itemType);
            stmt.setString(5, rarity);
            stmt.setBoolean(6, obtainable);
            stmt.setString(7, nbtData);
            stmt.setString(8, itemProperties);
        }) > 0;
    }

    /**
     * Build the lore_item.item_properties JSON for an entry that carries written-book pages.
     *
     * <p>The shape matches what {@code ItemRepository} writes for minted books:
     * {@code {"pages":["page 1","page 2"]}}. Returns null when the entry carries no pages, so
     * callers leave item_properties untouched (#1501).</p>
     */
    @SuppressWarnings("unchecked")
    static String buildBookItemPropertiesJson(LoreEntry entry) {
        List<String> pages = entry != null ? entry.getBookPages() : null;
        if (pages == null || pages.isEmpty()) {
            return null;
        }
        JSONObject json = new JSONObject();
        json.put("pages", new ArrayList<>(pages));
        return json.toJSONString();
    }

    /**
     * Get the next version number for a lore entry
     *
     * @param entryId The entry ID
     * @param conn The database connection
     * @return The next version number
     * @throws SQLException If a database error occurs
     */
    private int getNextVersionNumber(String entryId, Connection conn) throws SQLException {
        String sql = "SELECT MAX(content_version) FROM " + t("lore_submission") + " WHERE entry_id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, entryId);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1) + 1;
                }
            }
        }
        return 1; // Default to version 1 if no existing versions
    }

    /**
     * Insert the initial submission record for a lore entry
     *
     * FIXED bug-01: Added version parameter to create versioned slugs to avoid UNIQUE constraint violations
     * FIXED issue-899: submitter_uuid now stores UUID strings, not player names
     *
     * @param entryId The parent lore entry ID
     * @param entry The lore entry
     * @param conn The database connection
     * @param version The content version number
     * @return true if successful, false otherwise
     * @throws SQLException If a database error occurs
     */
    @SuppressWarnings("unchecked")
    private boolean insertLoreSubmission(String entryId, LoreEntry entry, Connection conn, int version) throws SQLException {
        // #2100: write the entry's approval status. Without it the column default (PENDING) applied, so an entry
        // pre-approved by rvnklore.approve.own (or a new version of an approved entry) reloaded as PENDING after
        // a restart while the cache said APPROVED.
        String approval = approvalStatusForInsert(entry.getApprovalStatus());
        boolean approvedNow = "APPROVED".equals(approval);
        String sql = "INSERT INTO " + t("lore_submission") + " (entry_id, submitter_uuid, content, slug, content_version, is_current_version, approval_status, approved_by, approved_at) VALUES (?, ?, ?, ?, ?, TRUE, ?, ?, "
                + (approvedNow ? "CURRENT_TIMESTAMP" : "NULL") + ")";
        return dbHelper.executeUpdateOn(conn, sql, stmt -> {
            stmt.setString(1, entryId);
            // #2114: a player's UUID, Submitter.SYSTEM, or a non-player author's text; never empty
            String submitter = entry.getSubmittedBy();
            if (submitter == null || submitter.trim().isEmpty() || Submitter.isSystem(submitter)) {
                submitter = Submitter.SYSTEM;
            }
            stmt.setString(2, submitter);
            // Build content JSON manually
            JSONObject content = new JSONObject();
            content.put("description", entry.getDescription());
            content.put("nbt_data", entry.getNbtData());
            // Include location if available.
            //
            // Reads the STORED form, not getLocation() (#1366). getLocation() returns null while
            // the world is unloaded, so an entry in alphac/koz/zeal that was loaded, edited for
            // any unrelated reason and saved again lost its coordinates here — silently, and for
            // good, because the write is what the next read parses. The reader below already
            // handles an unresolvable world by deferring it; only the writer still insisted on a
            // live World handle that the varchar column never needed.
            LoreEntry.StoredLocation loc = entry.getStoredLocation();
            if (loc != null) {
                JSONObject locJson = new JSONObject();
                locJson.put("world", loc.world());
                locJson.put("x", loc.x());
                locJson.put("y", loc.y());
                locJson.put("z", loc.z());
                content.put("location", locJson);
            }
            // Include metadata, NESTED under "metadata" — which is what this class's own reader
            // expects (see the content.containsKey("metadata") branch), and what LoreEntry.toJson()
            // and LoreExporter already emit. Writing the pairs at the top level instead meant no
            // metadata written through this path was ever read back.
            Map<String, String> metadata = entry.getAllMetadata();
            if (metadata != null && !metadata.isEmpty()) {
                JSONObject metaJson = new JSONObject();
                metaJson.putAll(metadata);
                content.put("metadata", metaJson);
            }
            stmt.setString(3, content.toJSONString());
            // Generate and set versioned slug to avoid UNIQUE constraint violations.
            // Append entry ID prefix to ensure uniqueness across entries with the same name
            // (e.g. multiple death entries for the same player — bug-LO-01).
            String slug = generateVersionedSlug(entry.getName(), version) + "-" + entryId.substring(0, Math.min(8, entryId.length()));
            stmt.setString(4, slug);
            stmt.setInt(5, version);
            stmt.setString(6, approval);
            stmt.setString(7, approvedNow ? submitter : null);
        }) > 0;
    }

    /** #2100: APPROVED, REJECTED or PENDING (the default, also for null or unknown values). */
    static String approvalStatusForInsert(String status) {
        if (status == null) return "PENDING";
        String s = status.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (s) {
            case "APPROVED", "REJECTED" -> s;
            default -> "PENDING";
        };
    }

    /**
     * Generate a versioned URL-friendly slug from a name
     * FIXED bug-01: Slugs are now versioned to avoid UNIQUE constraint violations
     *
     * @param name The entry name
     * @param version The content version
     * @return A versioned slug string
     */
    private String generateVersionedSlug(String name, int version) {
        if (name == null) return "";
        String baseSlug = name.trim().toLowerCase()
            .replaceAll("[^a-z0-9\\s-]", "") // Remove invalid chars
            .replaceAll("\\s+", "-")         // Replace whitespace with hyphens
            .replaceAll("-+", "-")           // Remove multiple hyphens
            .replaceAll("^-|-$", "");        // Trim leading/trailing hyphens

        // For version 1, use base slug without suffix for backward compatibility
        // For version 2+, append version to ensure uniqueness
        return version == 1 ? baseSlug : baseSlug + "-v" + version;
    }

    /**
     * Convert a database result set to a LoreEntry object
     *
     * FIXED issue-899: submitter_uuid column now expected to contain UUID strings.
     * Legacy entries may contain player names; these are preserved in the LoreEntry.submittedBy field
     * but should not occur in new data.
     *
     * @param rs The result set containing lore entry data
     * @param conn The database connection
     * @return The populated LoreEntry object
     * @throws SQLException If a database error occurs
     */
    private LoreEntry resultSetToLoreEntry(ResultSet rs, Connection conn) throws SQLException {
        String id = rs.getString("id");
        String typeName = rs.getString("entry_type");
        String name = rs.getString("name");
        String contentJson = rs.getString("content");
        String submittedBy = rs.getString("submitter_uuid");
        String approvalStatus = rs.getString("approval_status");
        boolean approved = "APPROVED".equalsIgnoreCase(approvalStatus);
        String status = rs.getString("status");
        String visibility = rs.getString("visibility");
        Timestamp createdAt = rs.getTimestamp("created_at");

        LoreType type;
        try {
            type = LoreType.valueOf(typeName);
        } catch (IllegalArgumentException e) {
            // Default to an existing type if the enum value is not found
            type = LoreType.GENERIC;
            logger.warning("Unknown lore type: " + typeName + ", defaulting to GENERIC");
        }

        String description = null;
        String nbtData = null;
        Location location = null;
        // Held when the world is not loaded yet, so the coordinates survive to be resolved later
        // instead of being dropped on the floor (#1953).
        String deferredWorld = null;
        double deferredX = 0;
        double deferredY = 0;
        double deferredZ = 0;
        java.util.Map<String, String> metadata = null;

        // Parse the content JSON (with null/empty check)
        if (contentJson != null && !contentJson.trim().isEmpty()) {
            try {
                JSONObject content = (JSONObject) jsonParser.parse(contentJson);
                if (content != null) {
                    description = (String) content.get("description");
                    nbtData = (String) content.get("nbt_data");

                    // Extract location if available.
                    //
                    // An unloaded world is NOT a reason to discard the coordinates (#1953). Entries
                    // are parsed during enable, before RVNKWorlds activates the custom worlds, so
                    // this branch used to null out the location of every entry in alphac, zeal and
                    // friends — silently, and permanently, because the parsed entry is cached.
                    // Proximity discovery then skipped them forever with nothing logged anywhere.
                    if (content.containsKey("location")) {
                        JSONObject locJson = (JSONObject) content.get("location");
                        String worldName = (String) locJson.get("world");
                        double x = ((Number) locJson.get("x")).doubleValue();
                        double y = ((Number) locJson.get("y")).doubleValue();
                        double z = ((Number) locJson.get("z")).doubleValue();

                        World world = (worldName != null) ? Bukkit.getWorld(worldName) : null;
                        if (world != null) {
                            location = new Location(world, x, y, z);
                        } else if (worldName != null) {
                            deferredWorld = worldName;
                            deferredX = x;
                            deferredY = y;
                            deferredZ = z;
                        }
                    }

                    // Extract metadata if available
                    if (content.containsKey("metadata")) {
                        JSONObject metaJson = (JSONObject) content.get("metadata");
                        if (metaJson != null) {
                            metadata = new java.util.HashMap<>();
                            for (Object key : metaJson.keySet()) {
                                Object val = metaJson.get(key);
                                if (val != null) {
                                    metadata.put((String) key, val.toString());
                                }
                            }
                        }
                    }
                }
            } catch (ParseException e) {
                logger.warning("Skipping malformed JSON content for lore entry ID: " + id);
            }
        }

        // Create the LoreEntry object
        LoreEntry entry = new LoreEntry(
            id,
            type,
            name,
            description,
            nbtData,
            location,
            submittedBy,
            approved,
            createdAt != null ? createdAt.toString() : null
        );

        // Coordinates whose world was not up at parse time — resolved on first getLocation() once
        // the world exists, so enable order stops deciding whether this entry has a location.
        if (deferredWorld != null) {
            entry.setDeferredLocation(deferredWorld, deferredX, deferredY, deferredZ);
        }

        // Populate metadata from JSON content
        if (metadata != null) {
            for (java.util.Map.Entry<String, String> meta : metadata.entrySet()) {
                entry.addMetadata(meta.getKey(), meta.getValue());
            }
        }

        if (approvalStatus != null) entry.setApprovalStatus(approvalStatus);
        if (status != null) entry.setStatus(status);
        if (visibility != null) entry.setVisibility(visibility);

        return entry;
    }

    /**
     * Update name, description, and/or visibility in-place on the current submission.
     * Does NOT create a new version or alter approval status.
     */
    public CompletableFuture<Boolean> updateLoreEntryInPlace(LoreEntry entry) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = dbConnection.getConnection()) {
                conn.setAutoCommit(false);
                try {
                    // Update base name in lore_entry
                    String updateName = "UPDATE " + t("lore_entry") + " SET name = ? WHERE id = ?";
                    dbHelper.executeUpdateOn(conn, updateName, stmt -> {
                        stmt.setString(1, entry.getName());
                        stmt.setString(2, entry.getId());
                    });

                    // Read current content JSON, patch description, write back
                    String readContent = "SELECT content FROM " + t("lore_submission") +
                                         " WHERE entry_id = ? AND is_current_version = TRUE";
                    String updatedContent = null;
                    try (PreparedStatement stmt = conn.prepareStatement(readContent)) {
                        stmt.setString(1, entry.getId());
                        try (ResultSet rs = stmt.executeQuery()) {
                            if (rs.next()) {
                                String raw = rs.getString("content");
                                JSONObject content;
                                try {
                                    content = (JSONObject) jsonParser.parse(raw != null ? raw : "{}");
                                } catch (org.json.simple.parser.ParseException e) {
                                    content = new JSONObject();
                                }
                                if (entry.getDescription() != null) {
                                    content.put("description", entry.getDescription());
                                }
                                updatedContent = content.toJSONString();
                            }
                        }
                    }

                    if (updatedContent == null) {
                        conn.rollback();
                        logger.warning("updateLoreEntryInPlace: no current submission found for " + entry.getId());
                        return false;
                    }

                    String updateSubmission = "UPDATE " + t("lore_submission") +
                                             " SET content = ?, visibility = ?" +
                                             " WHERE entry_id = ? AND is_current_version = TRUE";
                    final String contentToWrite = updatedContent;
                    dbHelper.executeUpdateOn(conn, updateSubmission, stmt -> {
                        stmt.setString(1, contentToWrite);
                        stmt.setString(2, entry.getVisibility() != null ? entry.getVisibility() : "PUBLIC");
                        stmt.setString(3, entry.getId());
                    });

                    conn.commit();
                    return true;
                } catch (SQLException e) {
                    conn.rollback();
                    logger.error("Failed to update lore entry in-place: " + entry.getId(), e);
                    return false;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                logger.error("Transaction error updating lore entry in-place: " + entry.getId(), e);
                return false;
            }
        });
    }

    public CompletableFuture<Boolean> softDeleteEntry(UUID id) {
        return CompletableFuture.supplyAsync(() -> {
            String sql = "UPDATE " + t("lore_submission") +
                         " SET status = 'ARCHIVED', visibility = 'HIDDEN'" +
                         " WHERE entry_id = ? AND is_current_version = TRUE";
            try {
                int rows = dbHelper.executeUpdate(sql, stmt -> stmt.setString(1, id.toString()));
                if (rows == 0) {
                    logger.warning("softDeleteEntry: no current submission for " + id);
                    return false;
                }
                return true;
            } catch (org.fourz.RVNKLore.exception.LoreException e) {
                logger.error("Failed to soft-delete lore entry: " + id, e);
                return false;
            }
        });
    }

    public CompletableFuture<List<LoreEntry>> getAllLoreEntriesIncludingArchived() {
        return CompletableFuture.supplyAsync(() -> {
            List<LoreEntry> entries = new ArrayList<>();
            String sql = "SELECT DISTINCT e.id, e.entry_type, e.name, s.content, s.submitter_uuid, " +
                         "s.approval_status, s.status, s.visibility, s.created_at " +
                         "FROM " + t("lore_entry") + " e " +
                         "JOIN " + t("lore_submission") + " s ON e.id = s.entry_id " +
                         "WHERE s.is_current_version = TRUE AND s.status = 'ARCHIVED'";
            try (Connection conn = dbConnection.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(sql);
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    entries.add(resultSetToLoreEntry(rs, conn));
                }
            } catch (SQLException e) {
                logger.error("Error retrieving archived lore entries", e);
            }
            return entries;
        });
    }
}
