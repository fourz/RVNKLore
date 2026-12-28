package org.fourz.RVNKLore.data.model;

/**
 * Represents a reward definition for completing a collection.
 * Stored in the collection_reward table.
 */
public class CollectionReward {

    private int id;
    private String collectionId;
    private RewardType rewardType;
    private String rewardData;

    public CollectionReward(int id, String collectionId, RewardType rewardType, String rewardData) {
        this.id = id;
        this.collectionId = collectionId;
        this.rewardType = rewardType;
        this.rewardData = rewardData;
    }

    public CollectionReward(String collectionId, RewardType rewardType, String rewardData) {
        this(-1, collectionId, rewardType, rewardData);
    }

    public int getId() { return id; }
    public void setId(int id) { this.id = id; }

    public String getCollectionId() { return collectionId; }

    public RewardType getRewardType() { return rewardType; }

    public String getRewardData() { return rewardData; }

    /**
     * Reward types for collection completion.
     */
    public enum RewardType {
        ITEM,           // Give items to player inventory
        PERMISSION,     // Grant a permission node (LuckPerms)
        COMMAND,        // Execute console command with {player} and {uuid} placeholders
        CURRENCY,       // Money (Vault economy, wizbucks); data: {"amount":100}. Alias: MONEY
        LORE_ITEM,      // Materialize lore entry as in-game item; data: {"entryId":"<uuid>"}
        ACHIEVEMENT,    // Grant an achievement; data: {"achievementId":"<id>"} plus, for a custom one,
                        //   "name", optional "description" and "points" (#2870)
        TITLE,          // A title, kept as a badge (achievement); data: {"title":"The Archivist"},
                        //   optional "permission" node to grant with it (#2870)
        COLLECTION_UNLOCK; // Unlock a locked collection for the player; data: {"collectionId":"<id>"} (#2870)

        public static RewardType fromString(String value) {
            try {
                if ("MONEY".equalsIgnoreCase(value)) return CURRENCY;
                return valueOf(value.toUpperCase());
            } catch (IllegalArgumentException e) {
                return ITEM;
            }
        }
    }

    @Override
    public String toString() {
        return "CollectionReward{id=" + id + ", collectionId='" + collectionId +
                "', type=" + rewardType + ", data='" + rewardData + "'}";
    }
}
