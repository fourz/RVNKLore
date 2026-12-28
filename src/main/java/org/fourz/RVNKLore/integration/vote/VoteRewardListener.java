package org.fourz.RVNKLore.integration.vote;

import org.fourz.RVNKLore.util.InventoryGive;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.handler.CommonHeadHandler;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.lore.LoreType;
import org.fourz.RVNKLore.lore.item.collection.CollectionManager;
import org.fourz.rvnkcore.RVNKCore;
import org.fourz.rvnkcore.api.event.RvnkVoteEvent;
import org.fourz.rvnkcore.api.service.IVoteService;
import org.fourz.rvnkcore.util.log.LogManager;

import java.io.File;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * RVNKLore vote rewards on RVNKCore's vote service (#2601, epic #2605). Replaces the reflection
 * integration, whose listener named {@code VotingPluginEvent}, a class VotingPlugin 7.1.1 does not
 * have, so the head drop had stopped firing.
 *
 * <ul>
 *   <li>{@code voting.headsEnabled}: a random approved HEAD lore entry per real vote.</li>
 *   <li>{@code voting.milestones}: a lore item at an all-time vote total ({@link VoteMilestones}),
 *       once per player, recorded in the player's data on this server.</li>
 * </ul>
 * Admin/test votes ({@code isRealVote() == false}) get nothing unless {@code voting.rewardTestVotes}.
 * A voter who is offline is owed the head: it is saved to {@code vote-owed.yml} and given on
 * their next join on this server. Milestones are checked again on every join, so an offline
 * voter who crossed a total is paid then (#2605).
 */
public class VoteRewardListener implements Listener {

    private final RVNKLore plugin;
    private final LogManager logger;
    private final Random random = new Random();
    private final NamespacedKey entryKey;
    private final NamespacedKey paidKey;
    private volatile VoteMilestones milestones;
    private final OwedVoteHeads owed = new OwedVoteHeads();
    private final File owedFile;

    public VoteRewardListener(RVNKLore plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "VoteRewards");
        this.entryKey = new NamespacedKey(plugin, "lore_entry_id");
        this.paidKey = new NamespacedKey(plugin, "vote_milestones_paid");
        this.owedFile = new File(plugin.getDataFolder(), "vote-owed.yml");
        loadOwed();
        reload();
    }

    /** Re-reads {@code voting.milestones}; logs and skips bad entries. */
    public void reload() {
        VoteMilestones m = VoteMilestones.fromConfig(plugin.getConfig().getConfigurationSection("voting"));
        for (String err : m.errors()) logger.warning("voting.milestones: " + err);
        this.milestones = m;
    }

    public VoteMilestones getMilestones() { return milestones; }

    @EventHandler
    public void onVote(RvnkVoteEvent e) {
        // VotingPlugin's `av vote` admin command always sends realVote=false (7.1.1 bytecode, #2601).
        // voting.rewardTestVotes lets QA prove the reward path with a forced vote. Default false.
        boolean testVote = !e.isRealVote();
        if (testVote && !plugin.getConfig().getBoolean("voting.rewardTestVotes", false)) return;
        Player player = Bukkit.getPlayer(e.getPlayerUuid());
        if (player == null || !player.isOnline()) {
            // Offline voter: owe the head for their next join. Milestones are checked on join.
            if (e.getPlayerUuid() != null && plugin.getConfig().getBoolean("voting.headsEnabled", true)) {
                owed.add(e.getPlayerUuid(), 1);
                saveOwed();
                logger.info("Vote HEAD owed to offline voter " + e.getPlayerUuid() + " (now " + owed.get(e.getPlayerUuid()) + ")");
            }
            return;
        }
        if (testVote) {
            // WARNING level on purpose: servers often run RVNKLore at WARNING, and QA reads this line.
            logger.warning("Test vote rewarded for " + player.getName() + " (voting.rewardTestVotes=true; set it back to false)");
        }

        if (plugin.getConfig().getBoolean("voting.headsEnabled", true)) {
            giveHead(player);
        }
        VoteMilestones m = milestones;
        if (!m.isEmpty()) {
            IVoteService votes = RVNKCore.getServiceSafe(IVoteService.class);
            if (votes == null) return;
            UUID uuid = player.getUniqueId();
            votes.getStats(uuid).thenAccept(opt -> opt.ifPresent(stats ->
                    Bukkit.getScheduler().runTask(plugin, () -> payMilestones(uuid, stats.allTimeTotal(), m))));
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        UUID uuid = e.getPlayer().getUniqueId();
        // Short delay so the player sees the message after the join spam.
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !player.isOnline()) return;
            int n = owed.take(uuid, OwedVoteHeads.MAX_PER_JOIN);
            if (n > 0) {
                int given = 0;
                while (given < n && giveHead(player)) given++;
                if (given < n) owed.add(uuid, n - given);  // no HEAD entries or an error: keep owing
                saveOwed();
                logger.info("Owed vote heads given to " + player.getName() + ": " + given + " of " + n
                        + (owed.get(uuid) > 0 ? " (" + owed.get(uuid) + " still owed)" : ""));
            }
            VoteMilestones m = milestones;
            if (!m.isEmpty()) {
                IVoteService votes = RVNKCore.getServiceSafe(IVoteService.class);
                if (votes != null) {
                    votes.getStats(uuid).thenAccept(opt -> opt.ifPresent(stats ->
                            Bukkit.getScheduler().runTask(plugin, () -> payMilestones(uuid, stats.allTimeTotal(), m))));
                }
            }
        }, 40L);
    }

    public OwedVoteHeads getOwed() { return owed; }

    private void loadOwed() {
        if (!owedFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(owedFile);
        var sec = y.getConfigurationSection("owed");
        int skipped = owed.loadFrom(sec == null ? null : sec.getValues(false));
        if (skipped > 0) logger.warning("vote-owed.yml: skipped " + skipped + " bad entries");
    }

    private void saveOwed() {
        var snapshot = owed.toMap();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            synchronized (owedFile) {
                YamlConfiguration y = new YamlConfiguration();
                y.createSection("owed", snapshot);
                try {
                    y.save(owedFile);
                } catch (IOException ex) {
                    logger.warning("Could not save vote-owed.yml: " + ex.getMessage());
                }
            }
        });
    }

    /** @return true when a head was given */
    private boolean giveHead(Player player) {
        try {
            List<LoreEntry> heads = plugin.getLoreManager().getAllLoreEntriesSync().stream()
                    .filter(x -> x.isApproved() && x.getType() == LoreType.HEAD)
                    .toList();
            if (heads.isEmpty()) {
                logger.warning("Vote HEAD reward skipped: no approved HEAD lore entries on this server");
                return false;
            }
            LoreEntry chosen = heads.get(random.nextInt(heads.size()));
            ItemStack item = new CommonHeadHandler(plugin).createLoreItem(chosen);
            ItemMeta meta = item.getItemMeta();
            if (meta != null) {
                meta.getPersistentDataContainer().set(entryKey, PersistentDataType.STRING, chosen.getId());
                item.setItemMeta(meta);
            }
            InventoryGive.giveOrDrop(player, item);
            CollectionManager cmgr = plugin.getLoreManager().getItemManager().getCollectionManager();
            try {
                // Async, and updates progress + completion too (#2870); was a sync insert on the main thread.
                cmgr.getProgressTracker().recordInto(player.getUniqueId(), "vote_rewards", UUID.fromString(chosen.getId()));
            } catch (IllegalArgumentException ignored) {
                // Entry id is not a UUID: nothing to record.
            }
            player.sendMessage("\u00a7aVote reward: \u00a7e" + chosen.getName());
            if (plugin.getConfig().getBoolean("voting.rewardTestVotes", false)) {
                logger.warning("Vote HEAD '" + chosen.getName() + "' given to " + player.getName());
            }
            logger.debug("Vote HEAD '" + chosen.getName() + "' given to " + player.getName());
            return true;
        } catch (Exception ex) {
            logger.warning("Vote head reward failed: " + ex.getMessage());
            return false;
        }
    }

    private void payMilestones(UUID uuid, int allTimeTotal, VoteMilestones m) {
        Player player = Bukkit.getPlayer(uuid);
        if (player == null || !player.isOnline()) return;
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        Set<String> paid = readPaid(pdc);
        for (VoteMilestones.Milestone ms : m.due(allTimeTotal, paid)) {
            // Mark paid before the async item lookup, so a second vote at the same total cannot pay twice.
            paid.add(ms.id());
            pdc.set(paidKey, PersistentDataType.STRING, String.join(",", paid));
            giveItem(player, ms);
        }
    }

    private void giveItem(Player player, VoteMilestones.Milestone ms) {
        var items = plugin.getLoreManager().getItemManager();
        var future = isInt(ms.item())
                ? items.createLoreItem(Integer.parseInt(ms.item()))
                : items.createLoreItem(ms.item());
        future.thenAccept(opt -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (opt == null || opt.isEmpty()) {
                logger.warning("Vote milestone " + ms.id() + ": lore item not found: " + ms.item());
                return;
            }
            InventoryGive.giveOrDrop(player, opt.get());
            String text = ms.message() != null ? ms.message().replace("{item}", ms.item())
                    : "\u00a7aVote milestone (" + ms.total() + " votes): \u00a7e" + ms.item();
            player.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', text));
            if (plugin.getConfig().getBoolean("voting.rewardTestVotes", false)) {
                logger.warning("Vote milestone " + ms.id() + " paid to " + player.getName());
            } else {
                logger.info("Vote milestone " + ms.id() + " paid to " + player.getName());
            }
        }));
    }

    static Set<String> parsePaid(String raw) {
        Set<String> out = new HashSet<>();
        if (raw == null || raw.isBlank()) return out;
        for (String s : raw.split(",")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }

    private Set<String> readPaid(PersistentDataContainer pdc) {
        return parsePaid(pdc.get(paidKey, PersistentDataType.STRING));
    }

    private static boolean isInt(String s) {
        try { Integer.parseInt(s.trim()); return true; } catch (NumberFormatException e) { return false; }
    }
}
