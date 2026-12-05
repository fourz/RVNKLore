package org.fourz.RVNKLore.lore;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * #2518: a resolved lore location whose world unloads (and loads again as a new World) must not hand out the stale
 * Location. Paper's Location.getWorld() throws "World unloaded" for it, which emptied the proximity cache on Dev.
 */
class LoreEntryWorldUnloadTest {

    static World world(String name) {
        World w = mock(World.class);
        when(w.getName()).thenReturn(name);
        when(w.getUID()).thenReturn(UUID.randomUUID());
        return w;
    }

    @Test
    void aLocationInAnUnloadedWorldGoesBackToDeferredAndResolvesAgainstTheNewWorld() {
        World first = world("zothique");
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(mock(Server.class));
            bukkit.when(() -> Bukkit.getWorld("zothique")).thenReturn(first);
            bukkit.when(() -> Bukkit.getWorld(first.getUID())).thenReturn(first);
            LoreEntry e = new LoreEntry();
            e.applyLocationByWorldName("zothique", 10, 70, 20);
            assertSame(first, e.getLocation().getWorld());

            // The world unloads: the server no longer knows it.
            bukkit.when(() -> Bukkit.getWorld("zothique")).thenReturn(null);
            bukkit.when(() -> Bukkit.getWorld(first.getUID())).thenReturn(null);
            assertNull(e.getLocation(), "a location in an unloaded world is not handed out");
            assertTrue(e.hasUnresolvedLocation());
            assertEquals("zothique", e.getDeferredWorldName());
            assertEquals("zothique", e.getStoredLocation().world(), "the stored coordinates survive");

            // It loads again as a new World object: the entry resolves against that one.
            World second = world("zothique");
            bukkit.when(() -> Bukkit.getWorld("zothique")).thenReturn(second);
            bukkit.when(() -> Bukkit.getWorld(second.getUID())).thenReturn(second);
            Location again = e.getLocation();
            assertNotNull(again);
            assertSame(second, again.getWorld());
            assertEquals(10, again.getX());
            assertEquals(70, again.getY());
            assertEquals(20, again.getZ());
        }
    }

    @Test
    void aDeferredEntryResolvesThenSurvivesAnUnload() {
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(mock(Server.class));
            LoreEntry e = new LoreEntry();
            e.applyLocationByWorldName("southmesa", 1, 2, 3);        // not loaded yet: deferred
            assertTrue(e.hasUnresolvedLocation());
            World w = world("southmesa");
            bukkit.when(() -> Bukkit.getWorld("southmesa")).thenReturn(w);
            bukkit.when(() -> Bukkit.getWorld(w.getUID())).thenReturn(w);
            assertNotNull(e.getLocation());
            bukkit.when(() -> Bukkit.getWorld("southmesa")).thenReturn(null);
            bukkit.when(() -> Bukkit.getWorld(w.getUID())).thenReturn(null);
            assertNull(e.getLocation());
            assertEquals("southmesa", e.getDeferredWorldName());
        }
    }

    /** Paper may give the reloaded world the same UID: the stale Location still goes, because the object differs. */
    @Test
    void aReloadedWorldWithTheSameUidStillReplacesTheStaleLocation() {
        UUID uid = UUID.randomUUID();
        World first = mock(World.class), second = mock(World.class);
        when(first.getName()).thenReturn("w"); when(first.getUID()).thenReturn(uid);
        when(second.getName()).thenReturn("w"); when(second.getUID()).thenReturn(uid);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(mock(Server.class));
            bukkit.when(() -> Bukkit.getWorld("w")).thenReturn(first);
            bukkit.when(() -> Bukkit.getWorld(uid)).thenReturn(first);
            LoreEntry e = new LoreEntry();
            e.applyLocationByWorldName("w", 5, 6, 7);
            assertSame(first, e.getLocation().getWorld());
            bukkit.when(() -> Bukkit.getWorld("w")).thenReturn(second);
            bukkit.when(() -> Bukkit.getWorld(uid)).thenReturn(second);
            assertSame(second, e.getLocation().getWorld());
        }
    }

    /** With no server (other unit tests build Locations on mock worlds), a location is kept as it is. */
    @Test
    void withNoServerTheLocationIsKept() {
        World w = world("x");
        LoreEntry e = new LoreEntry();
        e.setLocation(new Location(w, 1, 2, 3));
        assertSame(w, e.getLocation().getWorld());
    }
}
