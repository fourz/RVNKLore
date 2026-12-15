package org.fourz.RVNKLore.util;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #2648: an item given to a full inventory is dropped at the player's feet, not lost. */
class InventoryGiveTest {

    private Player player;
    private PlayerInventory inventory;
    private World world;
    private Location feet;

    @BeforeEach
    void setUp() {
        player = mock(Player.class);
        inventory = mock(PlayerInventory.class);
        world = mock(World.class);
        feet = mock(Location.class);
        when(player.getInventory()).thenReturn(inventory);
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(feet);
    }

    private static ItemStack stack(int amount) {
        ItemStack s = mock(ItemStack.class);
        when(s.getAmount()).thenReturn(amount);
        return s;
    }

    @Test
    void everythingFitsNothingDrops() {
        when(inventory.addItem(any(ItemStack[].class))).thenReturn(new HashMap<>());
        assertEquals(0, InventoryGive.giveOrDrop(player, stack(1)));
        verify(world, never()).dropItemNaturally(any(), any());
        verify(player, never()).sendMessage(anyString());
    }

    @Test
    void aFullInventoryDropsTheRestAndTellsThePlayer() {
        ItemStack book = stack(1);
        HashMap<Integer, ItemStack> leftover = new HashMap<>();
        leftover.put(0, book);
        when(inventory.addItem(any(ItemStack[].class))).thenReturn(leftover);

        assertEquals(1, InventoryGive.giveOrDrop(player, book));
        verify(world).dropItemNaturally(feet, book);
        verify(player).sendMessage(InventoryGive.DROPPED_MESSAGE);
    }

    @Test
    void nullItemsAndPlayersAreSkipped() {
        assertEquals(0, InventoryGive.giveOrDrop(null, stack(1)));
        assertEquals(0, InventoryGive.giveOrDrop(player, (ItemStack) null));
        verify(inventory, never()).addItem(any(ItemStack[].class));
    }

    @Test
    void theSenderNoteIsEmptyUnlessSomethingDropped() {
        assertEquals("", InventoryGive.droppedNote(0));
        assertTrue(InventoryGive.droppedNote(2).contains("dropped at their feet"));
    }
}
