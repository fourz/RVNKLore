package org.fourz.RVNKLore.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * The lore item catalogue for the Lore Atlas (#2733): the list (#2508), the item fields the REST
 * response lacked (#2509) and the publish flag (#2734). Plain JDBC over {@code lore_item} and
 * {@code lore_submission} (table names through {@code table}, which applies the prefix). Blocking:
 * call it off the main thread.
 */
public class LoreItemCatalog {

    @FunctionalInterface
    public interface ConnectionSource {
        Connection get() throws SQLException;
    }

    public static final int DEFAULT_LIMIT = 100;
    public static final int MAX_LIMIT = 500;
    private static final int MAX_QUERY = 100;

    /** List filters, parsed from query params. */
    public record Filter(String material, String type, Boolean publicOnly, String q, int limit, int offset, boolean pages) {

        public static Filter from(Map<String, String> p) {
            String material = blank(p.get("material")) ? null : p.get("material").trim().toUpperCase(Locale.ROOT);
            String type = blank(p.get("type")) ? null : p.get("type").trim().toUpperCase(Locale.ROOT);
            Boolean pub = blank(p.get("public")) ? null : Boolean.valueOf(p.get("public").trim());
            String q = blank(p.get("q")) ? null : p.get("q").trim();
            if (q != null && q.length() > MAX_QUERY) q = q.substring(0, MAX_QUERY);
            int limit = Math.max(1, Math.min(MAX_LIMIT, intOr(p.get("limit"), DEFAULT_LIMIT)));
            int offset = Math.max(0, intOr(p.get("offset"), 0));
            boolean pages = "true".equalsIgnoreCase(p.get("pages"));
            return new Filter(material, type, pub, q, limit, offset, pages);
        }
    }

    private final ConnectionSource connections;
    private final Function<String, String> table;

    /** The catalogue on the plugin's own pool and table prefix. */
    public static LoreItemCatalog forPlugin(org.fourz.RVNKLore.RVNKLore plugin) {
        org.fourz.RVNKLore.data.DatabaseConnection db = plugin.getDatabaseManager().getDatabaseConnection();
        return new LoreItemCatalog(db::getConnection, db::table);
    }

    public LoreItemCatalog(ConnectionSource connections, Function<String, String> table) {
        this.connections = connections;
        this.table = table;
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    private static int intOr(String s, int d) {
        try { return s == null ? d : Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return d; }
    }

    private String select() {
        String item = table.apply("lore_item"), sub = table.apply("lore_submission");
        return "SELECT i.id, i.name, i.material, i.item_type, i.rarity, i.created_by, i.created_at, i.updated_at,"
                + " i.item_properties, i.is_public, i.published_by, i.published_at,"
                + " (SELECT MAX(s.content_version) FROM " + sub + " s WHERE s.entry_id = i.lore_entry_id) AS version"
                + " FROM " + item + " i";
    }

    /** {@code {total, items}} for the filter. */
    public Map<String, Object> list(Filter f) throws SQLException {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (f.material() != null) { where.append(" AND UPPER(i.material) = ?"); args.add(f.material()); }
        if (f.type() != null) { where.append(" AND UPPER(i.item_type) = ?"); args.add(f.type()); }
        if (f.publicOnly() != null) { where.append(" AND i.is_public = ?"); args.add(f.publicOnly() ? 1 : 0); }
        if (f.q() != null) {
            where.append(" AND (LOWER(i.name) LIKE ? OR LOWER(i.created_by) LIKE ? OR LOWER(i.item_properties) LIKE ?)");
            String like = "%" + f.q().toLowerCase(Locale.ROOT).replace("%", "").replace("_", "") + "%";
            args.add(like); args.add(like); args.add(like);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        try (Connection c = connections.get()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM " + table.apply("lore_item") + " i" + where)) {
                bind(ps, args);
                try (ResultSet rs = ps.executeQuery()) { out.put("total", rs.next() ? rs.getInt(1) : 0); }
            }
            List<Map<String, Object>> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(select() + where + " ORDER BY i.name, i.id LIMIT ? OFFSET ?")) {
                bind(ps, args);
                ps.setInt(args.size() + 1, f.limit());
                ps.setInt(args.size() + 2, f.offset());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) items.add(row(rs, f.pages()));
                }
            }
            out.put("items", items);
        }
        return out;
    }

    /** The catalogue fields for one item (#2509), or an empty map when the id is unknown. */
    public Map<String, Object> fields(int id) throws SQLException {
        try (Connection c = connections.get(); PreparedStatement ps = c.prepareStatement(select() + " WHERE i.id = ?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Map.of();
                Map<String, Object> m = row(rs, false);
                m.keySet().removeAll(List.of("id", "name", "material", "itemType", "rarity"));
                return m;
            }
        }
    }

    /**
     * Sets or clears the publish flag. Returns the updated fields, or null when the id is unknown.
     * Does not create an item version and does not touch updated_at.
     */
    public Map<String, Object> publish(int id, boolean pub, String by, Instant at) throws SQLException {
        String sql = "UPDATE " + table.apply("lore_item") + " SET is_public = ?, published_by = ?, published_at = ?,"
                + " updated_at = updated_at WHERE id = ?";
        try (Connection c = connections.get(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, pub ? 1 : 0);
            ps.setString(2, pub ? by : null);
            ps.setTimestamp(3, pub ? Timestamp.from(at) : null);
            ps.setInt(4, id);
            if (ps.executeUpdate() == 0) return null;
        }
        return fields(id);
    }

    private static void bind(PreparedStatement ps, List<Object> args) throws SQLException {
        for (int i = 0; i < args.size(); i++) {
            Object a = args.get(i);
            if (a instanceof Integer n) ps.setInt(i + 1, n); else ps.setString(i + 1, String.valueOf(a));
        }
    }

    private static String iso(Timestamp t) {
        return t == null ? null : t.toInstant().toString();
    }

    private static Map<String, Object> row(ResultSet rs, boolean withPages) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getInt("id"));
        m.put("name", rs.getString("name"));
        m.put("material", rs.getString("material"));
        m.put("itemType", rs.getString("item_type"));
        m.put("rarity", rs.getString("rarity"));
        String createdBy = rs.getString("created_by");
        JsonObject props = parse(rs.getString("item_properties"));
        String author = props != null && props.has("author") && !props.get("author").isJsonNull()
                ? props.get("author").getAsString().trim() : "";
        m.put("author", !author.isEmpty() ? author : createdBy);
        m.put("createdBy", createdBy);
        m.put("createdAt", iso(rs.getTimestamp("created_at")));
        m.put("updatedAt", iso(rs.getTimestamp("updated_at")));
        int version = rs.getInt("version");
        m.put("version", rs.wasNull() ? null : version);
        m.put("isPublic", rs.getInt("is_public") == 1);
        m.put("publishedBy", rs.getString("published_by"));
        m.put("publishedAt", iso(rs.getTimestamp("published_at")));
        List<String> pages = pages(props);
        m.put("pageCount", pages.size());
        if (withPages) m.put("pages", pages);
        return m;
    }

    private static JsonObject parse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            JsonElement e = JsonParser.parseString(json);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<String> pages(JsonObject props) {
        List<String> out = new ArrayList<>();
        if (props == null || !props.has("pages") || !props.get("pages").isJsonArray()) return out;
        JsonArray a = props.getAsJsonArray("pages");
        for (JsonElement e : a) if (e != null && e.isJsonPrimitive()) out.add(e.getAsString());
        return out;
    }
}
