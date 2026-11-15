package org.fourz.RVNKLore.handler.sign;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #1895: a lectern is stocked only when the slot holds a book AND has_book is true. */
class HandlerSignTomeStockedTest {

    private static ItemStack book() {
        ItemStack s = mock(ItemStack.class);
        when(s.getType()).thenReturn(Material.WRITTEN_BOOK);
        return s;
    }

    @Test
    void bookAndHasBookIsStocked() {
        assertTrue(HandlerSignTome.isStocked(book(), true));
    }

    @Test
    void bookWithHasBookFalseIsNotStocked() {
        // The /fill case from #1895: the block entity keeps its Book, has_book=false.
        assertFalse(HandlerSignTome.isStocked(book(), false));
    }

    @Test
    void emptySlotIsNotStocked() {
        assertFalse(HandlerSignTome.isStocked(null, true));
        assertFalse(HandlerSignTome.isStocked(null, false));
    }

    @Test
    void airSlotIsNotStocked() {
        ItemStack air = mock(ItemStack.class);
        when(air.getType()).thenReturn(Material.AIR);
        assertFalse(HandlerSignTome.isStocked(air, true));
    }
}
