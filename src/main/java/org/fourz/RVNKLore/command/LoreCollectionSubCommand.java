package org.fourz.RVNKLore.command;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.lore.item.cosmetic.CosmeticsManager;
import org.fourz.RVNKLore.lore.item.cosmetic.HeadCollection;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.lore.item.collection.CollectionManager;
import org.fourz.RVNKLore.lore.item.collection.LoreCollection;
import org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressFormatter;
import org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressListener;
import org.bukkit.NamespacedKey;
import java.util.Set;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Sub-command for managing and viewing head collections.
 * Provides player-facing interface for browsing collections and checking progress.
 */
public class LoreCollectionSubCommand implements SubCommand {
    private final CosmeticsManager cosmeticItem;
    private final RVNKLore plugin;
    private final Map<String, SubCommand> subCommands = new HashMap<>();

    public LoreCollectionSubCommand(RVNKLore plugin) {        
        this.plugin = plugin;
        this.cosmeticItem = plugin.getLoreManager().getItemManager().getCosmeticItem();
        
        // Register sub-commands
        subCommands.put("add", new LoreCollectionAddSubCommand(plugin));
        subCommands.put("list", new LoreCollectionListSubCommand(plugin));
        subCommands.put("additem", new LoreCollectionAddItemSubCommand(plugin));
        subCommands.put("removeitem", new LoreCollectionRemoveItemSubCommand(plugin));
        subCommands.put("delete", new LoreCollectionDeleteSubCommand(plugin));
        // #2870
        subCommands.put("progress", new LoreCollectionProgressSubCommand(plugin));
        subCommands.put("reward", new LoreCollectionRewardSubCommand(plugin));
        subCommands.put("lock", new LoreCollectionLockSubCommand(plugin));
    }

    @Override
    public boolean hasPermission(CommandSender sender) {
        // Only allow players with the base collection permission or admin
        return sender.hasPermission("rvnklore.collection") || sender.hasPermission("rvnklore.admin");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        // Check if the first argument is a registered subcommand
        if (args.length > 0 && subCommands.containsKey(args[0].toLowerCase())) {
            String subCommandName = args[0].toLowerCase();
            SubCommand subCommand = subCommands.get(subCommandName);
            
            if (subCommand.hasPermission(sender)) {
                return subCommand.execute(sender, Arrays.copyOfRange(args, 1, args.length));
            } else {
                sender.sendMessage(ChatColor.RED + "✖ You don't have permission to use this command");
                return true;
            }
        }

        // If not a subcommand, handle direct view/claim/list routing via CollectionManager
        if (!hasPermission(sender)) {
            sender.sendMessage(ChatColor.RED + "✖ You don't have permission to use this command");
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage(ChatColor.RED + "▶ Usage: /lore collection <view|claim|progress|list|add|additem|removeitem|delete|reward|lock> [collection_id]");
            return true;
        }

        CollectionManager cmgr = plugin.getLoreManager().getItemManager().getCollectionManager();
        String sub = args[0].toLowerCase();
        String collectionId;

        switch (sub) {
            case "view":
                if (args.length < 2) {
                    sender.sendMessage(ChatColor.RED + "▶ Usage: /lore collection view <collection_id>");
                    return true;
                }
                // Lowercased like add/additem/removeitem. getCollectionSync is an exact map lookup
                // and ids are stored lowercase, so `view QA_Bad_ID` reported "Collection not found"
                // for an id `add` had just accepted verbatim (#1955).
                collectionId = args[1].toLowerCase();
                LoreCollection itemCollection = cmgr.getCollectionSync(collectionId);
                if (itemCollection == null) {
                    sender.sendMessage(ChatColor.RED + "✖ Collection not found: " + collectionId);
                    sender.sendMessage(ChatColor.GRAY + "   Use /lore collection list to see available IDs");
                    return true;
                }
                if (!(sender instanceof Player) || itemCollection.getRequiredEntryIds().isEmpty()) {
                    CollectionProgressFormatter.view(itemCollection, null, false, this::entryName).forEach(sender::sendMessage);
                    return true;
                }
                // #2870: a player sees which pieces they have; their held items are recorded first.
                Player viewer = (Player) sender;
                cmgr.getProgressTracker().viewOne(viewer.getUniqueId(), itemCollection, heldEntries(viewer))
                        .whenComplete((state, err) -> onMain(() -> {
                            if (err != null || state == null) {
                                sender.sendMessage(ChatColor.RED + "✖ Could not read your progress.");
                                return;
                            }
                            CollectionProgressFormatter.view(itemCollection, state.collected(), state.locked(), this::entryName)
                                    .forEach(sender::sendMessage);
                        }));
                break;

            case "claim":
                Player claimTarget;
                if (sender instanceof Player) {
                    if (args.length < 2) {
                        sender.sendMessage(ChatColor.RED + "▶ Usage: /lore collection claim <collection_id>");
                        return true;
                    }
                    claimTarget = (Player) sender;
                    collectionId = args[1].toLowerCase();
                } else {
                    if (args.length < 3) {
                        sender.sendMessage("Usage: /lore collection claim <player> <collection_id>");
                        return true;
                    }
                    claimTarget = Bukkit.getPlayerExact(args[1]);
                    if (claimTarget == null) {
                        sender.sendMessage("Player not found or not online: " + args[1]);
                        return true;
                    }
                    collectionId = args[2].toLowerCase();
                }
                LoreCollection claimColl = cmgr.getCollectionSync(collectionId);
                if (claimColl == null) {
                    sender.sendMessage(ChatColor.RED + "✖ Collection not found: " + collectionId);
                    return true;
                }

                if (claimColl.getRequiredEntryIds().isEmpty()) {
                    // Item (material) collections and head collections have no lore entries to
                    // track: keep the HEAD cosmetic reward path for them.
                    HeadCollection headColl = cosmeticItem.getCollection(collectionId);
                    if (headColl != null && headColl.getRewards().hasRewards()) {
                        cosmeticItem.awardCollectionRewards(claimTarget, headColl, headColl.getRewards());
                        sender.sendMessage(ChatColor.GREEN + "✓ Claimed rewards for collection: " + ChatColor.YELLOW + claimColl.getName());
                    } else {
                        sender.sendMessage(ChatColor.YELLOW + "⚠ " + claimColl.getName() + " has no lore entries to collect.");
                    }
                    return true;
                }

                // #2870: progress is recorded as lore items are obtained; a claim records what the
                // player holds now, then pays each unpaid reward once. All SQL runs off the main thread.
                final Player claimer = claimTarget;
                cmgr.getProgressTracker().claim(claimer, claimColl, heldEntries(claimer))
                        .whenComplete((result, err) -> onMain(() -> {
                            if (err != null || result == null) {
                                sender.sendMessage(ChatColor.RED + "✖ The claim failed; nothing was paid.");
                                return;
                            }
                            if (result.paid() > 0) {
                                cmgr.fireRewardGranted(claimColl, claimer.getUniqueId());
                            }
                            CollectionProgressFormatter.claim(claimColl, claimer.getName(), result, this::entryName)
                                    .forEach(sender::sendMessage);
                        }));
                break;

            // NOTE: there is no "list" case here. "list" is a registered subcommand (see the
            // constructor), so the dispatch at the top of execute() always routes it to
            // LoreCollectionListSubCommand and any case here would be unreachable. One did exist
            // and had the *correct* entry-aware count while the reachable implementation did not,
            // which is part of how #1935 stayed hidden. Keep the count logic in
            // DisplayFactory.formatCollectionCount() so there is only one of it.

            default:
                sender.sendMessage(ChatColor.RED + "✖ Unknown subcommand: " + sub);
                sender.sendMessage(ChatColor.GRAY + "   Use /lore collection <view|claim|progress|list|add|additem|removeitem|delete|reward|lock>");
                break;
        }
        return true;
    }

    @Override
    public List<String> getTabCompletions(CommandSender sender, String[] args) {
        List<String> completions = new ArrayList<>();
        
        if (args.length == 1) {
            // Add original commands
            completions.add("view");
            completions.add("claim");
            // Add registered subcommands
            for (String cmd : subCommands.keySet()) {
                if (subCommands.get(cmd).hasPermission(sender)) {
                    completions.add(cmd);
                }
            }
            return completions;
        } else if (args.length > 1) {
            // If first arg is a registered subcommand, delegate completion
            String subCommandName = args[0].toLowerCase();
            if (subCommands.containsKey(subCommandName)) {
                SubCommand subCommand = subCommands.get(subCommandName);
                if (subCommand.hasPermission(sender)) {
                    return subCommand.getTabCompletions(sender, Arrays.copyOfRange(args, 1, args.length));
                }
                return completions;
            }
            
            // ...existing code...
        }
        return completions;
    }

    private Set<UUID> heldEntries(Player player) {
        return CollectionProgressListener.entryIds(player.getInventory().getContents(),
                new NamespacedKey(plugin, "lore_entry_id"));
    }

    private String entryName(UUID entryId) {
        LoreEntry entry = plugin.getLoreManager().getLoreEntrySync(entryId);
        return entry != null ? entry.getName() : entryId.toString().substring(0, 8) + "...";
    }

    private void onMain(Runnable task) {
        Bukkit.getScheduler().runTask(plugin, task);
    }

    @Override
    public String getDescription() {
        return "Manage and view lore collections";
    }

    public String getUsage() {
        return "/lore collection <view|claim|progress|list|add|additem|removeitem|delete|reward|lock> [args...]";
    }

    /** Worked examples served by {@code /lore help collection} (#1981). */
    @Override
    public java.util.List<String> getExamples() {
        return java.util.List.of(
                "/lore collection list",
                "/lore collection list seasonal",
                "/lore collection view relics_of_alphac",
                "/lore collection claim relics_of_alphac",
                "/lore collection claim Shad0melt relics_of_alphac",
                "/lore collection progress",
                "/lore collection progress Shad0melt",
                "/lore collection reward add relics_of_alphac money 250",
                "/lore collection reward add relics_of_alphac title Relic Keeper",
                "/lore collection reward list relics_of_alphac",
                "/lore collection lock relics_part_two on",
                "/lore collection add relics_of_alphac seasonal Relics of Alpha Centauri",
                "/lore collection additem relics_of_alphac Excalibur 1",
                "/lore collection removeitem relics_of_alphac Excalibur 1",
                "/lore collection delete relics_of_alphac confirm");
    }
}
