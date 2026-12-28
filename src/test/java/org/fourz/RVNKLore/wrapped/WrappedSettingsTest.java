package org.fourz.RVNKLore.wrapped;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #2871: config times, the cutoff and the give windows. */
class WrappedSettingsTest {

    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

    private static WrappedSettings yaml(String text) throws InvalidConfigurationException {
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString(text);
        return WrappedSettings.from(y.getConfigurationSection("wrapped"));
    }

    @Test
    void defaultsWhenTheSectionIsMissing() throws InvalidConfigurationException {
        WrappedSettings d = yaml("other: 1\n");
        assertFalse(d.enabled());
        assertEquals(ZonedDateTime.of(2026, 12, 31, 23, 59, 0, 0, CHICAGO), d.cutoff());
        assertEquals(ZonedDateTime.of(2027, 1, 1, 0, 0, 0, 0, CHICAGO), d.giveFrom());
        assertEquals(ZonedDateTime.of(2027, 1, 31, 23, 59, 0, 0, CHICAGO), d.copiesUntil());
        assertEquals(ZonedDateTime.of(2026, 12, 20, 0, 0, 0, 0, CHICAGO), d.since());
        assertEquals(1.0, d.minPlayHours());
        assertEquals("2026-12-31T23:59", d.season());
        assertTrue(d.warnings().isEmpty());
    }

    @Test
    void localTimesAreReadInTheZone() throws InvalidConfigurationException {
        WrappedSettings s = yaml("wrapped:\n  enabled: true\n  cutoff: \"2026-12-28T14:05\"\n"
                + "  give-from: \"2026-12-28T14:10\"\n  min-play-hours: 0.5\n");
        assertTrue(s.enabled());
        assertEquals(ZonedDateTime.of(2026, 12, 28, 14, 5, 0, 0, CHICAGO), s.cutoff());
        assertEquals(ZonedDateTime.of(2026, 12, 28, 14, 10, 0, 0, CHICAGO), s.giveFrom());
        assertEquals(36_000, s.minPlayTicks());
        assertEquals("2026-12-28T14:05", s.season());
    }

    @Test
    void anOtherZone() throws InvalidConfigurationException {
        WrappedSettings s = yaml("wrapped:\n  zone: UTC\n  cutoff: \"2026-12-28T20:00\"\n");
        assertEquals(ZonedDateTime.of(2026, 12, 28, 20, 0, 0, 0, ZoneId.of("UTC")).toInstant(), s.cutoff().toInstant());
    }

    @Test
    void unquotedTimestampMeansTheWallClockWritten() throws InvalidConfigurationException {
        // YAML reads this as a UTC Date; 23:59 written is 23:59 in the zone
        WrappedSettings s = yaml("wrapped:\n  cutoff: 2026-12-31T23:59:00\n");
        assertEquals(ZonedDateTime.of(2026, 12, 31, 23, 59, 0, 0, CHICAGO), s.cutoff());
    }

    @Test
    void offsetTimesAndDates() {
        assertEquals(ZonedDateTime.of(2026, 12, 31, 23, 59, 0, 0, CHICAGO).toInstant(),
                WrappedSettings.parse("2027-01-01T05:59:00Z", CHICAGO, false).toInstant());
        assertEquals(ZonedDateTime.of(2027, 1, 31, 23, 59, 0, 0, CHICAGO),
                WrappedSettings.parse("2027-01-31", CHICAGO, true));
        assertEquals(ZonedDateTime.of(2027, 1, 1, 0, 0, 0, 0, CHICAGO),
                WrappedSettings.parse("2027-01-01", CHICAGO, false));
    }

    @Test
    void badValuesFallBackWithAWarning() throws InvalidConfigurationException {
        WrappedSettings s = yaml("wrapped:\n  zone: Mars/Base\n  cutoff: \"tomorrow\"\n");
        assertEquals(ZonedDateTime.of(2026, 12, 31, 23, 59, 0, 0, CHICAGO), s.cutoff());
        assertEquals(2, s.warnings().size());
    }

    @Test
    void cutoffAndGiveWindows() {
        WrappedSettings d = WrappedSettings.defaults();
        ZonedDateTime before = ZonedDateTime.of(2026, 12, 31, 23, 58, 59, 0, CHICAGO);
        ZonedDateTime at = ZonedDateTime.of(2026, 12, 31, 23, 59, 0, 0, CHICAGO);
        assertFalse(d.snapshotDue(before));
        assertTrue(d.snapshotDue(at));
        assertTrue(d.snapshotDue(at.plusDays(3))); // a restart after the cutoff still finds it due; the store says "taken"
        assertFalse(d.giveOpen(at));
        assertTrue(d.giveOpen(ZonedDateTime.of(2027, 1, 1, 0, 0, 0, 0, CHICAGO)));
        assertTrue(d.copiesOpen(ZonedDateTime.of(2027, 1, 31, 23, 59, 0, 0, CHICAGO)));
        assertFalse(d.copiesOpen(ZonedDateTime.of(2027, 2, 1, 0, 0, 0, 0, CHICAGO)));
        assertFalse(d.copiesOpen(at));
        // the same instant seen from another zone
        assertTrue(d.snapshotDue(at.withZoneSameInstant(ZoneId.of("UTC"))));
    }

    @Test
    void giveFromBeforeCutoffWarns() throws InvalidConfigurationException {
        WrappedSettings s = yaml("wrapped:\n  cutoff: \"2026-12-28T14:10\"\n  give-from: \"2026-12-28T14:00\"\n");
        assertEquals(1, s.warnings().size());
    }
}
