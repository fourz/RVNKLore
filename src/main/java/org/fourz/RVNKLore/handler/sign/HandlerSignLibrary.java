package org.fourz.RVNKLore.handler.sign;

import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.SignChangeEvent;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.handler.DefaultLoreHandler;
import org.fourz.RVNKLore.lore.LoreType;
import org.fourz.RVNKLore.util.LecternSignUtil;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.HashMap;
import java.util.Map;

/**
 * Designates a lectern as a lore-cataloguing "library lectern".
 *
 * <p>Placing a sign with {@code [Library]} on the first line, mounted on any face of a
 * lectern, marks that lectern. Written books later placed on it are catalogued as lore by
 * {@link org.fourz.RVNKLore.handler.event.LecternBookLoreHandler} (subject to approval).
 * The physical sign IS the designation — removing it un-designates the lectern. This
 * handler only validates and formats the sign; it does not itself create a lore entry.</p>
 */
public class HandlerSignLibrary extends DefaultLoreHandler {
    private static final String LIBRARY_SIGN_HEADER = "[Library]";

    /**
     * Line-0 text written when a {@code [Library]} sign is refused.
     *
     * <p>Must NOT strip down to {@code [Library]}. This previously wrote {@code RED + "[Library]"},
     * which looks refused but still reads as the tag once colour is stripped — so
     * {@code LecternSignUtil.isLibraryLectern} matched it and the lectern was designated anyway,
     * cataloguing books placed on it despite the refusal. Found while fixing the same flaw in the
     * copied-from pattern (#1888).</p>
     */
    private static final String REJECTED_HEADER = ChatColor.RED + "[!Library]";
    private final LogManager logger;

    /** Window in which a repeat designation line for the same sign block is suppressed. */
    static final long ANNOUNCE_WINDOW_MS = 2000L;
    /** Sign block key to the time the designation line last went out. Main thread only. */
    private final Map<String, Long> lastAnnounced = new HashMap<>();

    public HandlerSignLibrary(RVNKLore plugin) {
        super(plugin);
        this.logger = LogManager.getInstance(plugin, "HandlerSignLibrary");
    }

    @Override
    public void initialize() {
        logger.debug("Initializing sign library handler");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        if (!event.getLine(0).equalsIgnoreCase(LIBRARY_SIGN_HEADER)) {
            return;
        }

        Player player = event.getPlayer();
        Block block = event.getBlock();

        if (!player.hasPermission("rvnklore.sign.library")) {
            logger.debug(player.getName() + " tried to create a library sign but lacks permission");
            event.setLine(0, REJECTED_HEADER);
            player.sendMessage(ChatColor.RED + "You don't have permission to create library signs.");
            return;
        }

        // The sign must be mounted on a lectern for the designation to mean anything.
        Block attached = LecternSignUtil.getAttachedBlock(block);
        if (attached == null || attached.getType() != Material.LECTERN) {
            event.setLine(0, REJECTED_HEADER);
            player.sendMessage(ChatColor.RED + "A [Library] sign must be placed on a lectern.");
            return;
        }

        // Read the designation BEFORE this edit is applied: the block state still holds the old text.
        boolean alreadyDesignated = LecternSignUtil.isLibraryLectern(attached);

        event.setLine(0, ChatColor.DARK_BLUE + "[" + ChatColor.BLUE + "Library" + ChatColor.DARK_BLUE + "]");

        String key = locationKey(block);
        long now = System.currentTimeMillis();
        if (shouldAnnounce(alreadyDesignated, lastAnnounced.get(key), now)) {
            lastAnnounced.put(key, now);
            lastAnnounced.values().removeIf(at -> now - at > ANNOUNCE_WINDOW_MS);
            player.sendMessage(ChatColor.GREEN
                + "This lectern now catalogs written books placed on it as lore (subject to approval).");
        }
        logger.debug("Library lectern designated by " + player.getName() + " at " + block.getLocation()
            + (alreadyDesignated ? " (already designated)" : ""));
    }

    /**
     * Decide whether to send the designation line for one sign edit.
     *
     * <p>The line was seen twice for one interaction on Event. It now goes out only when the
     * edit changes the lectern from plain to library, and at most once per sign block in
     * {@link #ANNOUNCE_WINDOW_MS}. A re-edit of a sign that already designates the lectern, or
     * a second SignChangeEvent for the same sign, stays quiet.</p>
     *
     * @param alreadyDesignated the lectern carried a {@code [Library]} sign before this edit
     * @param lastAnnouncedAt   when the line last went out for this sign block, or null
     * @param now               the current time in milliseconds
     */
    static boolean shouldAnnounce(boolean alreadyDesignated, Long lastAnnouncedAt, long now) {
        if (alreadyDesignated) return false;
        return lastAnnouncedAt == null || now - lastAnnouncedAt > ANNOUNCE_WINDOW_MS;
    }

    private static String locationKey(Block block) {
        return (block.getWorld() != null ? block.getWorld().getName() : "?")
            + ":" + block.getX() + ":" + block.getY() + ":" + block.getZ();
    }

    @Override
    public LoreType getHandlerType() {
        return LoreType.GENERIC;
    }
}
