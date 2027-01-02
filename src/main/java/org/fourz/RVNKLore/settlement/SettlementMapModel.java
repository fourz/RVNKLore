package org.fourz.RVNKLore.settlement;

import org.fourz.rvnkcore.api.settlement.SettlementClaimDTO;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;
import org.fourz.rvnkcore.api.settlement.SettlementIcon;
import org.fourz.rvnkcore.api.settlement.SettlementKind;
import org.fourz.rvnkcore.api.settlement.SettlementPinDTO;
import org.fourz.rvnkcore.api.settlement.SettlementPoiDTO;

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
 *
 * <p>#2878: the pin stands at the founder's spot when one is set and still inside a drawn claim, else
 * at the centre of the largest claim; it uses the chosen icon. Each point of interest is its own
 * marker (name, icon) in the same set; its popup names it and its settlement, never coordinates.</p>
 */
public final class SettlementMapModel {

    public static final String SET_ID = "rvnklore_settlements";
    public static final String SET_LABEL = "Settlements";
    public static final String MARKER_PREFIX = "rvnklore_settlement_";

    private SettlementMapModel() { }

    /** A claim rectangle in Dynmap's two-corner form; the max edge is exclusive (block + 1). */
    public record Rect(double[] xs, double[] zs) { }

    public record Area(String markerId, String world, Rect rect) { }

    /**
     * The label marker: one per settlement, at the founder's pin or the centre of its largest drawn
     * claim. {@code automatic} is true for the centre.
     */
    public record Pin(String markerId, String world, double x, double z, String icon, boolean automatic) {
        public Pin(String markerId, String world, double x, double z) {
            this(markerId, world, x, z, SettlementIcon.DEFAULT.id(), true);
        }
    }

    /** A point of interest marker (#2878). */
    public record PoiMarker(String markerId, String world, double x, double z, String icon, String label, String popup) { }

    /** One settlement ready to draw: every area and the pin share the colour and popup. */
    public record Drawing(int settlementId, int colour, String label, String popup, List<Area> areas, Pin pin,
                          List<PoiMarker> pois) {
        public Drawing {
            pois = pois == null ? List.of() : List.copyOf(pois);
        }

        public Drawing(int settlementId, int colour, String label, String popup, List<Area> areas, Pin pin) {
            this(settlementId, colour, label, popup, areas, pin, List.of());
        }
    }

    public static String pinId(int settlementId) {
        return MARKER_PREFIX + settlementId;
    }

    public static String poiId(int settlementId, int poiId) {
        return MARKER_PREFIX + settlementId + "_poi_" + poiId;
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
            String[] nd = splitLore(approvedLoreName);
            h.append("<br><span style=\"color:#888;font-size:11px;\">Lore: ")
                    .append(escape(nd[0])).append("</span>");
            if (nd[1] != null) {   // #2893: the marker carries the lore page's text
                h.append("<br><span style=\"font-size:12px;\">").append(escape(shorten(nd[1], DESCRIPTION_MAX)))
                        .append("</span>");
            }
        }
        h.append("</div>");
        return h.toString();
    }

    /** Longest lore description shown in a settlement popup (#2893). */
    static final int DESCRIPTION_MAX = 200;

    /**
     * The lore value a settlement's map plan receives (#2893): the page name, then optionally a newline and
     * its description. Built by {@link #loreLine(String, String)}.
     */
    public static String loreLine(String name, String description) {
        if (name == null) return null;
        return description == null || description.isBlank() ? name : name + "\n" + description.strip();
    }

    /** {name, description or null} from a {@link #loreLine} value. */
    static String[] splitLore(String line) {
        int nl = line.indexOf('\n');
        if (nl < 0) return new String[] {line, null};
        String d = line.substring(nl + 1).strip();
        return new String[] {line.substring(0, nl), d.isEmpty() ? null : d};
    }

    /** At most {@code max} characters, cut at a word where it can be, with an ellipsis. */
    static String shorten(String text, int max) {
        if (text.length() <= max) return text;
        int cut = text.lastIndexOf(' ', max - 1);
        if (cut < max / 2) cut = max - 1;
        return text.substring(0, cut).stripTrailing() + "\u2026";
    }

    /** A point of interest's popup: its name, its settlement and kind, its approved lore page. No coordinates. */
    public static String poiPopup(SettlementDTO s, SettlementPoiDTO p, String approvedLoreName) {
        StringBuilder h = new StringBuilder();
        h.append("<div style=\"font-family:sans-serif;max-width:260px;\">");
        h.append("<b style=\"font-size:14px;\">").append(escape(p.name())).append("</b>");
        h.append(" <span style=\"background:#5865F2;color:#fff;padding:1px 6px;border-radius:3px;font-size:11px;\">")
                .append("Point of interest</span>");
        h.append("<br><span style=\"font-size:12px;\">In ").append(escape(s.name())).append(" (")
                .append(kindName(s.kind())).append(")</span>");
        if (approvedLoreName != null && !approvedLoreName.isBlank()) {
            h.append("<br><span style=\"color:#888;font-size:11px;\">Lore: ")
                    .append(escape(splitLore(approvedLoreName)[0])).append("</span>");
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
        String icon = s.effectivePinIcon();
        SettlementPinDTO set = s.pin();
        Pin pin;
        if (set != null && spotDrawn(s, set.claimId(), set.world(), set.x(), set.z(), claims, worldKnown)) {
            pin = new Pin(pinId(s.id()), set.world(), set.x() + 0.5, set.z() + 0.5, icon, false);
        } else {
            pin = new Pin(pinId(s.id()), largest.world(),
                    (largest.minX() + largest.maxX() + 1) / 2.0, (largest.minZ() + largest.maxZ() + 1) / 2.0, icon, true);
        }
        List<PoiMarker> pois = new ArrayList<>();
        for (SettlementPoiDTO p : s.pois()) {
            if (!spotDrawn(s, p.claimId(), p.world(), p.x(), p.z(), claims, worldKnown)) continue;
            String poiLore = p.loreEntryId() == null ? null : approvedLore.apply(p.loreEntryId()).orElse(null);
            pois.add(new PoiMarker(poiId(s.id(), p.id()), p.world(), p.x() + 0.5, p.z() + 0.5,
                    SettlementIcon.effective(p.icon()), p.name(), poiPopup(s, p, poiLore)));
        }
        return Optional.of(new Drawing(s.id(), colour(s.id()), label(s), popup(s, lore), List.copyOf(areas), pin, pois));
    }

    /** A spot is drawn when its claim is still a member, the land plugin has it, it contains the spot, and the world is known. */
    static boolean spotDrawn(SettlementDTO s, long claimId, String world, int x, int z,
                             Function<Long, Optional<ClaimInfo>> claims, Predicate<String> worldKnown) {
        if (world == null || !s.hasClaim(claimId) || !worldKnown.test(world)) return false;
        return claims.apply(claimId).map(c -> c.contains(world, x, z)).orElse(false);
    }

    /** The block the pin stands on, for the store's map spot (the website opens the map there). */
    public static int[] block(Pin pin) {
        return new int[] {(int) Math.floor(pin.x()), (int) Math.floor(pin.z())};
    }

    static String escape(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
