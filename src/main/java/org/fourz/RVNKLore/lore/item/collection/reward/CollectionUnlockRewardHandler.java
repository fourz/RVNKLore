package org.fourz.RVNKLore.lore.item.collection.reward;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.data.model.CollectionReward;
import org.fourz.RVNKLore.lore.item.collection.LoreCollection;
import org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressStore;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.function.Function;

/**
 * Handles COLLECTION_UNLOCK rewards (#2870): completing one collection opens a locked one.
 *
 * <p>A locked collection ({@code collection.is_locked}, set with {@code /lore collection lock})
 * records no progress for a player and cannot be claimed until the player unlocks it. The unlock is
 * a {@code player_collection_state} row with key {@value CollectionProgressStore#KEY_UNLOCKED}.</p>
 *
 * Reward data format: JSON
 * <pre>{"collectionId": "relics_part_two"}</pre>
 *
 * <p>Database only, so it runs on the collection worker thread, not the main thread.</p>
 */
public class CollectionUnlockRewardHandler implements CollectionRewardHandler {

    private final CollectionProgressStore store;
    private final Function<String, LoreCollection> collections;
    private final LogManager logger;

    public CollectionUnlockRewardHandler(CollectionProgressStore store, Function<String, LoreCollection> collections,
                                         LogManager logger) {
        this.store = store;
        this.collections = collections;
        this.logger = logger;
    }

    @Override
    public boolean executeReward(Player player, CollectionReward reward) {
        try {
            String target = JsonParser.parseString(reward.getRewardData()).getAsJsonObject()
                    .get("collectionId").getAsString().trim().toLowerCase();
            if (collections.apply(target) == null) {
                logger.warning("COLLECTION_UNLOCK reward: unknown collection " + target);
                return false;
            }
            store.addState(player.getUniqueId(), target, CollectionProgressStore.KEY_UNLOCKED, System.currentTimeMillis());
            if (player.isOnline()) {
                player.sendMessage("\u00a76\u25c6 \u00a7eNew collection unlocked: \u00a7f" + collections.apply(target).getName());
            }
            return true;
        } catch (Exception e) {
            logger.error("COLLECTION_UNLOCK reward failed: " + e.getMessage());
            return false;
        }
    }

    @Override
    public CollectionReward.RewardType getHandledType() {
        return CollectionReward.RewardType.COLLECTION_UNLOCK;
    }

    @Override
    public boolean validateRewardData(String rewardData) {
        try {
            JsonObject data = JsonParser.parseString(rewardData).getAsJsonObject();
            return data.has("collectionId") && !data.get("collectionId").getAsString().isBlank();
        } catch (Exception e) {
            logger.warning("Invalid COLLECTION_UNLOCK reward data: " + e.getMessage());
            return false;
        }
    }

    @Override
    public boolean runsOnMainThread() {
        return false;
    }
}
