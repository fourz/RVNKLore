package org.fourz.RVNKLore.wings;

import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Reads and writes the wings tier on an elytra (#2730). The tier and owner live in the item's
 * persistent data, so they travel with the pair (anvil, chests, shops); the maximum durability is the
 * item's own {@code max_damage} component, which the client shows on the durability bar.
 */
public final class WingsItem {

    /** Marks our lore line so it can be replaced without touching other lines. */
    static final String LORE_PREFIX = ChatColor.DARK_AQUA + "Wings ";

    private final NamespacedKey tierKey;
    private final NamespacedKey ownerKey;

    public WingsItem(Plugin plugin) {
        this.tierKey = new NamespacedKey(plugin, "wings_tier");
        this.ownerKey = new NamespacedKey(plugin, "wings_owner");
    }

    public static boolean isElytra(ItemStack item) {
        return item != null && item.getType() == Material.ELYTRA;
    }

    /** The stored tier, or 0 when the pair was never stamped. */
    public int tier(ItemStack item) {
        if (!isElytra(item) || !item.hasItemMeta()) return 0;
        Integer t = item.getItemMeta().getPersistentDataContainer().get(tierKey, PersistentDataType.INTEGER);
        return t == null ? 0 : t;
    }

    /** The stored owner, or null. */
    public UUID owner(ItemStack item) {
        if (!isElytra(item) || !item.hasItemMeta()) return null;
        String s = item.getItemMeta().getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Current damage and maximum durability of the pair ({@code [damage, max]}). */
    public int[] durability(ItemStack item) {
        ItemMeta meta = item.getItemMeta();
        if (!(meta instanceof Damageable d)) return new int[]{0, WingsTiers.VANILLA_MAX_DURABILITY};
        int max = d.hasMaxDamage() ? d.getMaxDamage() : WingsTiers.VANILLA_MAX_DURABILITY;
        return new int[]{d.getDamage(), max};
    }

    /**
     * Sets the pair to {@code tier} owned by {@code owner}: maximum durability, damage rescaled to the
     * same share, name and lore line. {@code repair} also clears the damage. Changes {@code item} in place.
     */
    public void apply(ItemStack item, int tier, UUID owner, boolean repair) {
        if (!isElytra(item)) return;
        int t = WingsTiers.clamp(tier);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return;
        if (meta instanceof Damageable d) {
            int oldMax = d.hasMaxDamage() ? d.getMaxDamage() : WingsTiers.VANILLA_MAX_DURABILITY;
            int newMax = WingsTiers.maxDurability(t);
            int damage = repair ? 0 : WingsTiers.rescaleDamage(d.getDamage(), oldMax, newMax);
            d.setMaxDamage(newMax);
            d.setDamage(damage);
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(tierKey, PersistentDataType.INTEGER, t);
        if (owner != null) pdc.set(ownerKey, PersistentDataType.STRING, owner.toString());
        meta.setItemName("Elytra " + WingsTiers.roman(t));
        List<String> lore = meta.hasLore() ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
        lore.removeIf(line -> line.startsWith(LORE_PREFIX));
        lore.add(0, LORE_PREFIX + WingsTiers.roman(t) + ChatColor.GRAY + " - "
                + WingsTiers.maxDurability(t) + " durability");
        meta.setLore(lore);
        item.setItemMeta(meta);
    }
}
