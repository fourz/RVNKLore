package org.fourz.RVNKLore.lore.item.collection.reward;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.achievement.AchievementManager;
import org.fourz.RVNKLore.data.model.CollectionReward;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.function.BiPredicate;
import java.util.function.Supplier;

/**
 * Handles TITLE rewards (#2870).
 *
 * <p>RVNKLore has no title or prefix system, and neither RVNKCore nor the network's chat setup
 * gives it one to call: the only "titles" so far are the permission nodes
 * {@code rvnklore.title.loremaster} and {@code rvnklore.title.loresage} granted by achievements.
 * So a title is stored as a badge: a CUSTOM achievement named after the title
 * ({@code title_<slug>}), shown with the other achievements. An optional permission node is granted
 * with it, for a chat plugin or LuckPerms meta to turn into a visible prefix later.</p>
 *
 * Reward data format: JSON
 * <pre>
 * {"title": "The Archivist"}
 * {"title": "The Archivist", "permission": "rvnklore.title.archivist", "points": 10}
 * </pre>
 */
public class TitleRewardHandler implements CollectionRewardHandler {

    private final Supplier<AchievementManager> achievements;
    private final BiPredicate<Player, String> grantPermission;
    private final LogManager logger;

    /**
     * @param grantPermission grants a permission node to the player; true on success
     */
    public TitleRewardHandler(Supplier<AchievementManager> achievements,
                              BiPredicate<Player, String> grantPermission, LogManager logger) {
        this.achievements = achievements;
        this.grantPermission = grantPermission;
        this.logger = logger;
    }

    @Override
    public boolean executeReward(Player player, CollectionReward reward) {
        try {
            JsonObject data = JsonParser.parseString(reward.getRewardData()).getAsJsonObject();
            String title = data.get("title").getAsString().trim();
            String id = data.has("achievementId") ? data.get("achievementId").getAsString() : CollectionAchievements.titleId(title);
            AchievementManager manager = achievements.get();
            if (manager == null) {
                logger.warning("TITLE reward: achievements are disabled, so titles cannot be stored");
                return false;
            }
            if (!CollectionAchievements.grant(manager, player, id, reward)) {
                return false;
            }
            if (data.has("permission") && !data.get("permission").getAsString().isBlank()) {
                return grantPermission.test(player, data.get("permission").getAsString().trim());
            }
            return true;
        } catch (Exception e) {
            logger.error("TITLE reward: unexpected error: " + e.getMessage());
            return false;
        }
    }

    @Override
    public CollectionReward.RewardType getHandledType() {
        return CollectionReward.RewardType.TITLE;
    }

    @Override
    public boolean validateRewardData(String rewardData) {
        try {
            JsonObject data = JsonParser.parseString(rewardData).getAsJsonObject();
            if (!data.has("title") || data.get("title").getAsString().isBlank()) {
                logger.warning("TITLE reward missing 'title'");
                return false;
            }
            if (data.has("permission") && !data.get("permission").getAsString().isBlank()
                    && !PermissionHandler.NODE.matcher(data.get("permission").getAsString().trim()).matches()) {
                logger.warning("TITLE reward has an invalid permission node");
                return false;
            }
            return true;
        } catch (Exception e) {
            logger.warning("Invalid TITLE reward data: " + e.getMessage());
            return false;
        }
    }
}
