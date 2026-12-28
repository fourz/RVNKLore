package org.fourz.RVNKLore.lore.item.collection.reward;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.achievement.AchievementManager;
import org.fourz.RVNKLore.data.model.CollectionReward;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.function.Supplier;

/**
 * Handles ACHIEVEMENT rewards: grants an achievement on collection claim.
 *
 * Reward data format: JSON
 * <pre>
 * {"achievementId": "first_collection"}                       an existing achievement
 * {"achievementId": "relic_hunter", "name": "Relic Hunter",  a custom one, defined by the reward
 *  "description": "...", "points": 25, "icon": "CHEST"}
 * </pre>
 * A custom achievement is registered the first time it is needed and again at every start (#2870).
 */
public class AchievementRewardHandler implements CollectionRewardHandler {

    private final Supplier<AchievementManager> achievements;
    private final LogManager logger;

    public AchievementRewardHandler(Supplier<AchievementManager> achievements, LogManager logger) {
        this.achievements = achievements;
        this.logger = logger;
    }

    @Override
    public boolean executeReward(Player player, CollectionReward reward) {
        try {
            JsonObject data = JsonParser.parseString(reward.getRewardData()).getAsJsonObject();
            String achievementId = data.get("achievementId").getAsString();
            AchievementManager manager = achievements.get();
            if (manager == null) {
                logger.warning("ACHIEVEMENT reward: achievements are disabled");
                return false;
            }
            boolean ok = CollectionAchievements.grant(manager, player, achievementId, reward);
            if (!ok) {
                logger.warning("ACHIEVEMENT reward: '" + achievementId + "' is not a known achievement and the reward defines none");
            }
            return ok;
        } catch (Exception e) {
            logger.error("ACHIEVEMENT reward: unexpected error: " + e.getMessage());
            return false;
        }
    }

    @Override
    public CollectionReward.RewardType getHandledType() {
        return CollectionReward.RewardType.ACHIEVEMENT;
    }

    @Override
    public boolean validateRewardData(String rewardData) {
        try {
            JsonObject data = JsonParser.parseString(rewardData).getAsJsonObject();
            if (!data.has("achievementId")) {
                logger.warning("ACHIEVEMENT reward missing 'achievementId'");
                return false;
            }
            String id = data.get("achievementId").getAsString().trim();
            return !id.isEmpty() && id.length() <= CollectionAchievements.MAX_ID;
        } catch (Exception e) {
            logger.warning("Invalid ACHIEVEMENT reward data: " + e.getMessage());
            return false;
        }
    }
}
