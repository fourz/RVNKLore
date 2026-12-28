package org.fourz.RVNKLore.lore.item.collection.progress;

import org.fourz.RVNKLore.data.DatabaseHelper;
import org.fourz.RVNKLore.exception.LoreException;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * The two SQL calls {@link CollectionProgressStore} needs (#2870).
 *
 * <p>Production goes through {@link DatabaseHelper} ({@link #of}), so a write made
 * while the plugin runs on the SQLite fallback is refused or journalled the same way as every
 * other collection write (#1833). Tests use {@link #direct(ConnectionSource)} on SQLite.</p>
 *
 * <p>Blocking JDBC: never call on the main thread.</p>
 */
public interface CollectionSql {

    @FunctionalInterface
    interface Binder {
        void bind(PreparedStatement stmt) throws SQLException;
    }

    @FunctionalInterface
    interface Mapper<T> {
        T map(ResultSet rs) throws SQLException;
    }

    @FunctionalInterface
    interface ConnectionSource {
        Connection get() throws SQLException;
    }

    <T> T query(String sql, Binder binder, Mapper<T> mapper) throws SQLException;

    int update(String sql, Binder binder) throws SQLException;

    /** Picks the pool for a read, the same way DatabaseHelper routes writes (#1834). */
    @FunctionalInterface
    interface ReadConnections {
        Connection forSql(String sql) throws SQLException;
    }

    /**
     * Through DatabaseHelper: retry, fallback gate and journal (#1833). Reads use
     * {@code readConnections}, so a cluster-shared table is read from the pool it is written to.
     */
    static CollectionSql of(DatabaseHelper helper, ReadConnections readConnections) {
        return new CollectionSql() {
            @Override
            public <T> T query(String sql, Binder binder, Mapper<T> mapper) throws SQLException {
                try {
                    return helper.executeWithRetry(() -> {
                        try (Connection c = readConnections.forSql(sql); PreparedStatement ps = c.prepareStatement(sql)) {
                            if (binder != null) binder.bind(ps);
                            try (ResultSet rs = ps.executeQuery()) {
                                return mapper.map(rs);
                            }
                        }
                    });
                } catch (LoreException e) {
                    throw new SQLException(e.getMessage(), e);
                }
            }

            @Override
            public int update(String sql, Binder binder) throws SQLException {
                try {
                    return helper.executeUpdate(sql, binder == null ? null : binder::bind);
                } catch (LoreException e) {
                    throw new SQLException(e.getMessage(), e);
                }
            }
        };
    }

    /** Plain JDBC on a fresh connection per call. Tests only. */
    static CollectionSql direct(ConnectionSource connections) {
        return new CollectionSql() {
            @Override
            public <T> T query(String sql, Binder binder, Mapper<T> mapper) throws SQLException {
                try (Connection c = connections.get(); PreparedStatement ps = c.prepareStatement(sql)) {
                    if (binder != null) binder.bind(ps);
                    try (ResultSet rs = ps.executeQuery()) {
                        return mapper.map(rs);
                    }
                }
            }

            @Override
            public int update(String sql, Binder binder) throws SQLException {
                try (Connection c = connections.get(); PreparedStatement ps = c.prepareStatement(sql)) {
                    if (binder != null) binder.bind(ps);
                    return ps.executeUpdate();
                }
            }
        };
    }
}
