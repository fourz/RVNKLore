package org.fourz.RVNKLore.lore.item.collection.reward;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.data.model.CollectionReward;
import org.fourz.RVNKLore.util.VaultEconomy;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.function.Supplier;

/**
 * Handles CURRENCY (alias MONEY) rewards: deposits money (wizbucks) through Vault.
 *
 * Reward data format: JSON
 * {
 *   "amount": 1000.0
 * }
 *
 * <p>The old version returned the Economy <i>class</i> as the provider and called depositPlayer on
 * it, so every money reward failed (#2870). The provider now comes from Bukkit's services manager,
 * the same way wings payments find it.</p>
 */
public class CurrencyHandler implements CollectionRewardHandler {

    private final LogManager logger;
    private final Supplier<Object> economy;

    public CurrencyHandler(LogManager logger) {
        this(logger, VaultEconomy::provider);
    }

    /** @param economy supplies Vault's Economy provider, or null when there is none */
    public CurrencyHandler(LogManager logger, Supplier<Object> economy) {
        this.logger = logger;
        this.economy = economy;
    }

    @Override
    public boolean executeReward(Player player, CollectionReward reward) {
        try {
            JsonObject data = JsonParser.parseString(reward.getRewardData()).getAsJsonObject();
            double amount = data.has("amount") ? data.get("amount").getAsDouble() : 0;
            if (!(amount > 0)) {
                logger.warning("Invalid currency amount: " + amount);
                return false;
            }
            Object eco = economy.get();
            if (eco == null) {
                logger.warning("No Vault economy provider - cannot pay money reward to " + player.getName());
                return false;
            }
            boolean ok = VaultEconomy.deposit(eco, player, amount);
            if (ok) {
                logger.debug("Paid " + amount + " to " + player.getName());
            } else {
                logger.warning("Vault deposit failed for " + player.getName());
            }
            return ok;
        } catch (Exception e) {
            logger.error("Failed to execute currency reward: " + e.getMessage());
            return false;
        }
    }

    @Override
    public CollectionReward.RewardType getHandledType() {
        return CollectionReward.RewardType.CURRENCY;
    }

    @Override
    public boolean validateRewardData(String rewardData) {
        try {
            JsonObject data = JsonParser.parseString(rewardData).getAsJsonObject();
            return data.has("amount") && data.get("amount").getAsDouble() > 0;
        } catch (Exception e) {
            logger.warning("Invalid JSON in currency reward data: " + e.getMessage());
            return false;
        }
    }
}
