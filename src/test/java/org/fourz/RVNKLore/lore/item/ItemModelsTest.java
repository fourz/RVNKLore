package org.fourz.RVNKLore.lore.item;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #2614: lore items may name their model (item_model); mickyhats models are hats. */
class ItemModelsTest {

    @Test
    void bareNameIsAMickyhatsHat() {
        assertEquals("mickyhats:raven_hat", ItemModels.normalize("Raven_Hat"));
        assertTrue(ItemModels.isHat(ItemModels.normalize("raven_hat")));
    }

    @Test
    void otherNamespacesAreKeptAndAreNotHats() {
        assertEquals("minecraft:diamond", ItemModels.normalize("minecraft:diamond"));
        assertFalse(ItemModels.isHat("minecraft:diamond"));
    }

    @Test
    void invalidIdsAreNull() {
        assertNull(ItemModels.normalize(null));
        assertNull(ItemModels.normalize("  "));
        assertNull(ItemModels.normalize("raven hat"));
        assertNull(ItemModels.normalize("mickyhats:"));
        assertNull(ItemModels.normalize("Bad Ns:x"));
    }
}
