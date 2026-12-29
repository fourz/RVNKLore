package org.fourz.RVNKLore.integration.dynmap;

import org.dynmap.markers.AreaMarker;
import org.dynmap.markers.Marker;
import org.dynmap.markers.MarkerAPI;
import org.dynmap.markers.MarkerIcon;
import org.dynmap.markers.MarkerSet;
import org.fourz.RVNKLore.settlement.SettlementMapModel;
import org.fourz.RVNKLore.settlement.SettlementMapModel.Area;
import org.fourz.RVNKLore.settlement.SettlementMapModel.Drawing;
import org.fourz.RVNKLore.settlement.SettlementMapModel.Pin;
import org.fourz.RVNKLore.settlement.SettlementMapModel.PoiMarker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes the planned settlements into the {@code rvnklore_settlements} marker set (#2723).
 * Main thread only (Dynmap marker API). Each call brings the set to exactly the given drawings:
 * markers that are no longer planned are deleted, the rest are updated in place or created.
 * Pins and points of interest (#2878) are point markers with their own icon.
 */
public final class SettlementMarkerWriter {

    /** The icon when none is chosen or Dynmap lacks the chosen one (SettlementIcon.DEFAULT). */
    static final String ICON = "house";
    static final int LAYER_PRIORITY = 30;
    static final double FILL_OPACITY = 0.25;
    static final double LINE_OPACITY = 0.8;
    static final int LINE_WEIGHT = 2;
    /** Height of the label marker; the flat and surface maps ignore it. */
    static final double PIN_Y = 64;

    private final MarkerAPI markerApi;

    public SettlementMarkerWriter(MarkerAPI markerApi) {
        this.markerApi = markerApi;
    }

    MarkerSet set() {
        MarkerSet set = markerApi.getMarkerSet(SettlementMapModel.SET_ID);
        if (set == null) {
            set = markerApi.createMarkerSet(SettlementMapModel.SET_ID, SettlementMapModel.SET_LABEL, null, false);
        }
        if (set != null) {
            set.setMarkerSetLabel(SettlementMapModel.SET_LABEL);
            set.setHideByDefault(false);
            set.setLayerPriority(LAYER_PRIORITY);
        }
        return set;
    }

    /** @return the number of markers in the set after the write (areas + pins) */
    public int apply(List<Drawing> drawings) {
        MarkerSet set = set();
        if (set == null) return 0;
        Set<String> wantAreas = new HashSet<>();
        Set<String> wantPins = new HashSet<>();
        for (Drawing d : drawings) {
            for (Area a : d.areas()) wantAreas.add(a.markerId());
            wantPins.add(d.pin().markerId());
            for (PoiMarker p : d.pois()) wantPins.add(p.markerId());
        }
        for (AreaMarker m : new ArrayList<>(set.getAreaMarkers())) {
            if (!wantAreas.contains(m.getMarkerID())) m.deleteMarker();
        }
        for (Marker m : new ArrayList<>(set.getMarkers())) {
            if (!wantPins.contains(m.getMarkerID())) m.deleteMarker();
        }
        Map<String, MarkerIcon> icons = new HashMap<>();
        int count = 0;
        for (Drawing d : drawings) {
            for (Area a : d.areas()) {
                if (writeArea(set, d, a)) count++;
            }
            Pin p = d.pin();
            if (writePoint(set, p.markerId(), d.label(), d.popup(), p.world(), p.x(), p.z(), icon(icons, p.icon()))) count++;
            for (PoiMarker poi : d.pois()) {
                if (writePoint(set, poi.markerId(), poi.label(), poi.popup(), poi.world(), poi.x(), poi.z(),
                        icon(icons, poi.icon()))) count++;
            }
        }
        return count;
    }

    /** The Dynmap icon for an id: the id, else the default house, else Dynmap's default. */
    private MarkerIcon icon(Map<String, MarkerIcon> cache, String id) {
        return cache.computeIfAbsent(id == null ? ICON : id, k -> {
            MarkerIcon i = markerApi.getMarkerIcon(k);
            if (i == null) i = markerApi.getMarkerIcon(ICON);
            if (i == null) i = markerApi.getMarkerIcon(MarkerIcon.DEFAULT);
            return i;
        });
    }

    private boolean writeArea(MarkerSet set, Drawing d, Area a) {
        double[] xs = a.rect().xs();
        double[] zs = a.rect().zs();
        AreaMarker m = set.findAreaMarker(a.markerId());
        if (m != null && !a.world().equals(m.getWorld())) {
            m.deleteMarker();
            m = null;
        }
        if (m == null) {
            m = set.createAreaMarker(a.markerId(), d.label(), false, a.world(), xs, zs, false);
            if (m == null) return false;
        } else {
            m.setLabel(d.label());
            m.setCornerLocations(xs, zs);
        }
        m.setDescription(d.popup());
        m.setLineStyle(LINE_WEIGHT, LINE_OPACITY, d.colour());
        m.setFillStyle(FILL_OPACITY, d.colour());
        return true;
    }

    private boolean writePoint(MarkerSet set, String id, String label, String popup, String world, double x, double z,
                               MarkerIcon icon) {
        Marker m = set.findMarker(id);
        if (m == null) {
            m = set.createMarker(id, label, false, world, x, PIN_Y, z, icon, false);
            if (m == null) return false;
        } else {
            m.setLabel(label);
            m.setLocation(world, x, PIN_Y, z);
            if (icon != null && m.getMarkerIcon() != icon) m.setMarkerIcon(icon);
        }
        m.setDescription(popup);
        return true;
    }

    /** Removes the whole layer (map layer turned off, or RVNKLore disabling). */
    public void clear() {
        MarkerSet set = markerApi.getMarkerSet(SettlementMapModel.SET_ID);
        if (set != null) set.deleteMarkerSet();
    }
}
