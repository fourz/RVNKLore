package org.fourz.RVNKLore.command;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.api.LoreItemCatalog;
import org.fourz.RVNKLore.data.dto.ItemPropertiesDTO;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * {@code /lore item publish <id|name> [off]} (#2734): marks a lore item public for the Lore Atlas
 * (#2733), or takes it off. The WebUI admin page does the same through
 * {@code PUT /lore/items/{id}/publish}.
 */
public class LoreItemPublishSubCommand implements SubCommand {

    public static final String PERM = "rvnklore.item.publish";

    private final RVNKLore plugin;

    public LoreItemPublishSubCommand(RVNKLore plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (args.length < 1) {
            sender.sendMessage(ChatColor.RED + "▶ Usage: /lore item publish <id|name> [off]");
            return true;
        }
        boolean off = args.length > 1 && args[args.length - 1].equalsIgnoreCase("off");
        String key = String.join(" ", off ? java.util.Arrays.copyOf(args, args.length - 1) : args).trim();
        String by = sender instanceof Player p ? p.getUniqueId().toString() : "console";
        CompletableFuture<Optional<Integer>> idLookup;
        if (key.matches("\\d+")) {
            idLookup = CompletableFuture.completedFuture(Optional.of(Integer.parseInt(key)));
        } else {
            idLookup = plugin.getLoreManager().getItemManager().getItemPropertiesByName(key)
                    .thenApply(o -> o.map(props -> ItemPropertiesDTO.from(props).id()));
        }
        idLookup.thenAcceptAsync(id -> {
            String msg;
            if (id.isEmpty()) {
                msg = ChatColor.RED + "✖ No lore item found: " + key;
            } else {
                try {
                    Map<String, Object> m = LoreItemCatalog.forPlugin(plugin).publish(id.get(), !off, by, Instant.now());
                    msg = m == null ? ChatColor.RED + "✖ No lore item with id " + id.get()
                            : ChatColor.GREEN + "✔ Item " + id.get() + (off ? " is no longer public." : " is now public in the Lore Atlas.");
                } catch (Exception e) {
                    msg = ChatColor.RED + "✖ Could not change the publish flag: " + e.getMessage();
                }
            }
            String fmsg = msg;
            Bukkit.getScheduler().runTask(plugin, () -> sender.sendMessage(fmsg));
        });
        return true;
    }

    @Override
    public String getDescription() {
        return "Publish a lore item in the Lore Atlas, or take it off (off)";
    }

    @Override
    public String getUsage() {
        return "/lore item publish <id|name> [off]";
    }

    @Override
    public boolean hasPermission(CommandSender sender) {
        return sender.hasPermission(PERM);
    }

    @Override
    public List<String> getTabCompletions(CommandSender sender, String[] args) {
        return args.length == 2 ? List.of("off") : List.of();
    }
}
