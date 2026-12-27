package org.fourz.RVNKLore.command;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;

import java.util.List;

/** A retired subcommand: says what replaced it (#2722: factions became settlements). */
public final class RetiredSubCommand implements SubCommand {

    private final String old;

    public RetiredSubCommand(String old) {
        this.old = old;
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        sender.sendMessage(ChatColor.YELLOW + old + " is retired: factions are settlements now.");
        sender.sendMessage(ChatColor.GRAY + "Found one with /settlement create <name> in your claim. Staff mark it a faction with "
                + "/settlement admin kind <name> faction, and add claims with /settlement admin radius.");
        return true;
    }

    @Override
    public String getDescription() {
        return "Retired: see /settlement";
    }

    @Override
    public boolean hasPermission(CommandSender sender) {
        return true;
    }

    @Override
    public List<String> getTabCompletions(CommandSender sender, String[] args) {
        return List.of();
    }
}
