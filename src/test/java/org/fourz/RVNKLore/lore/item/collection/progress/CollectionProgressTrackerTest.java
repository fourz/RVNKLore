package org.fourz.RVNKLore.lore.item.collection.progress;

import org.bukkit.entity.Player;
import org.fourz.RVNKLore.data.model.CollectionReward;
import org.fourz.RVNKLore.data.model.CollectionReward.RewardType;
import org.fourz.RVNKLore.lore.item.collection.LoreCollection;
import org.fourz.RVNKLore.lore.item.collection.reward.CollectionRewardHandler;
import org.fourz.RVNKLore.lore.item.collection.reward.CollectionUnlockRewardHandler;
import org.fourz.rvnkcore.util.log.LogManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** #2870: progress counting, completion once, and rewards paid once. */
class CollectionProgressTrackerTest {

    private static final UUID P = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID E1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID E2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID E3 = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-0000000000ff");

    /** Counts payouts; pays or fails as told. */
    static final class CountingHandler implements CollectionRewardHandler {
        final RewardType type;
        final AtomicInteger calls = new AtomicInteger();
        boolean result = true;
        boolean main = true;

        CountingHandler(RewardType type) { this.type = type; }

        @Override public boolean executeReward(Player player, CollectionReward reward) { calls.incrementAndGet(); return result; }
        @Override public RewardType getHandledType() { return type; }
        @Override public boolean validateRewardData(String rewardData) { return true; }
        @Override public boolean runsOnMainThread() { return main; }
    }

    @TempDir
    Path dir;

    private CollectionTestDb db;
    private CollectionProgressStore store;
    private final List<LoreCollection> collections = new ArrayList<>();
    private final Map<RewardType, CollectionRewardHandler> handlers = new EnumMap<>(RewardType.class);
    private final Map<String, List<CollectionReward>> rewards = new java.util.HashMap<>();
    private final List<String> completions = new ArrayList<>();
    private final AtomicInteger mainCalls = new AtomicInteger();
    private CollectionProgressTracker tracker;
    private LoreCollection relics;
    private Player player;

    @BeforeEach
    void setUp() throws Exception {
        db = new CollectionTestDb(dir);
        store = db.store();
        db.addCollection("relics");
        relics = new LoreCollection("relics", "Relics", "Three relics");
        relics.addRequiredEntry(E1);
        relics.addRequiredEntry(E2);
        relics.addRequiredEntry(E3);
        collections.add(relics);
        tracker = new CollectionProgressTracker(store, () -> collections, handlers::get,
                id -> rewards.getOrDefault(id, List.of()),
                new CollectionProgressTracker.MainThread() {
                    @Override public <T> T call(java.util.concurrent.Callable<T> task) throws Exception {
                        mainCalls.incrementAndGet();
                        return task.call();
                    }
                },
                (p, c) -> completions.add(p + ":" + c.getId()),
                Runnable::run, msg -> { }, () -> 1000L);
        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(P);
        when(player.getName()).thenReturn("wizardofire");
        when(player.isOnline()).thenReturn(true);
    }

    private void collectAll() {
        tracker.recordNow(P, Set.of(E1, E2, E3));
    }

    @Test
    void progressCountsOnlyRequiredEntries() throws Exception {
        List<CollectionProgressTracker.ProgressUpdate> u = tracker.recordNow(P, Set.of(E1, OTHER));
        assertEquals(1, u.size());
        assertEquals(1, u.get(0).collected());
        assertEquals(3, u.get(0).required());
        tracker.recordNow(P, Set.of(E2));
        CollectionProgressTracker.ProgressView v = tracker.viewNow(P).get(0);
        assertEquals(2, v.collected());
        assertFalse(v.completed());
        assertEquals(2.0 / 3, store.progressRow(P, "relics").progress(), 1e-9);
        assertTrue(tracker.recordNow(P, Set.of(OTHER)).isEmpty(), "an entry no collection needs is ignored");
    }

    @Test
    void completionFiresOnce() {
        tracker.recordNow(P, Set.of(E1, E2));
        assertTrue(completions.isEmpty());
        List<CollectionProgressTracker.ProgressUpdate> u = tracker.recordNow(P, Set.of(E3));
        assertTrue(u.get(0).newlyCompleted());
        tracker.recordNow(P, Set.of(E1, E2, E3));
        tracker.claimNow(player, relics, Set.of(E1));
        assertEquals(List.of(P + ":relics"), completions);
    }

    @Test
    void claimBeforeCompleteListsMissingAndPaysNothing() {
        CountingHandler money = new CountingHandler(RewardType.CURRENCY);
        handlers.put(RewardType.CURRENCY, money);
        rewards.put("relics", List.of(new CollectionReward(1, "relics", RewardType.CURRENCY, "{\"amount\":5}")));
        tracker.recordNow(P, Set.of(E1));
        CollectionProgressTracker.ClaimResult r = tracker.claimNow(player, relics, Set.of(E2));
        assertEquals(CollectionProgressTracker.ClaimStatus.NOT_COMPLETE, r.status());
        assertEquals(List.of(E3), r.missing());
        assertEquals(0, money.calls.get());
    }

    @Test
    void heldItemsCompleteTheSetAtClaim() {
        CountingHandler money = new CountingHandler(RewardType.CURRENCY);
        handlers.put(RewardType.CURRENCY, money);
        rewards.put("relics", List.of(new CollectionReward(1, "relics", RewardType.CURRENCY, "{\"amount\":5}")));
        tracker.recordNow(P, Set.of(E1, E2));
        CollectionProgressTracker.ClaimResult r = tracker.claimNow(player, relics, Set.of(E3));
        assertEquals(CollectionProgressTracker.ClaimStatus.PAID, r.status());
        assertEquals(1, completions.size());
    }

    @Test
    void eachRewardTypePaysOnce() {
        RewardType[] types = RewardType.values();
        List<CollectionReward> list = new ArrayList<>();
        Map<RewardType, CountingHandler> counting = new EnumMap<>(RewardType.class);
        int id = 1;
        for (RewardType t : types) {
            CountingHandler h = new CountingHandler(t);
            counting.put(t, h);
            handlers.put(t, h);
            list.add(new CollectionReward(id++, "relics", t, "{}"));
        }
        rewards.put("relics", list);
        relics.setRewardEntryId(E1.toString());
        relics.setRewardAchievementId("first_collection");
        collectAll();

        CollectionProgressTracker.ClaimResult first = tracker.claimNow(player, relics, Set.of());
        assertEquals(CollectionProgressTracker.ClaimStatus.PAID, first.status());
        assertEquals(types.length + 2, first.paid(), "every collection_reward row plus the two inline rewards");

        CollectionProgressTracker.ClaimResult second = tracker.claimNow(player, relics, Set.of());
        assertEquals(CollectionProgressTracker.ClaimStatus.ALREADY_CLAIMED, second.status());
        assertEquals(0, second.paid());

        for (RewardType t : types) {
            int expected = (t == RewardType.LORE_ITEM || t == RewardType.ACHIEVEMENT) ? 2 : 1; // row + inline
            assertEquals(expected, counting.get(t).calls.get(), t + " paid more than once");
        }
    }

    @Test
    void aFailedRewardIsReleasedAndPaidByTheNextClaim() {
        CountingHandler money = new CountingHandler(RewardType.CURRENCY);
        CountingHandler item = new CountingHandler(RewardType.ITEM);
        money.result = false;
        handlers.put(RewardType.CURRENCY, money);
        handlers.put(RewardType.ITEM, item);
        rewards.put("relics", List.of(
                new CollectionReward(1, "relics", RewardType.CURRENCY, "{\"amount\":5}"),
                new CollectionReward(2, "relics", RewardType.ITEM, "{\"material\":\"DIAMOND\"}")));
        collectAll();

        CollectionProgressTracker.ClaimResult first = tracker.claimNow(player, relics, Set.of());
        assertEquals(1, first.paid());
        assertEquals(1, first.failed());

        money.result = true;
        CollectionProgressTracker.ClaimResult second = tracker.claimNow(player, relics, Set.of());
        assertEquals(1, second.paid(), "only the failed money reward is paid again");
        assertEquals(1, second.alreadyClaimed());
        assertEquals(1, item.calls.get());
        assertEquals(2, money.calls.get());
    }

    @Test
    void worldRewardsRunOnTheMainThreadAndDatabaseRewardsDoNot() {
        CountingHandler item = new CountingHandler(RewardType.ITEM);
        CountingHandler unlock = new CountingHandler(RewardType.COLLECTION_UNLOCK);
        unlock.main = false;
        handlers.put(RewardType.ITEM, item);
        handlers.put(RewardType.COLLECTION_UNLOCK, unlock);
        rewards.put("relics", List.of(
                new CollectionReward(1, "relics", RewardType.ITEM, "{}"),
                new CollectionReward(2, "relics", RewardType.COLLECTION_UNLOCK, "{}")));
        collectAll();
        tracker.claimNow(player, relics, Set.of());
        assertEquals(1, mainCalls.get());
    }

    @Test
    void legacyClaimedSkipsInlineRewardsOnly() throws Exception {
        CountingHandler loreItem = new CountingHandler(RewardType.LORE_ITEM);
        CountingHandler money = new CountingHandler(RewardType.CURRENCY);
        handlers.put(RewardType.LORE_ITEM, loreItem);
        handlers.put(RewardType.CURRENCY, money);
        relics.setRewardEntryId(E1.toString());
        rewards.put("relics", List.of(new CollectionReward(1, "relics", RewardType.CURRENCY, "{}")));
        collectAll();
        store.addState(P, "relics", CollectionProgressStore.KEY_LEGACY_CLAIMED, 1L);
        CollectionProgressTracker.ClaimResult r = tracker.claimNow(player, relics, Set.of());
        assertEquals(1, r.paid());
        assertEquals(0, loreItem.calls.get());
    }

    @Test
    void lockedCollectionCountsNothingUntilUnlocked() throws Exception {
        db.addCollection("secret");
        LoreCollection secret = new LoreCollection("secret", "Secret", "");
        secret.addRequiredEntry(E1);
        secret.setLocked(true);
        collections.add(secret);

        tracker.recordNow(P, Set.of(E1));
        assertTrue(store.collectedEntries(P, store.collectionDbId("secret")).isEmpty());
        assertEquals(CollectionProgressTracker.ClaimStatus.LOCKED, tracker.claimNow(player, secret, Set.of(E1)).status());

        // relics unlocks secret
        handlers.put(RewardType.COLLECTION_UNLOCK, new CollectionUnlockRewardHandler(store,
                id -> collections.stream().filter(c -> c.getId().equals(id)).findFirst().orElse(null), mock(LogManager.class)));
        rewards.put("relics", List.of(new CollectionReward(1, "relics", RewardType.COLLECTION_UNLOCK, "{\"collectionId\":\"secret\"}")));
        collectAll();
        assertEquals(CollectionProgressTracker.ClaimStatus.PAID, tracker.claimNow(player, relics, Set.of()).status());

        CollectionProgressTracker.ClaimResult r = tracker.claimNow(player, secret, Set.of(E1));
        assertNotEquals(CollectionProgressTracker.ClaimStatus.LOCKED, r.status());
        assertTrue(completions.contains(P + ":secret"));
    }

    @Test
    void viewShowsRewardsWaitingUntilClaimed() {
        handlers.put(RewardType.ITEM, new CountingHandler(RewardType.ITEM));
        rewards.put("relics", List.of(new CollectionReward(1, "relics", RewardType.ITEM, "{}")));
        collectAll();
        assertTrue(tracker.viewNow(P).get(0).rewardsWaiting());
        tracker.claimNow(player, relics, Set.of());
        CollectionProgressTracker.ProgressView v = tracker.viewNow(P).get(0);
        assertTrue(v.completed());
        assertFalse(v.rewardsWaiting());
    }

    @Test
    void anOfflinePlayerIsNotPaidAndKeepsTheReward() {
        CountingHandler item = new CountingHandler(RewardType.ITEM);
        handlers.put(RewardType.ITEM, item);
        rewards.put("relics", List.of(new CollectionReward(1, "relics", RewardType.ITEM, "{}")));
        collectAll();
        when(player.isOnline()).thenReturn(false);
        assertEquals(CollectionProgressTracker.ClaimStatus.FAILED, tracker.claimNow(player, relics, Set.of()).status());
        when(player.isOnline()).thenReturn(true);
        assertEquals(CollectionProgressTracker.ClaimStatus.PAID, tracker.claimNow(player, relics, Set.of()).status());
        assertEquals(1, item.calls.get());
    }
}
