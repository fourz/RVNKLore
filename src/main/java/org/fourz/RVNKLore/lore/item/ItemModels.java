package org.fourz.RVNKLore.lore.item;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.EquippableComponent;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The {@code minecraft:item_model} component for lore items (#2614, Micky's hat spec). A lore
 * item may name its model directly, e.g. {@code mickyhats:raven_hat}, instead of (or besides)
 * a custom_model_data number. A model in the {@code mickyhats} namespace is a hat: it also gets
 * {@code equippable} (head slot, no camera overlay) so it can be worn without the pumpkin blur.
 */
public final class ItemModels {

    public static final String HAT_NAMESPACE = "mickyhats";
    private static final Pattern NS = Pattern.compile("[a-z0-9_.\\-]+");
    private static final Pattern PATH = Pattern.compile("[a-z0-9_.\\-/]+");

    private ItemModels() {}

    /**
     * Normalizes an item model id: lower case; a bare name gets the mickyhats namespace.
     * Returns null when it is not a valid resource id.
     */
    public static String normalize(String raw) {
        if (raw == null) return null;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return null;
        int c = s.indexOf(':');
        String ns = c < 0 ? HAT_NAMESPACE : s.substring(0, c);
        String path = c < 0 ? s : s.substring(c + 1);
        if (!NS.matcher(ns).matches() || !PATH.matcher(path).matches()) return null;
        return ns + ":" + path;
    }

    public static boolean isHat(String normalized) {
        return normalized != null && normalized.startsWith(HAT_NAMESPACE + ":");
    }

    /** Sets the item model (and head equippable for hats) on the meta. No-op for a bad id. */
    public static void apply(ItemMeta meta, String itemModel) {
        String n = normalize(itemModel);
        if (meta == null || n == null) return;
        meta.setItemModel(NamespacedKey.fromString(n));
        if (isHat(n)) {
            EquippableComponent eq = meta.getEquippable();
            eq.setSlot(EquipmentSlot.HEAD);
            eq.setCameraOverlay(null);
            meta.setEquippable(eq);
        }
    }
}
