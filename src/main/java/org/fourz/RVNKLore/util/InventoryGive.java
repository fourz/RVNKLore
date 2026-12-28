package org.fourz.RVNKLore.util;

import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * Gives items to a player without losing any (#2648).
 *
 * <p>{@code addItem} returns what did not fit. Before #2648, 12 callers ignored it, so an item
 * given to a full inventory was lost and the command still reported success. This adds what
 * fits, drops the rest at the player's feet and tells the player.</p>
 */
public final class InventoryGive {

    /** What the player sees when something was dropped. */
    public static final String DROPPED_MESSAGE =
        ChatColor.YELLOW + "Your inventory was full. The rest was dropped at your feet.";

    /**
     * Told about every give, after the items are added (#2870: collection progress). Null until the
     * plugin sets it; a failing observer never stops the give.
     */
    private static volatile BiConsumer<Player, ItemStack[]> observer;

    private InventoryGive() {
    }

    public static void setObserver(BiConsumer<Player, ItemStack[]> giveObserver) {
        observer = giveObserver;
    }

    /**
     * Add the items to the player's inventory; drop what does not fit at their feet.
     *
     * @return how many items were dropped (0 when everything fit). Null items are skipped.
     */
    public static int giveOrDrop(Player player, ItemStack... items) {
        if (player == null || items == null) {
            return 0;
        }
        ItemStack[] stacks = Arrays.stream(items).filter(Objects::nonNull).toArray(ItemStack[]::new);
        if (stacks.length == 0) {
            return 0;
        }
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(stacks);
        int dropped = 0;
        for (ItemStack stack : leftover.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), stack);
            dropped += stack.getAmount();
        }
        if (dropped > 0) {
            player.sendMessage(DROPPED_MESSAGE);
        }
        BiConsumer<Player, ItemStack[]> o = observer;
        if (o != null) {
            try {
                o.accept(player, stacks);
            } catch (RuntimeException ignored) {
                // never let progress tracking break a give
            }
        }
        return dropped;
    }

    /** A note for a command's reply to the sender: empty when nothing was dropped. */
    public static String droppedNote(int dropped) {
        return dropped > 0 ? ChatColor.YELLOW + " (inventory full: dropped at their feet)" : "";
    }
}
