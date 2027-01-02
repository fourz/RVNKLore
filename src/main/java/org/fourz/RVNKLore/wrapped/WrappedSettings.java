package org.fourz.RVNKLore.wrapped;

import org.bukkit.configuration.ConfigurationSection;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

/**
 * {@code wrapped.*} in config.yml (Ravenkraft Wrapped, Ravenkaft-Dev#2871).
 *
 * <p>Every key has a code default: existing servers keep their config.yml, so a missing section must
 * still work (#1563). Times are ISO local date-times ({@code 2026-12-31T23:59}) read in {@code zone};
 * a full ISO time with an offset or zone is accepted too. Read live, so {@code /lore reload} picks up
 * a change.</p>
 *
 * <p>The season key is the cutoff as written ({@code 2026-12-31T23:59}). A new cutoff is a new
 * season: a new snapshot runs at it, and books are given again from its rows.</p>
 */
public record WrappedSettings(boolean enabled, ZoneId zone, ZonedDateTime since, ZonedDateTime cutoff,
                              ZonedDateTime giveFrom, ZonedDateTime copiesUntil, double minPlayHours,
                              String statsDir, List<String> warnings, String loreDescription) {

    /** Third lore line of the book (#2891); {@code wrapped.lore-description}, this when the key is missing. */
    public static final String DEFAULT_LORE_DESCRIPTION = "A record of your first season in the new world.";

    public static final String DEFAULT_ZONE = "America/Chicago";
    public static final String DEFAULT_SINCE = "2026-12-20T00:00";
    public static final String DEFAULT_CUTOFF = "2026-12-31T23:59";
    public static final String DEFAULT_GIVE_FROM = "2027-01-01T00:00";
    public static final String DEFAULT_COPIES_UNTIL = "2027-01-31T23:59";

    public static WrappedSettings defaults() {
        return from(null);
    }

    public static WrappedSettings from(ConfigurationSection s) {
        List<String> warnings = new ArrayList<>();
        ZoneId zone = ZoneId.of(DEFAULT_ZONE);
        if (s != null && s.getString("zone") != null) {
            try {
                zone = ZoneId.of(s.getString("zone").trim());
            } catch (DateTimeException e) {
                warnings.add("wrapped.zone '" + s.getString("zone") + "' is not a time zone; using " + DEFAULT_ZONE);
            }
        }
        ZonedDateTime since = time(s, "since", DEFAULT_SINCE, zone, false, warnings);
        ZonedDateTime cutoff = time(s, "cutoff", DEFAULT_CUTOFF, zone, false, warnings);
        ZonedDateTime giveFrom = time(s, "give-from", DEFAULT_GIVE_FROM, zone, false, warnings);
        ZonedDateTime copiesUntil = time(s, "copies-until", DEFAULT_COPIES_UNTIL, zone, true, warnings);
        if (giveFrom.isBefore(cutoff)) {
            warnings.add("wrapped.give-from is before wrapped.cutoff; books wait for the snapshot");
        }
        double minHours = s == null ? 1.0 : Math.max(0.0, s.getDouble("min-play-hours", 1.0));
        String statsDir = s == null ? "" : s.getString("stats-dir", "");
        boolean enabled = s != null && s.getBoolean("enabled", false);
        String lore = s == null ? null : s.getString("lore-description");
        if (lore == null || lore.isBlank()) lore = DEFAULT_LORE_DESCRIPTION;   // #1563: production has its config
        return new WrappedSettings(enabled, zone, since, cutoff, giveFrom, copiesUntil, minHours,
                statsDir == null ? "" : statsDir.trim(), Collections.unmodifiableList(warnings), lore.trim());
    }

    /** The season key: the cutoff's local date-time to the minute, e.g. {@code 2026-12-31T23:59}. */
    public String season() {
        return cutoff.toLocalDateTime().truncatedTo(ChronoUnit.MINUTES).toString();
    }

    /** Minimum play time in ticks (20 a second). */
    public long minPlayTicks() {
        return Math.round(minPlayHours * 3600.0 * 20.0);
    }

    public boolean snapshotDue(ZonedDateTime now) {
        return !now.isBefore(cutoff);
    }

    /** The join give and the copy command are open (from give-from on). */
    public boolean giveOpen(ZonedDateTime now) {
        return !now.isBefore(giveFrom);
    }

    /** {@code /lore wrapped} still gives a copy: give-from up to and including copies-until. */
    public boolean copiesOpen(ZonedDateTime now) {
        return giveOpen(now) && !now.isAfter(copiesUntil);
    }

    public ZonedDateTime now() {
        return ZonedDateTime.now(zone);
    }

    private static ZonedDateTime time(ConfigurationSection s, String key, String def, ZoneId zone,
                                      boolean endOfDay, List<String> warnings) {
        ZonedDateTime fallback = parse(def, zone, endOfDay);
        if (s == null || !s.contains(key)) {
            return fallback;
        }
        Object raw = s.get(key);
        ZonedDateTime parsed = parse(raw, zone, endOfDay);
        if (parsed == null) {
            warnings.add("wrapped." + key + " '" + raw + "' is not a date-time like " + def + "; using " + def);
            return fallback;
        }
        return parsed;
    }

    /**
     * Parse a config time. Accepts {@code 2026-12-31T23:59} (local, in {@code zone}), a full ISO
     * time with an offset or zone, a date alone (start of the day, or its last minute when
     * {@code endOfDay}), and a {@link Date}: YAML reads an unquoted {@code 2026-12-31T23:59:00} as a
     * UTC timestamp, so its UTC wall-clock is taken as the local time that was meant.
     *
     * @return the time, or null when it cannot be read
     */
    public static ZonedDateTime parse(Object raw, ZoneId zone, boolean endOfDay) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Date d) {
            LocalDateTime wall = LocalDateTime.ofInstant(d.toInstant(), ZoneOffset.UTC);
            if (endOfDay && wall.toLocalTime().equals(LocalTime.MIDNIGHT)) {
                wall = wall.withHour(23).withMinute(59);
            }
            return wall.atZone(zone);
        }
        String text = raw.toString().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDateTime.parse(text).atZone(zone);
        } catch (DateTimeParseException ignored) {
            // not a local date-time
        }
        try {
            return ZonedDateTime.parse(text).withZoneSameInstant(zone);
        } catch (DateTimeParseException ignored) {
            // not a zoned date-time
        }
        try {
            return OffsetDateTime.parse(text).atZoneSameInstant(zone);
        } catch (DateTimeParseException ignored) {
            // not an offset date-time
        }
        try {
            LocalDate day = LocalDate.parse(text);
            return endOfDay ? day.atTime(23, 59).atZone(zone) : day.atStartOfDay(zone);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }
}
