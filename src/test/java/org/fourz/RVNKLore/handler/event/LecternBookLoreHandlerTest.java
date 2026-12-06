package org.fourz.RVNKLore.handler.event;

import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.lore.LoreType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1501: books catalogued on a [Library] lectern were stored with no pages, and books that
 * RVNKLore minted itself (blank title, name only in the custom name) failed with "Name is required".
 */
@DisplayName("LecternBookLoreHandler library entry")
class LecternBookLoreHandlerTest {

    private static final UUID PLAYER_ID = UUID.fromString("0e94bd8f-a7eb-47b8-9100-38d640249cb7");
    private static final LocalDateTime WHEN = LocalDateTime.of(2026, 11, 21, 19, 53, 44);

    private static Player player() {
        Player p = mock(Player.class);
        when(p.getUniqueId()).thenReturn(PLAYER_ID);
        when(p.getName()).thenReturn("wizardofire");
        return p;
    }

    private static LoreEntry build(String title, String author, List<String> pages) {
        return LecternBookLoreHandler.buildLibraryEntry(player(), new Location(null, 10, 64, -20),
            title, author, pages, WHEN);
    }

    @Test
    @DisplayName("a 2-page book carries both pages on the entry")
    void carriesPages() {
        LoreEntry entry = build("Arcology", "wizardofire", List.of("First page", "Second page"));
        assertEquals(List.of("First page", "Second page"), entry.getBookPages());
        assertEquals("2", entry.getMetadata("page_count"));
        assertEquals("library_book", entry.getMetadata("sub_type"));
        assertEquals("WRITTEN_BOOK", entry.getMetadata("material"));
        assertEquals(LoreType.ITEM, entry.getType());
        assertEquals("Arcology by wizardofire", entry.getName());
    }

    @Test
    @DisplayName("a book with no pages carries none, so item_properties is left alone")
    void noPages() {
        assertNull(build("Empty", "wizardofire", List.of()).getBookPages());
        assertNull(build("Empty", "wizardofire", null).getBookPages());
    }

    @Test
    @DisplayName("the book's own title wins")
    void titleFromMeta() {
        assertEquals("Heralds Tome", LecternBookLoreHandler.resolveBookTitle("Heralds Tome", "Other"));
    }

    @Test
    @DisplayName("a blank title falls back to the colour-stripped custom name")
    void blankTitleUsesDisplayName() {
        String display = ChatColor.GOLD + "The Lodestone Key";
        assertEquals("The Lodestone Key", LecternBookLoreHandler.resolveBookTitle("", display));
        assertEquals("The Lodestone Key", LecternBookLoreHandler.resolveBookTitle("   ", display));
        assertEquals("The Lodestone Key", LecternBookLoreHandler.resolveBookTitle(null, display));
    }

    @Test
    @DisplayName("no title and no custom name resolves to null, so the player is told")
    void noNameAtAll() {
        assertNull(LecternBookLoreHandler.resolveBookTitle("", null));
        assertNull(LecternBookLoreHandler.resolveBookTitle(null, ChatColor.GOLD + " "));
    }

    @Test
    @DisplayName("a blank author falls back to the player")
    void blankAuthorUsesPlayer() {
        assertEquals("wizardofire", LecternBookLoreHandler.resolveBookAuthor("", "wizardofire"));
        assertEquals("wizardofire", LecternBookLoreHandler.resolveBookAuthor(null, "wizardofire"));
        assertEquals("QA", LecternBookLoreHandler.resolveBookAuthor("QA", "wizardofire"));
    }

    /** #2548: a copy of a minted lore item (it carries rvnklore:lore_item_name) is not catalogued again. */
    @org.junit.jupiter.api.Test
    void aCopyOfACataloguedItemIsNotANewLibraryBook() {
        org.junit.jupiter.api.Assertions.assertTrue(LecternBookLoreHandler.isCataloguedCopy("Archea Navigator's Chart"));
        org.junit.jupiter.api.Assertions.assertFalse(LecternBookLoreHandler.isCataloguedCopy(null));
        org.junit.jupiter.api.Assertions.assertFalse(LecternBookLoreHandler.isCataloguedCopy("  "));
    }
}
