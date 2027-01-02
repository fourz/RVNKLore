package org.fourz.RVNKLore.util;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The value in {@code lore_submission.submitter_uuid} (#2114). It is one of three kinds:
 * <ul>
 *   <li>a player's UUID: shown as that player's current name;</li>
 *   <li>{@link #SYSTEM}, the nil UUID, for entries the server makes: shown as {@code Server};</li>
 *   <li>any other text: a named author who is not a player (an in-story author such as
 *       {@code The Hat}, or a tool label such as {@code rest-mint}): shown as written.</li>
 * </ul>
 * A player name is never stored; the repair ({@code /lore debug submitters}) maps old ones to UUIDs.
 * The literal {@code Server} of older rows reads as {@link #SYSTEM}.
 */
public final class Submitter {

    /** The server-made entry id: the nil UUID. */
    public static final String SYSTEM = "00000000-0000-0000-0000-000000000000";
    public static final String SYSTEM_LABEL = "Server";

    private static final Pattern UUID_TEXT = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    /** A Java edition player name. */
    private static final Pattern PLAYER_NAME = Pattern.compile("^[A-Za-z0-9_]{3,16}$");

    /** UUID to current name, or null. Reads only local data: never a blocking network or database call. */
    private static volatile Function<UUID, String> names = Submitter::localName;

    private Submitter() {
    }

    /** The stored value for a player. */
    public static String of(UUID player) {
        return player == null ? SYSTEM : player.toString();
    }

    public static boolean isUuid(String stored) {
        return stored != null && UUID_TEXT.matcher(stored.trim()).matches();
    }

    /** True for {@link #SYSTEM} and the literal {@code Server} of older rows. */
    public static boolean isSystem(String stored) {
        return stored != null && (SYSTEM.equals(stored.trim()) || SYSTEM_LABEL.equalsIgnoreCase(stored.trim()));
    }

    /** The player's UUID, when the value is one (the nil UUID is not a player). */
    public static Optional<UUID> player(String stored) {
        if (!isUuid(stored) || isSystem(stored)) return Optional.empty();
        return Optional.of(UUID.fromString(stored.trim()));
    }

    /** Could this text be a player name (3-16 letters, digits, underscore)? */
    public static boolean looksLikePlayerName(String text) {
        return text != null && PLAYER_NAME.matcher(text).matches();
    }

    /**
     * What a player reads: the current name for a UUID (the first 8 characters when it is not known),
     * {@code Server} for the system id, and any other text as written. Null stays null.
     */
    public static String display(String stored) {
        if (stored == null) return null;
        String s = stored.trim();
        if (s.isEmpty()) return null;
        if (isSystem(s)) return SYSTEM_LABEL;
        Optional<UUID> id = player(s);
        if (id.isPresent()) {
            String name = null;
            try {
                name = names.apply(id.get());
            } catch (RuntimeException ignored) {
                // no server (tests) or a lookup failure: short form below
            }
            return name != null && !name.isBlank() ? name : s.substring(0, 8);
        }
        return s;
    }

    /** True when the stored value names this player, by UUID or (an old row) by name. */
    public static boolean isPlayer(String stored, UUID id, String name) {
        if (stored == null) return false;
        String s = stored.trim();
        if (id != null && s.equalsIgnoreCase(id.toString())) return true;
        return name != null && !isUuid(s) && s.toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT));
    }

    /** For tests and for a plugin that has a better cache. Null restores the default. */
    public static void setNameLookup(Function<UUID, String> lookup) {
        names = lookup == null ? Submitter::localName : lookup;
    }

    private static String localName(UUID id) {
        if (Bukkit.getServer() == null) return null;
        Player online = Bukkit.getPlayer(id);
        if (online != null) return online.getName();
        OfflinePlayer off = Bukkit.getOfflinePlayer(id); // local user cache, no web lookup for a UUID
        return off.getName();
    }
}
