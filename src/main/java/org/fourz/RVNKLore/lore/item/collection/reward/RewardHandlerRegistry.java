package org.fourz.RVNKLore.lore.item.collection.reward;

import org.bukkit.plugin.PluginManager;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.data.model.CollectionReward;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.HashMap;
import java.util.Map;

/**
 * Registry for managing all collection reward handlers.
 * Handles initialization and lookup of reward handlers by type.
 */
public class RewardHandlerRegistry {

    private final Map<CollectionReward.RewardType, CollectionRewardHandler> handlers = new HashMap<>();
    private final LogManager logger;

    public RewardHandlerRegistry(RVNKLore plugin) {
        this.logger = LogManager.getInstance(plugin, "RewardHandlerRegistry");
        initializeHandlers(plugin);
    }

    /**
     * Initialize all reward handlers.
     */
    private void initializeHandlers(RVNKLore plugin) {
        PluginManager pluginManager = plugin.getServer().getPluginManager();

        // Register item handler
        handlers.put(CollectionReward.RewardType.ITEM, new ItemRewardHandler(logger));
        logger.debug("Registered ItemRewardHandler");

        // Register permission handler
        PermissionHandler permissionHandler = new PermissionHandler(logger, pluginManager);
        handlers.put(CollectionReward.RewardType.PERMISSION, permissionHandler);
        logger.debug("Registered PermissionHandler");

        // Register command handler
        handlers.put(CollectionReward.RewardType.COMMAND, new CommandHandler(logger));
        logger.debug("Registered CommandHandler");

        // Register currency (money) handler: Vault, looked up at payout time
        handlers.put(CollectionReward.RewardType.CURRENCY, new CurrencyHandler(logger));
        logger.debug("Registered CurrencyHandler");

        // Register lore item handler
        handlers.put(CollectionReward.RewardType.LORE_ITEM, new LoreItemRewardHandler(plugin, logger));
        logger.debug("Registered LoreItemRewardHandler");

        // Register achievement handler (existing or custom achievements, #2870)
        handlers.put(CollectionReward.RewardType.ACHIEVEMENT, new AchievementRewardHandler(plugin::getAchievementManager, logger));
        logger.debug("Registered AchievementRewardHandler");

        // Register title handler: a title is kept as a badge, plus an optional permission (#2870)
        handlers.put(CollectionReward.RewardType.TITLE, new TitleRewardHandler(plugin::getAchievementManager,
                (player, node) -> {
                    com.google.gson.JsonObject d = new com.google.gson.JsonObject();
                    d.addProperty("permission", node);
                    return permissionHandler.executeReward(player,
                            new CollectionReward(0, "", CollectionReward.RewardType.PERMISSION, d.toString()));
                }, logger));
        logger.debug("Registered TitleRewardHandler");

        logger.debug("Reward handler registry initialized with " + handlers.size() + " handlers");
    }

    /**
     * Register or replace a handler. COLLECTION_UNLOCK is registered by CollectionManager, which
     * owns the progress store it writes to (#2870).
     */
    public void register(CollectionRewardHandler handler) {
        handlers.put(handler.getHandledType(), handler);
    }

    /**
     * Get a handler for a specific reward type.
     *
     * @param type The reward type
     * @return The handler for this type, or null if not found
     */
    public CollectionRewardHandler getHandler(CollectionReward.RewardType type) {
        return handlers.get(type);
    }

    /**
     * Check if a handler exists for the given reward type.
     *
     * @param type The reward type
     * @return true if a handler exists, false otherwise
     */
    public boolean hasHandler(CollectionReward.RewardType type) {
        return handlers.containsKey(type);
    }

    /**
     * Get the number of registered handlers.
     *
     * @return Number of handlers
     */
    public int getHandlerCount() {
        return handlers.size();
    }
}
