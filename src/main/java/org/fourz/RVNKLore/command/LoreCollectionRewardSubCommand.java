package org.fourz.RVNKLore.command;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.achievement.Achievement;
import org.fourz.RVNKLore.data.model.CollectionReward;
import org.fourz.RVNKLore.data.repository.CollectionRewardRepository;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.lore.item.collection.CollectionManager;
import org.fourz.RVNKLore.lore.item.collection.LoreCollection;
import org.fourz.RVNKLore.lore.item.collection.reward.CollectionAchievements;
import org.fourz.RVNKLore.lore.item.collection.reward.CollectionRewardHandler;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * {@code /lore collection reward <list|add|remove>} (#2870): staff manage a collection's rewards.
 * Before this, rewards could only be written into the database by hand. Console-capable.
 *
 * <pre>
 * reward list &lt;collection&gt;
 * reward add &lt;collection&gt; &lt;type&gt; &lt;value | {json}&gt;
 * reward remove &lt;collection&gt; &lt;reward_id&gt;
 * </pre>
 * Types and short values: {@code money 250}, {@code item DIAMOND 3}, {@code permission node [days]},
 * {@code command say {player} did it}, {@code lore_item <entry name|uuid>},
 * {@code achievement <id> [Display Name]}, {@code title The Archivist},
 * {@code collection_unlock <collection_id>}. A value starting with {@code {} is used as raw JSON.
 */
public class LoreCollectionRewardSubCommand implements SubCommand {

    static final String PERMISSION = "rvnklore.admin.collection.reward";

    private final RVNKLore plugin;

    public LoreCollectionRewardSubCommand(RVNKLore plugin) {
        this.plugin = plugin;
    }

    /**
     * Turn a short value into the reward's JSON data.
     *
     * @param entryId resolves a lore entry name or uuid to its uuid string, or null
     * @return the JSON, or null when the value cannot be read
     */
    static String toJson(CollectionReward.RewardType type, String value, Function<String, String> entryId) {
        String v = value == null ? "" : value.trim();
        if (v.startsWith("{")) {
            try {
                return JsonParser.parseString(v).getAsJsonObject().toString();
            } catch (Exception e) {
                return null;
            }
        }
        if (v.isEmpty()) return null;
        String[] parts = v.split("\\s+");
        JsonObject d = new JsonObject();
        try {
            switch (type) {
                case CURRENCY -> d.addProperty("amount", Double.parseDouble(parts[0]));
                case ITEM -> {
                    d.addProperty("material", parts[0].toUpperCase(Locale.ROOT));
                    d.addProperty("quantity", parts.length > 1 ? Integer.parseInt(parts[1]) : 1);
                }
                case PERMISSION -> {
                    d.addProperty("permission", parts[0]);
                    if (parts.length > 1) d.addProperty("duration_days", Integer.parseInt(parts[1]));
                }
                case COMMAND -> d.addProperty("command", v.startsWith("/") ? v.substring(1) : v);
                case LORE_ITEM -> {
                    String id = entryId.apply(v);
                    if (id == null) return null;
                    d.addProperty("entryId", id);
                }
                case ACHIEVEMENT -> {
                    d.addProperty("achievementId", parts[0]);
                    if (parts.length > 1) d.addProperty("name", String.join(" ", Arrays.copyOfRange(parts, 1, parts.length)));
                }
                case TITLE -> d.addProperty("title", v);
                case COLLECTION_UNLOCK -> d.addProperty("collectionId", parts[0].toLowerCase(Locale.ROOT));
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return d.toString();
    }

    /** Type names accepted by {@code add}; MONEY is an alias of CURRENCY. */
    static CollectionReward.RewardType parseType(String raw) {
        if (raw == null) return null;
        if ("money".equalsIgnoreCase(raw)) return CollectionReward.RewardType.CURRENCY;
        try {
            return CollectionReward.RewardType.valueOf(raw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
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
        if (args.length < 2) {
            usage(sender);
            return true;
        }
        CollectionManager cmgr = plugin.getLoreManager().getItemManager().getCollectionManager();
        LoreCollection c = cmgr.getCollectionSync(args[1].toLowerCase(Locale.ROOT));
        if (c == null) {
            sender.sendMessage(ChatColor.RED + "\u2716 Collection not found: " + args[1]);
            return true;
        }
        CollectionRewardRepository repo = plugin.getDatabaseManager() == null ? null
                : plugin.getDatabaseManager().getCollectionRewardRepository();
        if (repo == null) {
            sender.sendMessage(ChatColor.RED + "\u2716 Database not available");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "list" -> repo.findByCollection(c.getId()).whenComplete((rewards, err) -> reply(() -> {
                if (err != null) {
                    sender.sendMessage(ChatColor.RED + "\u2716 Could not read rewards: " + err.getMessage());
                    return;
                }
                sender.sendMessage(ChatColor.GOLD + "Rewards for " + c.getName() + " (" + rewards.size() + "):");
                for (CollectionReward r : rewards) {
                    sender.sendMessage(ChatColor.GRAY + "  #" + r.getId() + " " + ChatColor.WHITE + r.getRewardType()
                            + ChatColor.GRAY + " " + r.getRewardData());
                }
                if (c.getRewardEntryId() != null) {
                    sender.sendMessage(ChatColor.GRAY + "  inline LORE_ITEM " + c.getRewardEntryId());
                }
                if (c.getRewardAchievementId() != null) {
                    sender.sendMessage(ChatColor.GRAY + "  inline ACHIEVEMENT " + c.getRewardAchievementId());
                }
            }));
            case "add" -> {
                if (args.length < 4) {
                    usage(sender);
                    return true;
                }
                CollectionReward.RewardType type = parseType(args[2]);
                if (type == null) {
                    sender.sendMessage(ChatColor.RED + "\u2716 Unknown reward type: " + args[2]
                            + ChatColor.GRAY + " (money, item, permission, command, lore_item, achievement, title, collection_unlock)");
                    return true;
                }
                String value = String.join(" ", Arrays.copyOfRange(args, 3, args.length));
                String json = toJson(type, value, this::resolveEntry);
                CollectionRewardHandler handler = cmgr.getRewardHandler(type);
                if (json == null || handler == null || !handler.validateRewardData(json)) {
                    sender.sendMessage(ChatColor.RED + "\u2716 Invalid value for " + type + ": " + value);
                    return true;
                }
                if (type == CollectionReward.RewardType.COLLECTION_UNLOCK) {
                    String target = JsonParser.parseString(json).getAsJsonObject().get("collectionId").getAsString();
                    if (cmgr.getCollectionSync(target) == null) {
                        sender.sendMessage(ChatColor.RED + "\u2716 Collection to unlock not found: " + target);
                        return true;
                    }
                }
                CollectionReward reward = new CollectionReward(c.getId(), type, json);
                repo.addReward(reward).whenComplete((ok, err) -> reply(() -> {
                    if (err != null || !Boolean.TRUE.equals(ok)) {
                        sender.sendMessage(ChatColor.RED + "\u2716 Could not add the reward"
                                + (err != null ? ": " + err.getMessage() : ""));
                        return;
                    }
                    Achievement def = CollectionAchievements.definition(reward);
                    if (def != null && plugin.getAchievementManager() != null
                            && plugin.getAchievementManager().getAchievement(def.getId()).isEmpty()) {
                        plugin.getAchievementManager().registerAchievement(def);
                    }
                    sender.sendMessage(ChatColor.GREEN + "\u2713 Added reward #" + reward.getId() + " to " + c.getName()
                            + ": " + type + " " + json);
                }));
            }
            case "remove" -> {
                if (args.length < 3) {
                    usage(sender);
                    return true;
                }
                int id;
                try {
                    id = Integer.parseInt(args[2].replace("#", ""));
                } catch (NumberFormatException e) {
                    sender.sendMessage(ChatColor.RED + "\u2716 Reward id must be a number: " + args[2]);
                    return true;
                }
                repo.findByCollection(c.getId()).thenCompose(rewards -> {
                    boolean mine = rewards.stream().anyMatch(r -> r.getId() == id);
                    return mine ? repo.removeReward(id) : java.util.concurrent.CompletableFuture.completedFuture(false);
                }).whenComplete((ok, err) -> reply(() -> sender.sendMessage(Boolean.TRUE.equals(ok)
                        ? ChatColor.GREEN + "\u2713 Removed reward #" + id + " from " + c.getName()
                        : ChatColor.RED + "\u2716 No reward #" + id + " on " + c.getName())));
            }
            default -> usage(sender);
        }
        return true;
    }

    private String resolveEntry(String nameOrId) {
        try {
            return java.util.UUID.fromString(nameOrId).toString();
        } catch (IllegalArgumentException ignored) {
            // a name
        }
        LoreEntry e = plugin.getLoreManager().getLoreEntryByNameSync(nameOrId);
        return e == null ? null : e.getUUID().toString();
    }

    private void reply(Runnable r) {
        Bukkit.getScheduler().runTask(plugin, r);
    }

    private void usage(CommandSender sender) {
        sender.sendMessage(ChatColor.RED + "\u25b6 Usage: /lore collection reward <list|add|remove> <collection_id> ...");
        sender.sendMessage(ChatColor.GRAY + "   add <id> <money|item|permission|command|lore_item|achievement|title|collection_unlock> <value|{json}>");
        sender.sendMessage(ChatColor.GRAY + "   remove <id> <reward_id>");
    }

    @Override
    public List<String> getTabCompletions(CommandSender sender, String[] args) {
        List<String> out = new ArrayList<>();
        if (!hasPermission(sender)) return out;
        if (args.length == 1) {
            for (String s : List.of("list", "add", "remove")) if (s.startsWith(args[0].toLowerCase())) out.add(s);
        } else if (args.length == 2) {
            plugin.getLoreManager().getItemManager().getCollectionManager().getAllCollectionsSync().keySet().stream()
                    .filter(id -> id.startsWith(args[1].toLowerCase())).forEach(out::add);
        } else if (args.length == 3 && "add".equalsIgnoreCase(args[0])) {
            for (String s : List.of("money", "item", "permission", "command", "lore_item", "achievement", "title", "collection_unlock")) {
                if (s.startsWith(args[2].toLowerCase())) out.add(s);
            }
        }
        return out;
    }

    @Override
    public String getDescription() {
        return "Manage a collection's rewards";
    }
}
