package org.fourz.RVNKLore.api;

import org.bukkit.Material;
import org.fourz.RVNKLore.data.dto.ItemPropertiesDTO;
import org.fourz.RVNKLore.lore.item.ItemProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #2614: a PUT that changes only itemModel is a change, so it is saved (it was read as a no-op). */
class ItemModelNoChangeTest {

    @Test
    void itemModelOnlyChangeIsAChange() {
        ItemProperties p = new ItemProperties(Material.CARVED_PUMPKIN, "Ravenland Cap");
        ItemPropertiesDTO before = ItemPropertiesDTO.from(p);
        p.setItemModel("mickyhats:raven_hat");
        assertFalse(LoreApiEndpointImpl.isNoChange(before, null, p));
    }

    @Test
    void clearingItemModelIsAChange() {
        ItemProperties p = new ItemProperties(Material.CARVED_PUMPKIN, "Ravenland Cap");
        p.setItemModel("mickyhats:raven_hat");
        ItemPropertiesDTO before = ItemPropertiesDTO.from(p);
        p.setItemModel(null);
        assertFalse(LoreApiEndpointImpl.isNoChange(before, "mickyhats:raven_hat", p));
    }

    @Test
    void sameItemModelIsNoChange() {
        ItemProperties p = new ItemProperties(Material.CARVED_PUMPKIN, "Ravenland Cap");
        p.setItemModel("mickyhats:raven_hat");
        ItemPropertiesDTO before = ItemPropertiesDTO.from(p);
        assertTrue(LoreApiEndpointImpl.isNoChange(before, "mickyhats:raven_hat", p));
    }
}
