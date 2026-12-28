package org.fourz.RVNKLore.lore.item.collection.progress;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Feeds collection progress from the moments a player obtains a lore item (#2870).
 *
 * <p>The design is silent on the trigger, so these are the simple, robust ones. Each reads the
 * {@code rvnklore:lore_entry_id} tag on items, on the main thread (cheap, in memory), and hands
 * only new entries that some collection requires to the tracker, which does the SQL on its worker:</p>
 * <ul>
 *   <li><b>Given by the plugin</b> - every give path goes through {@code InventoryGive}, which
 *       calls {@link #onGiven}: {@code /lore item give}, {@code /lore get --item}, book gives, vote
 *       heads, quest and reward items.</li>
 *   <li><b>Picked up</b> - {@link EntityPickupItemEvent}.</li>
 *   <li><b>Inventory closed</b> - covers taking from a chest, crafting, trading.</li>
 *   <li><b>Join</b> - a scan two seconds after join, for items obtained before this version.</li>
 *   <li>The {@code view}, {@code claim} and {@code progress} commands scan too, bypassing the cache.</li>
 * </ul>
 */
public final class CollectionProgressListener implements Listener {

    private final Plugin plugin;
    private final CollectionProgressTracker tracker;
    private final NamespacedKey entryKey;
    /** Entries already sent for each online player this session: skips repeat SQL on every close. */
    private final Map<UUID, Set<UUID>> sent = new ConcurrentHashMap<>();

    public CollectionProgressListener(Plugin plugin, CollectionProgressTracker tracker) {
        this.plugin = plugin;
        this.tracker = tracker;
        this.entryKey = new NamespacedKey(plugin, "lore_entry_id");
    }

    /** Lore entry ids on these items (the {@code lore_entry_id} PDC tag). Main thread. */
    public static Set<UUID> entryIds(ItemStack[] items, NamespacedKey key) {
        Set<UUID> out = new HashSet<>();
        if (items == null) return out;
        for (ItemStack item : items) {
            UUID id = entryId(item, key);
            if (id != null) out.add(id);
        }
        return out;
    }

    static UUID entryId(ItemStack item, NamespacedKey key) {
        if (item == null || !item.hasItemMeta()) return null;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;
        String raw = meta.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        if (raw == null) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Called by InventoryGive after it gives items to a player. */
    public void onGiven(Player player, ItemStack[] items) {
        submit(player, entryIds(items, entryKey));
    }

    /** Scan the player's whole inventory and record what is new. Main thread. */
    public void scan(Player player) {
        submit(player, entryIds(player.getInventory().getContents(), entryKey));
    }

    private void submit(Player player, Collection<UUID> found) {
        if (player == null || found.isEmpty()) return;
        Set<UUID> tracked = tracker.trackedEntries();
        Set<UUID> seen = sent.computeIfAbsent(player.getUniqueId(), k -> ConcurrentHashMap.newKeySet());
        Set<UUID> fresh = new HashSet<>();
        for (UUID id : found) {
            if (tracked.contains(id) && !seen.contains(id)) fresh.add(id);
        }
        if (fresh.isEmpty()) return;
        seen.addAll(fresh);
        tracker.record(player.getUniqueId(), fresh);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        UUID id = entryId(event.getItem().getItemStack(), entryKey);
        if (id != null) submit(player, Set.of(id));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player player) {
            scan(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            Player player = plugin.getServer().getPlayer(id);
            if (player != null && player.isOnline()) scan(player);
        }, 40L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        sent.remove(event.getPlayer().getUniqueId());
    }

    /** Forget what was sent for a player, so the next scan records again (after an unlock). */
    public void forget(UUID player) {
        sent.remove(player);
    }
}
