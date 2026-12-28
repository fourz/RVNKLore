package org.fourz.RVNKLore.lore.item.collection.reward;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.achievement.Achievement;
import org.fourz.RVNKLore.achievement.AchievementManager;
import org.fourz.RVNKLore.achievement.AchievementType;
import org.fourz.RVNKLore.data.model.CollectionReward;

import java.util.Locale;

/**
 * Achievements defined by collection rewards (#2870): a custom ACHIEVEMENT reward and a TITLE
 * reward both become a CUSTOM achievement, so they show as badges with the built-in ones.
 *
 * <p>Achievements are registered in memory only, so these are registered again from the reward
 * rows at every start ({@code CollectionManager.registerRewardAchievements}); the per-player
 * progress row in {@code player_achievement} is what persists.</p>
 */
public final class CollectionAchievements {

    /** player_achievement.achievement_id is VARCHAR(50). */
    static final int MAX_ID = 50;

    private CollectionAchievements() {
    }

    /** "The Archivist" becomes "title_the_archivist". */
    public static String titleId(String title) {
        String slug = title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        String id = "title_" + (slug.isEmpty() ? "untitled" : slug);
        return id.length() > MAX_ID ? id.substring(0, MAX_ID) : id;
    }

    /**
     * The achievement a reward defines, or null when the reward names an existing achievement
     * only (no "name") or is not an ACHIEVEMENT/TITLE reward.
     */
    public static Achievement definition(CollectionReward reward) {
        try {
            JsonObject d = JsonParser.parseString(reward.getRewardData()).getAsJsonObject();
            if (reward.getRewardType() == CollectionReward.RewardType.TITLE) {
                if (!d.has("title")) return null;
                String title = d.get("title").getAsString().trim();
                if (title.isEmpty()) return null;
                String id = d.has("achievementId") ? d.get("achievementId").getAsString() : titleId(title);
                return new Achievement.Builder(id, title, AchievementType.CUSTOM)
                        .description(d.has("description") ? d.get("description").getAsString()
                                : "Title earned by completing the " + reward.getCollectionId() + " collection")
                        .points(d.has("points") ? d.get("points").getAsInt() : 0)
                        .icon("NAME_TAG")
                        .criterion("title", title)
                        .criterion("source_collection", reward.getCollectionId())
                        .build();
            }
            if (reward.getRewardType() == CollectionReward.RewardType.ACHIEVEMENT) {
                if (!d.has("achievementId") || !d.has("name")) return null;
                String id = d.get("achievementId").getAsString().trim();
                if (id.isEmpty() || id.length() > MAX_ID) return null;
                return new Achievement.Builder(id, d.get("name").getAsString(), AchievementType.CUSTOM)
                        .description(d.has("description") ? d.get("description").getAsString()
                                : "Complete the " + reward.getCollectionId() + " collection")
                        .points(d.has("points") ? d.get("points").getAsInt() : 10)
                        .icon(d.has("icon") ? d.get("icon").getAsString() : "CHEST")
                        .criterion("source_collection", reward.getCollectionId())
                        .build();
            }
        } catch (Exception ignored) {
            // bad JSON: no definition
        }
        return null;
    }

    /**
     * Grant an achievement as a reward: registers the reward's own definition when the id is not
     * known yet, then grants it. A player who already has it counts as paid, so a retried claim
     * does not fail forever on an achievement earned elsewhere.
     *
     * @return true when the player has the achievement afterwards
     */
    public static boolean grant(AchievementManager manager, Player player, String achievementId, CollectionReward reward) {
        if (manager == null || achievementId == null) return false;
        if (manager.getAchievement(achievementId).isEmpty()) {
            Achievement def = definition(reward);
            if (def == null || !def.getId().equals(achievementId)) return false;
            manager.registerAchievement(def);
        }
        if (manager.getProgress(player.getUniqueId(), achievementId).isCompleted()) {
            return true;
        }
        return manager.grantAchievement(player, achievementId);
    }
}
