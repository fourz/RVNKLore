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
import org.fourz.RVNKLore.settlement.SettlementMapModel.Rect;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The Dynmap write of the settlement layer (#2723), against mocked marker API types. */
@DisplayName("SettlementMarkerWriter")
@ExtendWith(MockitoExtension.class)
class SettlementMarkerWriterTest {

    @Mock private MarkerAPI api;
    @Mock private MarkerSet set;
    @Mock private MarkerIcon icon;

    private SettlementMarkerWriter writer;

    private static Drawing drawing(int id, long claimId) {
        Rect r = new Rect(new double[] {0, 10}, new double[] {0, 10});
        return new Drawing(id, 0x123456, "Oakvale (Village, 2 members)", "<div>x</div>",
                List.of(new Area(SettlementMapModel.areaId(id, claimId), "world", r)),
                new Pin(SettlementMapModel.pinId(id), "world", 5, 5));
    }

    @BeforeEach
    void setUp() {
        when(api.getMarkerSet(SettlementMapModel.SET_ID)).thenReturn(set);
        lenient().when(api.getMarkerIcon(anyString())).thenReturn(icon);
        writer = new SettlementMarkerWriter(api);
    }

    @Test
    @DisplayName("creates the area and the label marker with the settlement colour")
    void createsMarkers() {
        AreaMarker area = mock(AreaMarker.class);
        Marker pin = mock(Marker.class);
        when(set.getAreaMarkers()).thenReturn(Set.of());
        when(set.getMarkers()).thenReturn(Set.of());
        when(set.createAreaMarker(eq("rvnklore_settlement_1_claim_10"), anyString(), eq(false), eq("world"),
                any(double[].class), any(double[].class), eq(false))).thenReturn(area);
        when(set.createMarker(eq("rvnklore_settlement_1"), anyString(), eq(false), eq("world"),
                eq(5.0), anyDouble(), eq(5.0), eq(icon), eq(false))).thenReturn(pin);

        assertEquals(2, writer.apply(List.of(drawing(1, 10))));

        verify(set).setMarkerSetLabel("Settlements");
        verify(area).setFillStyle(anyDouble(), eq(0x123456));
        verify(area).setLineStyle(anyInt(), anyDouble(), eq(0x123456));
        verify(area).setDescription("<div>x</div>");
        verify(pin).setDescription("<div>x</div>");
    }

    @Test
    @DisplayName("deletes markers that are no longer planned and updates the rest in place")
    void deletesStale() {
        AreaMarker keep = mock(AreaMarker.class);
        AreaMarker stale = mock(AreaMarker.class);
        Marker stalePin = mock(Marker.class);
        Marker keepPin = mock(Marker.class);
        when(keep.getMarkerID()).thenReturn("rvnklore_settlement_1_claim_10");
        when(keep.getWorld()).thenReturn("world");
        when(stale.getMarkerID()).thenReturn("rvnklore_settlement_2_claim_20");
        when(keepPin.getMarkerID()).thenReturn("rvnklore_settlement_1");
        when(stalePin.getMarkerID()).thenReturn("rvnklore_settlement_2");
        when(set.getAreaMarkers()).thenReturn(Set.of(keep, stale));
        when(set.getMarkers()).thenReturn(Set.of(keepPin, stalePin));
        when(set.findAreaMarker("rvnklore_settlement_1_claim_10")).thenReturn(keep);
        when(set.findMarker("rvnklore_settlement_1")).thenReturn(keepPin);

        assertEquals(2, writer.apply(List.of(drawing(1, 10))));

        verify(stale).deleteMarker();
        verify(stalePin).deleteMarker();
        verify(keep, never()).deleteMarker();
        verify(keep).setCornerLocations(any(double[].class), any(double[].class));
        verify(keepPin).setLocation(eq("world"), eq(5.0), anyDouble(), eq(5.0));
        verify(set, never()).createAreaMarker(anyString(), anyString(), anyBoolean(), anyString(),
                any(double[].class), any(double[].class), anyBoolean());
    }

    @Test
    @DisplayName("#2878: the pin uses its icon; each point of interest is a marker with its own icon")
    void pinIconAndPois() {
        MarkerIcon tower = mock(MarkerIcon.class);
        MarkerIcon anchor = mock(MarkerIcon.class);
        when(api.getMarkerIcon("tower")).thenReturn(tower);
        when(api.getMarkerIcon("anchor")).thenReturn(anchor);
        Marker pin = mock(Marker.class);
        Marker dock = mock(Marker.class);
        when(set.getAreaMarkers()).thenReturn(Set.of());
        when(set.getMarkers()).thenReturn(Set.of());
        lenient().when(set.createAreaMarker(anyString(), anyString(), anyBoolean(), anyString(),
                any(double[].class), any(double[].class), anyBoolean())).thenReturn(mock(AreaMarker.class));
        when(set.createMarker(eq("rvnklore_settlement_1"), anyString(), eq(false), eq("world"),
                eq(3.5), anyDouble(), eq(4.5), eq(tower), eq(false))).thenReturn(pin);
        when(set.createMarker(eq("rvnklore_settlement_1_poi_7"), eq("Dock"), eq(false), eq("world"),
                eq(8.5), anyDouble(), eq(8.5), eq(anchor), eq(false))).thenReturn(dock);
        Rect r = new Rect(new double[] {0, 10}, new double[] {0, 10});
        Drawing d = new Drawing(1, 0x123456, "Oakvale", "<div>x</div>",
                List.of(new Area(SettlementMapModel.areaId(1, 10), "world", r)),
                new Pin(SettlementMapModel.pinId(1), "world", 3.5, 4.5, "tower", false),
                List.of(new SettlementMapModel.PoiMarker(SettlementMapModel.poiId(1, 7), "world", 8.5, 8.5, "anchor",
                        "Dock", "<div>dock</div>")));

        assertEquals(3, writer.apply(List.of(d)));
        verify(dock).setDescription("<div>dock</div>");
    }

    @Test
    @DisplayName("clear removes the whole set")
    void clearDeletesSet() {
        writer.clear();
        verify(set).deleteMarkerSet();
    }
}
