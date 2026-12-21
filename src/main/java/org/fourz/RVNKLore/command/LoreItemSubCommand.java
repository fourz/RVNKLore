package org.fourz.RVNKLore.command;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.command.SubCommand;

import org.fourz.rvnkcore.util.log.LogManager;
import org.fourz.RVNKLore.command.output.DisplayFactory;

import java.util.*;

/**
 * Parent subcommand for item-related operations.
 * Handles routing to child commands: give, info
 */
public class LoreItemSubCommand implements SubCommand {
    private final RVNKLore plugin;
    private final LogManager logger;
    private final Map<String, SubCommand> subCommands;
    
    public LoreItemSubCommand(RVNKLore plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "LoreItemSubCommand");
        this.subCommands = new HashMap<>();
        
        subCommands.put("give", new LoreItemGiveSubCommand(plugin, plugin.getLoreManager().getItemManager()));
        subCommands.put("spawn", new LoreItemSpawnSubCommand(plugin, plugin.getLoreManager().getItemManager()));
        subCommands.put("info", new LoreItemInfoSubCommand(plugin, plugin.getLoreManager().getItemManager()));
        subCommands.put("list", new LoreItemListSubCommand(plugin));
        subCommands.put("tag", new LoreItemTagSubCommand(plugin));
        subCommands.put("text", new LoreItemTextSubCommand(plugin, plugin.getLoreManager().getItemManager()));
        subCommands.put("texture", new LoreItemTextureSubCommand(plugin, plugin.getLoreManager().getItemManager()));
        subCommands.put("presets", new LoreItemPresetsSubCommand(plugin, plugin.getLoreManager().getItemManager()));
        subCommands.put("pool", new LoreItemPoolSubCommand(plugin, plugin.getLoreManager().getItemManager()));
        subCommands.put("preset", new LoreItemPresetSubCommand(plugin, plugin.getLoreManager().getItemManager()));
        subCommands.put("publish", new LoreItemPublishSubCommand(plugin));
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (args.length == 0) {
            showUsage(sender);
            return true;
        }

        String subCommandName = args[0].toLowerCase();

        // Remove special handling for /lore item list

        // Special handling for /lore item info list
        if ("info".equals(subCommandName) && args.length > 1 && "list".equalsIgnoreCase(args[1])) {
            // Delegate to LoreItemInfoSubCommand for /lore item info list
            return new LoreItemInfoSubCommand(plugin, plugin.getLoreManager().getItemManager())
                .execute(sender, Arrays.copyOfRange(args, 1, args.length));
        }

        SubCommand subCommand = subCommands.get(subCommandName);
        if (subCommand != null) {
            if (!subCommand.hasPermission(sender)) {
                sender.sendMessage(ChatColor.RED + "✖ You don't have permission to use this command.");
                return true;
            }
            String[] subArgs = Arrays.copyOfRange(args, 1, args.length);
            try {
                return subCommand.execute(sender, subArgs);
            } catch (Exception e) {
                String errorId = java.util.UUID.randomUUID().toString();
                logger.error("Error ID: " + errorId + " - Error executing item command: " + subCommandName, e);
                sender.sendMessage(ChatColor.RED + "✖ An error occurred (ID: " + errorId + "). Please report this to an administrator.");
                return false;
            }
        }

        // Special handling for /lore item info <short uuid>|<full uuid>
        if ("info".equals(subCommandName) && args.length == 2) {
            // Extracted logic: delegate to LoreItemInfoSubCommand for info lookup
            return new LoreItemInfoSubCommand(plugin, plugin.getLoreManager().getItemManager())
                .execute(sender, Arrays.copyOfRange(args, 1, args.length));
        }

        sender.sendMessage(ChatColor.RED + "✖ Unknown item command: " + subCommandName);
        showUsage(sender);
        return true;
    }

    private void showUsage(CommandSender sender) {
        List<String> commands = new ArrayList<>();
        for (Map.Entry<String, SubCommand> entry : subCommands.entrySet()) {
            if (entry.getValue().hasPermission(sender)) {
                commands.add(ChatColor.YELLOW + entry.getKey() + ChatColor.GRAY + " - " + entry.getValue().getDescription());
            }
        }

        DisplayFactory.displayPaginatedList(
            sender,
            "Lore Item Commands",
            commands,
            1,
            10,
            cmd -> ChatColor.GRAY + "• " + cmd
        );
    }

    @Override
    public List<String> getTabCompletions(CommandSender sender, String[] args) {
        if (args.length == 1) {
            List<String> completions = new ArrayList<>();
            
            // Add "list" as a subcommand option
            completions.add("list");
            
            // Add other registered subcommands
            for (String cmd : subCommands.keySet()) {
                if (subCommands.get(cmd).hasPermission(sender)) {
                    completions.add(cmd);
                }
            }
            return completions;
        } else if (args.length == 2) {
            // Handle tab completions for the second argument
            String subCommandName = args[0].toLowerCase();
            
            if ("list".equals(subCommandName)) {
                // Suggest page numbers for list command
                return List.of("1", "2", "3");
            } else if ("info".equals(subCommandName)) {
                // Tab completion for /lore item info <short uuid>
                List<String> completions = new ArrayList<>();
                for (org.fourz.RVNKLore.lore.LoreEntry entry : plugin.getLoreManager().getAllLoreEntriesSync()) {
                    String shortId = entry.getId().toString().substring(0, 8);
                    completions.add(shortId);
                }
                return completions;
            } else if (subCommands.containsKey(subCommandName)) {
                // Delegate to the appropriate subcommand
                SubCommand subCommand = subCommands.get(subCommandName);
                if (subCommand.hasPermission(sender)) {
                    return subCommand.getTabCompletions(sender, Arrays.copyOfRange(args, 1, args.length));
                }
            }
        } else if (args.length > 2) {
            String subCommandName = args[0].toLowerCase();
            if (!subCommandName.equals("list") && !subCommandName.equals("info")) {
                SubCommand subCommand = subCommands.get(subCommandName);
                if (subCommand != null && subCommand.hasPermission(sender)) {
                    String[] subArgs = Arrays.copyOfRange(args, 1, args.length);
                    return subCommand.getTabCompletions(sender, subArgs);
                }
            }
        }
        return new ArrayList<>();
    }

    @Override
    public boolean hasPermission(CommandSender sender) {
        // Allow access if user has permission for any child command
        return subCommands.values().stream().anyMatch(cmd -> cmd.hasPermission(sender));
    }

    @Override
    public String getDescription() {
        return "Manage lore items (give, spawn, info, list, tag)";
    }

    /** Grammar and worked examples served by {@code /lore help <verb>} (#1981). */
    @Override
    public String getUsage() {
        return "/lore item <give|spawn|info|list|tag|text|texture|pool|preset|presets>";
    }

    @Override
    public java.util.List<String> getExamples() {
        return java.util.List.of(
                "/lore item give Excalibur Shad0melt",
                "/lore item spawn Excalibur Shad0melt",
                "/lore item info a1b2c3d4",
                "  accepts a short or full UUID, or the item name",
                "/lore item texture Excalibur clear",
                "/lore item pool add rare_pool Excalibur epic 5",
                "/lore item pool preview rare_pool epic",
                "/lore item preset bind tfah_ch1_journey Excalibur",
                "/lore item presets tfah_ch1_journey",
                "Mint books with scripts/minecraft/book.item.py, never by hand - hand-rolled",
                "SNBT has broken heading colour and page fit before.");
    }
}
