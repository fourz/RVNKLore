package org.fourz.RVNKLore.lore.item.collection.reward;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.fourz.RVNKLore.data.model.CollectionReward;
import org.fourz.rvnkcore.util.log.LogManager;

/**
 * Handles PERMISSION type rewards - grants permission nodes to players.
 *
 * Reward data format: JSON
 * {
 *   "permission": "rvnk.vip.claim",
 *   "duration_days": 0  // 0 = permanent
 * }
 *
 * Note: Duration requires LuckPerms. Without it, permissions are temporary (until server restart).
 */
public class PermissionHandler implements CollectionRewardHandler {

    /** Node characters accepted: the node goes into a console command, so nothing else may pass. */
    static final java.util.regex.Pattern NODE = java.util.regex.Pattern.compile("[A-Za-z0-9._*-]{1,200}");

    private final LogManager logger;
    private final PluginManager pluginManager;
    private final java.util.function.Predicate<String> consoleCommand;

    public PermissionHandler(LogManager logger, PluginManager pluginManager) {
        this(logger, pluginManager, cmd -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
    }

    /** @param consoleCommand runs a console command on the main thread; true when it ran */
    public PermissionHandler(LogManager logger, PluginManager pluginManager,
                             java.util.function.Predicate<String> consoleCommand) {
        this.logger = logger;
        this.pluginManager = pluginManager;
        this.consoleCommand = consoleCommand;
    }

    @Override
    public boolean executeReward(Player player, CollectionReward reward) {
        try {
            JsonObject data = JsonParser.parseString(reward.getRewardData()).getAsJsonObject();

            if (!data.has("permission")) {
                logger.warning("Permission reward missing 'permission' field");
                return false;
            }

            String permission = data.get("permission").getAsString().trim();
            int durationDays = data.has("duration_days") ? data.get("duration_days").getAsInt() : 0;
            if (!NODE.matcher(permission).matches()) {
                logger.warning("Permission reward refused: invalid node '" + permission + "'");
                return false;
            }

            if (pluginManager.getPlugin("LuckPerms") != null) {
                return grantViaLuckPerms(player, permission, durationDays);
            }

            // Fallback: Use Bukkit's attachment system (temporary only)
            logger.warning("LuckPerms not found - granting permission temporarily (until restart)");
            player.addAttachment(pluginManager.getPlugin("RVNKLore"), permission, true);
            logger.debug("Granted permission " + permission + " to " + player.getName() + " (temporary)");
            return true;

        } catch (Exception e) {
            logger.error("Failed to execute permission reward: " + e.getMessage());
            return false;
        }
    }

    /**
     * Grant through the LuckPerms console command. The old reflection path called
     * {@code LuckPerms.get()} and {@code NodeFactory}, neither of which exists, so every permission
     * reward failed on a server with LuckPerms (#2870). The command is the stable LuckPerms surface.
     */
    private boolean grantViaLuckPerms(Player player, String permission, int durationDays) {
        String cmd = durationDays > 0
                ? "lp user " + player.getUniqueId() + " permission settemp " + permission + " true " + durationDays + "d"
                : "lp user " + player.getUniqueId() + " permission set " + permission + " true";
        boolean ran = consoleCommand.test(cmd);
        if (ran) {
            logger.debug("Granted permission " + permission + " to " + player.getName()
                    + (durationDays > 0 ? " (" + durationDays + " days)" : " (permanent)"));
        } else {
            logger.warning("LuckPerms command failed: " + cmd);
        }
        return ran;
    }

    @Override
    public CollectionReward.RewardType getHandledType() {
        return CollectionReward.RewardType.PERMISSION;
    }

    @Override
    public boolean validateRewardData(String rewardData) {
        try {
            JsonObject data = JsonParser.parseString(rewardData).getAsJsonObject();
            if (!data.has("permission")) {
                logger.warning("Permission reward missing 'permission' field");
                return false;
            }
            String permission = data.get("permission").getAsString().trim();
            return NODE.matcher(permission).matches();
        } catch (Exception e) {
            logger.warning("Invalid JSON in permission reward data: " + e.getMessage());
            return false;
        }
    }
}
