package org.fourz.RVNKLore.handler.sign;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #2505: a book-first [Tome] tries every catalog name the book on the lectern can carry. */
class HandlerSignTomeBookFirstTest {

    @Test
    void plainWrittenBookOffersTitleThenLibraryName() {
        // A vanilla book has a title and author but no display name and no stamp.
        assertEquals(List.of("Matthew Joseph Crump", "Matthew Joseph Crump by Ravenkraft"),
            HandlerSignTome.bookFirstCandidates(null, null, "Matthew Joseph Crump", "Ravenkraft"));
    }

    @Test
    void stampAndDisplayNameComeFirst() {
        assertEquals(List.of("Stamped", "§6Shown".substring(2), "Title", "Title by Author"),
            HandlerSignTome.bookFirstCandidates("Stamped", "§6Shown", "Title", "Author"));
    }

    @Test
    void duplicatesAndColourAreCollapsed() {
        // A minted lore book: stamp, display name and title all name the same item.
        // The library name keeps the book's own title text, as [Library] catalogues it.
        assertEquals(List.of("Ravenforge Waybill", "ravenforge waybill by Wiz"),
            HandlerSignTome.bookFirstCandidates("Ravenforge Waybill", "§6Ravenforge Waybill",
                "ravenforge waybill", "Wiz"));
    }

    @Test
    void blanksAreDropped() {
        assertTrue(HandlerSignTome.bookFirstCandidates(null, "  ", "", null).isEmpty());
        assertEquals(List.of("Title"),
            HandlerSignTome.bookFirstCandidates(null, null, "Title", "  "));
    }
}
