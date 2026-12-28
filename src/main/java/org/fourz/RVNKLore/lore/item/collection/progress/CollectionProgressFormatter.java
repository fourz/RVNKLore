package org.fourz.RVNKLore.lore.item.collection.progress;

import org.bukkit.ChatColor;
import org.fourz.RVNKLore.lore.item.collection.LoreCollection;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Text for {@code /lore collection progress|view|claim} (#2870). Pure: no server needed. */
public final class CollectionProgressFormatter {

    private CollectionProgressFormatter() {
    }

    public static List<String> progress(String playerName, List<CollectionProgressTracker.ProgressView> views) {
        List<String> out = new ArrayList<>();
        out.add(ChatColor.GOLD + "===== Collections: " + playerName + " =====");
        if (views.isEmpty()) {
            out.add(ChatColor.GRAY + "No collections with lore items yet.");
            return out;
        }
        int done = 0;
        for (CollectionProgressTracker.ProgressView v : views) {
            String head = ChatColor.WHITE + v.name() + ChatColor.DARK_GRAY + " [" + v.id() + "] ";
            if (v.locked()) {
                out.add(ChatColor.DARK_GRAY + " \u2716 " + head + ChatColor.GRAY + "locked");
            } else if (v.completed()) {
                done++;
                out.add(ChatColor.GREEN + " \u2713 " + head + ChatColor.GREEN + v.collected() + "/" + v.required()
                        + " complete" + (v.rewardsWaiting()
                        ? ChatColor.YELLOW + " - rewards waiting: /lore collection claim " + v.id()
                        : ChatColor.GRAY + " - claimed"));
            } else {
                int pct = v.required() == 0 ? 0 : (int) Math.floor(100.0 * v.collected() / v.required());
                out.add(ChatColor.YELLOW + " \u25c6 " + head + ChatColor.YELLOW + v.collected() + "/" + v.required()
                        + ChatColor.GRAY + " (" + pct + "%)");
            }
        }
        out.add(ChatColor.GRAY + "Complete: " + done + "/" + views.size()
                + ". Details: /lore collection view <id>");
        return out;
    }

    /** {@code view}: the required entries, each marked collected or not when a player is known. */
    public static List<String> view(LoreCollection c, Set<UUID> collected, boolean locked, Function<UUID, String> entryName) {
        List<String> out = new ArrayList<>();
        out.add(ChatColor.GREEN + "Collection: " + ChatColor.YELLOW + c.getName());
        out.add(ChatColor.GRAY + "ID: " + ChatColor.WHITE + c.getId() + (c.isLocked() ? ChatColor.DARK_GRAY + " (locked collection)" : ""));
        if (c.getDescription() != null && !c.getDescription().isBlank()) {
            out.add(ChatColor.GRAY + c.getDescription());
        }
        List<UUID> required = c.getRequiredEntryIds();
        if (required.isEmpty()) {
            out.add(ChatColor.GRAY + "Items: " + ChatColor.WHITE + c.getItemCount());
            return out;
        }
        out.add(ChatColor.GRAY + "Required entries (" + required.size() + "):");
        int have = 0;
        for (UUID id : required) {
            if (collected == null) {
                out.add(ChatColor.GRAY + "  \u2022 " + ChatColor.WHITE + entryName.apply(id));
            } else if (collected.contains(id)) {
                have++;
                out.add(ChatColor.GREEN + "  \u2713 " + ChatColor.WHITE + entryName.apply(id));
            } else {
                out.add(ChatColor.RED + "  \u2716 " + ChatColor.GRAY + entryName.apply(id));
            }
        }
        if (collected != null) {
            out.add(locked
                    ? ChatColor.GRAY + "Your progress: " + ChatColor.DARK_GRAY + "locked - unlock it by completing another collection"
                    : ChatColor.GRAY + "Your progress: " + ChatColor.WHITE + have + "/" + required.size());
        }
        return out;
    }

    public static List<String> claim(LoreCollection c, String playerName, CollectionProgressTracker.ClaimResult r,
                                     Function<UUID, String> entryName) {
        List<String> out = new ArrayList<>();
        switch (r.status()) {
            case PAID -> {
                out.add(ChatColor.GREEN + "\u2713 " + playerName + " claimed " + r.paid() + " reward(s) for "
                        + ChatColor.YELLOW + c.getName() + ChatColor.GRAY + " (" + String.join(", ", r.paidLabels()) + ")");
                if (r.failed() > 0) {
                    out.add(ChatColor.YELLOW + "\u26a0 " + r.failed() + " reward(s) could not be paid; claim again later.");
                }
            }
            case ALREADY_CLAIMED -> out.add(ChatColor.YELLOW + "\u26a0 " + playerName + " has already claimed this collection.");
            case NO_REWARDS -> out.add(ChatColor.YELLOW + "\u26a0 " + c.getName() + " is complete, but it has no rewards.");
            case LOCKED -> out.add(ChatColor.RED + "\u2716 " + c.getName() + " is locked for " + playerName + ".");
            case NO_ENTRIES -> out.add(ChatColor.YELLOW + "\u26a0 " + c.getName() + " has no lore entries to collect.");
            case FAILED -> out.add(ChatColor.RED + "\u2716 The rewards could not be paid (" + r.failed()
                    + " failed). Nothing was taken; try again later.");
            case NOT_COMPLETE -> {
                out.add(ChatColor.YELLOW + "\u26a0 " + c.getName() + " is not complete: " + r.missing().size() + " missing:");
                for (UUID id : r.missing()) {
                    out.add(ChatColor.GRAY + "  \u2022 " + ChatColor.WHITE + entryName.apply(id));
                }
            }
        }
        return out;
    }
}
