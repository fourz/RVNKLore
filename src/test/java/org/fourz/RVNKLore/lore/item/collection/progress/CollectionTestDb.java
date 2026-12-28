package org.fourz.RVNKLore.lore.item.collection.progress;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/** SQLite copies of the collection tables the progress store touches (#2870). */
final class CollectionTestDb {

    final String url;

    CollectionTestDb(Path dir) throws SQLException {
        this.url = "jdbc:sqlite:" + dir.resolve("lore.db");
        try (Connection c = connect(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE collection (id INTEGER PRIMARY KEY AUTOINCREMENT, collection_id VARCHAR(255) NOT NULL UNIQUE, "
                    + "name VARCHAR(255) NOT NULL, is_active BOOLEAN DEFAULT 1, created_at BIGINT NOT NULL DEFAULT 0, "
                    + "is_locked BOOLEAN NOT NULL DEFAULT 0)");
            st.execute("CREATE TABLE player_collection_items (id INTEGER PRIMARY KEY AUTOINCREMENT, player_uuid CHAR(36) NOT NULL, "
                    + "collection_id INTEGER NOT NULL, item_id INTEGER NOT NULL, entry_uuid CHAR(36) NULL, "
                    + "discovered_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (player_uuid, collection_id, item_id))");
            st.execute("CREATE TABLE player_collection_progress (id INTEGER PRIMARY KEY AUTOINCREMENT, player_id VARCHAR(36) NOT NULL, "
                    + "collection_id VARCHAR(255) NOT NULL, progress REAL DEFAULT 0.0, completed_at BIGINT, "
                    + "last_updated BIGINT NOT NULL, UNIQUE (player_id, collection_id))");
            st.execute("CREATE TABLE player_reward_claim (id INTEGER PRIMARY KEY AUTOINCREMENT, reward_id INTEGER NOT NULL, "
                    + "player_uuid CHAR(36) NOT NULL, claimed_at BIGINT NOT NULL, UNIQUE (reward_id, player_uuid))");
            st.execute(CollectionProgressStore.stateTableDdl("player_collection_state", "INTEGER PRIMARY KEY AUTOINCREMENT", ""));
        }
    }

    Connection connect() throws SQLException {
        return DriverManager.getConnection(url);
    }

    CollectionProgressStore store() {
        return new CollectionProgressStore(CollectionSql.direct(this::connect), base -> base);
    }

    int addCollection(String id) throws SQLException {
        try (Connection c = connect(); Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO collection (collection_id, name) VALUES ('" + id + "', '" + id + "')");
            try (var rs = st.executeQuery("SELECT id FROM collection WHERE collection_id = '" + id + "'")) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    void exec(String sql) throws SQLException {
        try (Connection c = connect(); Statement st = c.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    int count(String sql) throws SQLException {
        try (Connection c = connect(); Statement st = c.createStatement(); var rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
