package org.fourz.RVNKLore.lore.item;

import org.bukkit.ChatColor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #2640: lore item books carry a title and an author. */
class ItemBooksTest {

    @Test
    void titleIsTheDisplayNameWithoutColour() {
        assertEquals("Archea Navigator's Chart", ItemBooks.title(ChatColor.GOLD + "Archea Navigator's Chart"));
    }

    @Test
    void titleIsAsciiAndAtMost32Chars() {
        assertEquals("The Fragile Worlds Charter", ItemBooks.title("The Fragile Worlds Charter"));
        assertEquals("It's late", ItemBooks.title("It’s late"));
        String longTitle = ItemBooks.title("The Long and Winding Account of the Skylands Expedition");
        assertTrue(longTitle.length() <= ItemBooks.MAX_TITLE, longTitle);
        assertTrue(longTitle.endsWith("..."), longTitle);
    }

    @Test
    void blankNameGivesAFallbackTitle() {
        assertEquals("Lore Book", ItemBooks.title(null));
        assertEquals("Lore Book", ItemBooks.title(ChatColor.RED + "  "));
    }

    @Test
    void authorIsTheArchive() {
        assertEquals("Ravenkraft Archive", ItemBooks.AUTHOR);
    }
}
