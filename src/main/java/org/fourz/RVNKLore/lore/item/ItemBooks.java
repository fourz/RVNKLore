package org.fourz.RVNKLore.lore.item;

import org.bukkit.ChatColor;
import org.fourz.RVNKLore.util.AsciiPunctuation;

/**
 * Title and author for a written book made from a lore item (#2640).
 *
 * <p>Both lanes use it: the live item ({@link ItemManager}) and the baked loot table
 * ({@link RngItemServiceImpl}). Before #2640 both wrote an empty title and author, so the
 * player saw an untitled book. Books made from a lore entry keep their own path
 * ({@code LoreBookManager}), with the entry's submitter as author.</p>
 */
public final class ItemBooks {

    /** The author of every lore item book. Decided with Derek, 2026-12-14. */
    public static final String AUTHOR = "Ravenkraft Archive";

    /** Vanilla's limit for a written book title. A longer title does not load. */
    public static final int MAX_TITLE = 32;

    private static final String FALLBACK_TITLE = "Lore Book";

    private ItemBooks() {
    }

    /**
     * The book title from the item's display name: colour codes stripped, punctuation made
     * ASCII, at most {@value #MAX_TITLE} characters ("..." marks a cut). A blank name gives
     * "Lore Book".
     */
    public static String title(String displayName) {
        String plain = displayName == null ? "" : ChatColor.stripColor(displayName);
        plain = AsciiPunctuation.normalize(plain == null ? "" : plain).trim();
        if (plain.isEmpty()) {
            return FALLBACK_TITLE;
        }
        return plain.length() <= MAX_TITLE ? plain : plain.substring(0, MAX_TITLE - 3).trim() + "...";
    }
}
