package org.fourz.RVNKLore.settlement;

import org.fourz.rvnkcore.api.settlement.SettlementClaimDTO;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;
import org.fourz.rvnkcore.api.settlement.SettlementKind;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * What the "Settlements" map layer draws (#2723), without Dynmap or Bukkit types so it can be
 * tested on its own. The Dynmap side ({@code SettlementMarkerWriter}) only copies these values.
 *
 * <p>The popup shows the name, kind, member count and, once staff approve it, the name of the
 * settlement's CITY lore entry. It never shows members, trust lists or anyone's position: the only
 * coordinates on the map are the claim rectangles themselves.</p>
 */
public final class SettlementMapModel {

    public static final String SET_ID = "rvnklore_settlements";
    public static final String SET_LABEL = "Settlements";
    public static final String MARKER_PREFIX = "rvnklore_settlement_";

    private SettlementMapModel() { }

    /** A claim rectangle in Dynmap's two-corner form; the max edge is exclusive (block + 1). */
    public record Rect(double[] xs, double[] zs) { }

    public record Area(String markerId, String world, Rect rect) { }

    /** The label marker: one per settlement, at the centre of its largest drawn claim. */
    public record Pin(String markerId, String world, double x, double z) { }

    /** One settlement ready to draw: every area and the pin share the colour and popup. */
    public record Drawing(int settlementId, int colour, String label, String popup, List<Area> areas, Pin pin) { }

    public static String pinId(int settlementId) {
        return MARKER_PREFIX + settlementId;
    }

    public static String areaId(int settlementId, long claimId) {
        return MARKER_PREFIX + settlementId + "_claim_" + claimId;
    }

    /**
     * A stable colour for a settlement (0xRRGGBB): golden-ratio steps round the hue wheel, so
     * settlements with close ids still get clearly different colours.
     */
    public static int colour(int settlementId) {
        double hue = (Math.abs((long) settlementId) * 0.618033988749895) % 1.0;
        return hsvToRgb(hue, 0.70, 0.90);
    }

    static int hsvToRgb(double h, double s, double v) {
        double c = v * s;
        double hp = h * 6.0;
        double x = c * (1 - Math.abs(hp % 2 - 1));
        double r = 0, g = 0, b = 0;
        switch ((int) Math.floor(hp) % 6) {
            case 0 -> { r = c; g = x; }
            case 1 -> { r = x; g = c; }
            case 2 -> { g = c; b = x; }
            case 3 -> { g = x; b = c; }
            case 4 -> { r = x; b = c; }
            default -> { r = c; b = x; }
        }
        double m = v - c;
        int ri = (int) Math.round((r + m) * 255);
        int gi = (int) Math.round((g + m) * 255);
        int bi = (int) Math.round((b + m) * 255);
        return (ri << 16) | (gi << 8) | bi;
    }

    /** "Village", "Faction", ... */
    public static String kindName(SettlementKind kind) {
        if (kind == null) return "Settlement";
        String n = kind.name().toLowerCase(Locale.ROOT);
        return Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    public static String members(int count) {
        return count + (count == 1 ? " member" : " members");
    }

    /** The label on the map: "Oakvale (Village, 3 members)". */
    public static String label(SettlementDTO s) {
        return s.name() + " (" + kindName(s.kind()) + ", " + members(s.members().size()) + ")";
    }

    /**
     * @param approvedLoreName the CITY lore entry's name when it is approved, else null
     */
    public static String popup(SettlementDTO s, String approvedLoreName) {
        StringBuilder h = new StringBuilder();
        h.append("<div style=\"font-family:sans-serif;max-width:260px;\">");
        h.append("<b style=\"font-size:14px;\">").append(escape(s.name())).append("</b>");
        h.append(" <span style=\"background:#5865F2;color:#fff;padding:1px 6px;border-radius:3px;font-size:11px;\">")
                .append(kindName(s.kind())).append("</span>");
        h.append("<br><span style=\"font-size:12px;\">").append(members(s.members().size())).append("</span>");
        if (approvedLoreName != null && !approvedLoreName.isBlank()) {
            h.append("<br><span style=\"color:#888;font-size:11px;\">Lore: ")
                    .append(escape(approvedLoreName)).append("</span>");
        }
        h.append("</div>");
        return h.toString();
    }

    /** GriefPrevention corners are inclusive blocks; the drawn edge goes to the far side of the last block. */
    public static Rect rect(ClaimInfo c) {
        return new Rect(new double[] {c.minX(), c.maxX() + 1.0}, new double[] {c.minZ(), c.maxZ() + 1.0});
    }

    static long area(ClaimInfo c) {
        return (long) (c.maxX() - c.minX() + 1) * (c.maxZ() - c.minZ() + 1);
    }

    /**
     * Plans one settlement. A claim is skipped when the land plugin no longer has it, or its world is
     * not on this server or not known to Dynmap. A settlement with no claim left to draw is skipped.
     *
     * @param claims         claim id to live claim bounds (main thread)
     * @param worldKnown     true for a world loaded here and known to Dynmap
     * @param approvedLore   lore entry id to the entry's name, only when that entry is approved
     */
    public static Optional<Drawing> plan(SettlementDTO s, Function<Long, Optional<ClaimInfo>> claims,
                                         Predicate<String> worldKnown, Function<String, Optional<String>> approvedLore) {
        if (s == null) return Optional.empty();
        List<Area> areas = new ArrayList<>();
        ClaimInfo largest = null;
        for (SettlementClaimDTO sc : s.claims()) {
            Optional<ClaimInfo> live = claims.apply(sc.claimId());
            if (live.isEmpty()) continue;
            ClaimInfo c = live.get();
            if (c.world() == null || c.world().isEmpty() || !worldKnown.test(c.world())) continue;
            areas.add(new Area(areaId(s.id(), c.id()), c.world(), rect(c)));
            if (largest == null || area(c) > area(largest)) largest = c;
        }
        if (largest == null) return Optional.empty();
        String lore = s.loreEntryId() == null ? null : approvedLore.apply(s.loreEntryId()).orElse(null);
        Pin pin = new Pin(pinId(s.id()), largest.world(),
                (largest.minX() + largest.maxX() + 1) / 2.0, (largest.minZ() + largest.maxZ() + 1) / 2.0);
        return Optional.of(new Drawing(s.id(), colour(s.id()), label(s), popup(s, lore), List.copyOf(areas), pin));
    }

    static String escape(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
