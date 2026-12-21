package org.fourz.RVNKLore.wings;

import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Stamps tier I on any elytra a player gets (pickup, join scan, first glide) and resets a pair to
 * tier I when someone other than its owner starts gliding with it ("reset on trade", #2730).
 */
public final class WingsListener implements Listener {

    private final WingsItem wings;
    private final BooleanSupplier enabled;

    public WingsListener(WingsItem wings, BooleanSupplier enabled) {
        this.wings = wings;
        this.enabled = enabled;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        if (!enabled.getAsBoolean() || !(e.getEntity() instanceof Player p)) return;
        ItemStack item = e.getItem().getItemStack();
        if (WingsItem.isElytra(item) && wings.tier(item) == 0) {
            wings.apply(item, WingsTiers.MIN, p.getUniqueId(), false);
            e.getItem().setItemStack(item);
            p.sendMessage(ChatColor.DARK_AQUA + "[Wings] " + ChatColor.WHITE + "Tier I elytra ("
                    + WingsTiers.maxDurability(WingsTiers.MIN) + " durability). " + ChatColor.GRAY + "/wings to upgrade.");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        if (!enabled.getAsBoolean()) return;
        Player p = e.getPlayer();
        PlayerInventory inv = p.getInventory();
        ItemStack[] contents = inv.getContents();
        boolean changed = false;
        for (ItemStack item : contents) {
            if (WingsItem.isElytra(item) && wings.tier(item) == 0) {
                wings.apply(item, WingsTiers.MIN, p.getUniqueId(), false);
                changed = true;
            }
        }
        if (changed) inv.setContents(contents);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onGlide(EntityToggleGlideEvent e) {
        if (!enabled.getAsBoolean() || !e.isGliding() || !(e.getEntity() instanceof Player p)) return;
        ItemStack chest = p.getInventory().getChestplate();
        if (!WingsItem.isElytra(chest)) return;
        UUID me = p.getUniqueId();
        int tier = wings.tier(chest);
        UUID owner = wings.owner(chest);
        if (tier == 0) {
            wings.apply(chest, WingsTiers.MIN, me, false);
            p.getInventory().setChestplate(chest);
        } else if (owner != null && !owner.equals(me)) {
            wings.apply(chest, WingsTiers.MIN, me, false);
            p.getInventory().setChestplate(chest);
            if (tier > WingsTiers.MIN) {
                p.sendMessage(ChatColor.DARK_AQUA + "[Wings] " + ChatColor.WHITE + "These wings were tuned for someone else: back to tier I. "
                        + ChatColor.GRAY + "/wings to upgrade.");
            }
        }
    }
}
