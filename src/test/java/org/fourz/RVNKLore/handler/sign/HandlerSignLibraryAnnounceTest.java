package org.fourz.RVNKLore.handler.sign;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The library designation line was sent twice for one interaction on Event. */
class HandlerSignLibraryAnnounceTest {

    private static final long NOW = 1_000_000L;

    @Test
    void firstDesignationAnnounces() {
        assertTrue(HandlerSignLibrary.shouldAnnounce(false, null, NOW));
    }

    @Test
    void repeatForSameSignInsideWindowIsQuiet() {
        assertFalse(HandlerSignLibrary.shouldAnnounce(false, NOW - 100, NOW));
    }

    @Test
    void repeatAfterWindowAnnouncesAgain() {
        assertTrue(HandlerSignLibrary.shouldAnnounce(false,
            NOW - HandlerSignLibrary.ANNOUNCE_WINDOW_MS - 1, NOW));
    }

    @Test
    void reEditOfDesignatedLecternIsQuiet() {
        assertFalse(HandlerSignLibrary.shouldAnnounce(true, null, NOW));
    }
}
