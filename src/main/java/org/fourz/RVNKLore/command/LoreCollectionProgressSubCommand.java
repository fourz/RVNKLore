package org.fourz.RVNKLore.command;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressFormatter;
import org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressListener;
import org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressTracker;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * {@code /lore collection progress [player]} (#2870): a player's progress in every collection.
 *
 * <p>The player guide has listed this command for a long time; it did not exist. A player sees
 * their own progress. The console, or staff with {@code rvnklore.collection.progress.others}, name
 * a player: an online name, or a UUID for an offline player. An online player's inventory is
 * scanned first, so a lore item they hold counts at once.</p>
 */
public class LoreCollectionProgressSubCommand implements SubCommand {

    static final String OTHERS_PERMISSION = "rvnklore.collection.progress.others";

    private final Supplier<CollectionProgressTracker> tracker;
    private final Function<String, Player> onlinePlayer;
    private final Function<Player, Set<UUID>> heldEntries;
    private final Consumer<Runnable> mainThread;

    public LoreCollectionProgressSubCommand(RVNKLore plugin) {
        this(() -> plugin.getLoreManager().getItemManager().getCollectionManager().getProgressTracker(),
                Bukkit::getPlayerExact,
                p -> CollectionProgressListener.entryIds(p.getInventory().getContents(), new NamespacedKey(plugin, "lore_entry_id")),
                task -> Bukkit.getScheduler().runTask(plugin, task));
    }

    LoreCollectionProgressSubCommand(Supplier<CollectionProgressTracker> tracker, Function<String, Player> onlinePlayer,
                                     Function<Player, Set<UUID>> heldEntries, Consumer<Runnable> mainThread) {
        this.tracker = tracker;
        this.onlinePlayer = onlinePlayer;
        this.heldEntries = heldEntries;
        this.mainThread = mainThread;
    }

    @Override
    public boolean hasPermission(CommandSender sender) {
        return sender.hasPermission("rvnklore.collection") || sender.hasPermission("rvnklore.admin");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        UUID targetId;
        String targetName;
        Set<UUID> held = Set.of();
        if (args.length == 0) {
            if (!(sender instanceof Player self)) {
                sender.sendMessage("Usage: /lore collection progress <player|uuid>");
                return true;
            }
            targetId = self.getUniqueId();
            targetName = self.getName();
            held = heldEntries.apply(self);
        } else {
            if (sender instanceof Player self && !args[0].equalsIgnoreCase(self.getName())
                    && !sender.hasPermission(OTHERS_PERMISSION) && !sender.hasPermission("rvnklore.admin")) {
                sender.sendMessage(ChatColor.RED + "\u2716 You can only view your own collection progress.");
                return true;
            }
            Player online = onlinePlayer.apply(args[0]);
            if (online != null) {
                targetId = online.getUniqueId();
                targetName = online.getName();
                held = heldEntries.apply(online);
            } else {
                try {
                    targetId = UUID.fromString(args[0]);
                    targetName = args[0];
                } catch (IllegalArgumentException e) {
                    sender.sendMessage(ChatColor.RED + "\u2716 Player not online: " + args[0]
                            + ChatColor.GRAY + " (use their UUID for an offline player)");
                    return true;
                }
            }
        }
        final String name = targetName;
        tracker.get().view(targetId, held).whenComplete((views, err) -> mainThread.accept(() -> {
            if (err != null) {
                sender.sendMessage(ChatColor.RED + "\u2716 Could not read collection progress: " + err.getMessage());
                return;
            }
            CollectionProgressFormatter.progress(name, views).forEach(sender::sendMessage);
        }));
        return true;
    }

    @Override
    public List<String> getTabCompletions(CommandSender sender, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1 && (!(sender instanceof Player) || sender.hasPermission(OTHERS_PERMISSION)
                || sender.hasPermission("rvnklore.admin"))) {
            String partial = args[0].toLowerCase();
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase().startsWith(partial)) out.add(p.getName());
            }
        }
        return out;
    }

    @Override
    public String getDescription() {
        return "Show collection progress (yours, or a named player's)";
    }
}
