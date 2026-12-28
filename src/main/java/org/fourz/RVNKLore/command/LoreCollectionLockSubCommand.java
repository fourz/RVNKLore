package org.fourz.RVNKLore.command;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.lore.item.collection.CollectionManager;
import org.fourz.RVNKLore.lore.item.collection.LoreCollection;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * {@code /lore collection lock <collection_id> <on|off>} (#2870): a locked collection records no
 * progress for a player until a COLLECTION_UNLOCK reward unlocks it for them. Console-capable.
 */
public class LoreCollectionLockSubCommand implements SubCommand {

    static final String PERMISSION = "rvnklore.admin.collection.lock";

    private final RVNKLore plugin;

    public LoreCollectionLockSubCommand(RVNKLore plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(CommandSender sender) {
        return sender.hasPermission(PERMISSION) || sender.hasPermission("rvnklore.admin");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!hasPermission(sender)) {
            sender.sendMessage(ChatColor.RED + "\u2716 You don't have permission to use this command");
            return true;
        }
        if (args.length < 2 || !(args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("off"))) {
            sender.sendMessage(ChatColor.RED + "\u25b6 Usage: /lore collection lock <collection_id> <on|off>");
            return true;
        }
        CollectionManager cmgr = plugin.getLoreManager().getItemManager().getCollectionManager();
        LoreCollection c = cmgr.getCollectionSync(args[0].toLowerCase(Locale.ROOT));
        if (c == null) {
            sender.sendMessage(ChatColor.RED + "\u2716 Collection not found: " + args[0]);
            return true;
        }
        boolean lock = args[1].equalsIgnoreCase("on");
        cmgr.setLocked(c.getId(), lock).whenComplete((ok, err) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (err != null || !Boolean.TRUE.equals(ok)) {
                sender.sendMessage(ChatColor.RED + "\u2716 Could not save the lock for " + c.getId());
                return;
            }
            sender.sendMessage(ChatColor.GREEN + "\u2713 " + c.getName() + " is now "
                    + (lock ? "locked: players need a collection_unlock reward to collect it" : "open to every player"));
        }));
        return true;
    }

    @Override
    public List<String> getTabCompletions(CommandSender sender, String[] args) {
        List<String> out = new ArrayList<>();
        if (!hasPermission(sender)) return out;
        if (args.length == 1) {
            plugin.getLoreManager().getItemManager().getCollectionManager().getAllCollectionsSync().keySet().stream()
                    .filter(id -> id.startsWith(args[0].toLowerCase())).forEach(out::add);
        } else if (args.length == 2) {
            for (String s : List.of("on", "off")) if (s.startsWith(args[1].toLowerCase())) out.add(s);
        }
        return out;
    }

    @Override
    public String getDescription() {
        return "Lock or open a collection";
    }
}
