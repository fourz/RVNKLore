package org.fourz.RVNKLore.lore.item.collection.progress;

import com.google.gson.JsonObject;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.data.model.CollectionReward;
import org.fourz.RVNKLore.lore.item.collection.LoreCollection;
import org.fourz.RVNKLore.lore.item.collection.reward.CollectionRewardHandler;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Item-based collection progress, completion and reward claims (#2870).
 *
 * <p>Collections are Diablo-style sets of lore items: a collection lists required lore entries,
 * and a player collects an entry by obtaining a lore item for it (given by the plugin, picked up,
 * or found in their inventory). Collected entries are remembered, so a piece counts once obtained
 * even if it is later stored or traded. When every required entry is collected the collection is
 * complete; completion is stamped and signalled once. Rewards are paid by
 * {@code /lore collection claim}, each reward at most once per player.</p>
 *
 * <p>Threading: the {@code *Now} methods block on SQL and run on the worker executor. Reward
 * handlers that touch the world run on the main thread through {@link MainThread}; a worker thread
 * waits for them, never the reverse, so the two cannot deadlock.</p>
 */
public final class CollectionProgressTracker {

    /** Runs a task on the server main thread and returns its result. */
    @FunctionalInterface
    public interface MainThread {
        <T> T call(Callable<T> task) throws Exception;
    }

    /** Called once per player and collection, on the worker thread, when a collection completes. */
    @FunctionalInterface
    public interface CompletionSink {
        void completed(UUID player, LoreCollection collection);
    }

    /** The collection_reward rows for a collection. */
    @FunctionalInterface
    public interface RewardSource {
        List<CollectionReward> rewardsFor(String collectionId) throws Exception;
    }

    /** Result of recording progress for one collection. */
    public record ProgressUpdate(String collectionId, int collected, int required, boolean newlyCompleted) {
        public double fraction() { return required == 0 ? 0.0 : (double) collected / required; }
    }

    /** One line of {@code /lore collection progress}. */
    public record ProgressView(String id, String name, int collected, int required,
                               boolean completed, boolean locked, boolean rewardsWaiting) {
    }

    public enum ClaimStatus { PAID, ALREADY_CLAIMED, NOT_COMPLETE, LOCKED, NO_REWARDS, FAILED, NO_ENTRIES }

    /** Result of a claim. {@code missing} lists the required entries not yet collected. */
    public record ClaimResult(ClaimStatus status, int paid, int alreadyClaimed, int failed,
                              List<UUID> missing, List<String> paidLabels) {
    }

    private final CollectionProgressStore store;
    private final Supplier<Collection<LoreCollection>> collections;
    private final Function<CollectionReward.RewardType, CollectionRewardHandler> handlers;
    private final RewardSource rewards;
    private final MainThread mainThread;
    private final CompletionSink completionSink;
    private final Executor worker;
    private final Consumer<String> warn;
    private final LongSupplier clock;

    public CollectionProgressTracker(CollectionProgressStore store,
                                     Supplier<Collection<LoreCollection>> collections,
                                     Function<CollectionReward.RewardType, CollectionRewardHandler> handlers,
                                     RewardSource rewards,
                                     MainThread mainThread,
                                     CompletionSink completionSink,
                                     Executor worker,
                                     Consumer<String> warn,
                                     LongSupplier clock) {
        this.store = store;
        this.collections = collections;
        this.handlers = handlers;
        this.rewards = rewards;
        this.mainThread = mainThread;
        this.completionSink = completionSink;
        this.worker = worker;
        this.warn = warn;
        this.clock = clock;
    }

    public CollectionProgressStore store() {
        return store;
    }

    /** Entry ids that some collection requires. Cheap, in memory: use it to skip DB work. */
    public Set<UUID> trackedEntries() {
        Set<UUID> out = new HashSet<>();
        for (LoreCollection c : collections.get()) {
            out.addAll(c.getRequiredEntryIds());
        }
        return out;
    }

    // ---- progress ----------------------------------------------------------------------------

    /** Async {@link #recordNow}. */
    public CompletableFuture<List<ProgressUpdate>> record(UUID player, Collection<UUID> entryIds) {
        Set<UUID> copy = new LinkedHashSet<>(entryIds);
        return CompletableFuture.supplyAsync(() -> recordNow(player, copy), worker);
    }

    /**
     * Record obtained entries against every collection that requires them, then update progress
     * and complete any collection that is now full. Locked collections are skipped until unlocked.
     *
     * @return one update per collection that requires at least one of the entries
     */
    public List<ProgressUpdate> recordNow(UUID player, Collection<UUID> entryIds) {
        List<ProgressUpdate> updates = new ArrayList<>();
        if (player == null || entryIds == null || entryIds.isEmpty()) {
            return updates;
        }
        for (LoreCollection c : collections.get()) {
            List<UUID> required = c.getRequiredEntryIds();
            List<UUID> hits = new ArrayList<>();
            for (UUID e : entryIds) {
                if (required.contains(e)) hits.add(e);
            }
            if (hits.isEmpty()) continue;
            try {
                if (!isOpenFor(player, c)) continue;
                int dbId = store.collectionDbId(c.getId());
                if (dbId <= 0) continue;
                for (UUID e : hits) {
                    store.recordEntry(player, dbId, e);
                }
                updates.add(refresh(player, c, dbId));
            } catch (Exception ex) {
                warn.accept("Collection progress for " + player + " in " + c.getId() + " failed: " + ex.getMessage());
            }
        }
        return updates;
    }

    /**
     * Record one entry into a named collection even when the collection does not require it
     * (vote heads go to {@code vote_rewards} this way), then update its progress.
     */
    public CompletableFuture<ProgressUpdate> recordInto(UUID player, String collectionId, UUID entryId) {
        return CompletableFuture.supplyAsync(() -> {
            LoreCollection c = find(collectionId);
            if (c == null) return null;
            try {
                if (!isOpenFor(player, c)) return null;
                int dbId = store.collectionDbId(collectionId);
                if (dbId <= 0) return null;
                store.recordEntry(player, dbId, entryId);
                return refresh(player, c, dbId);
            } catch (Exception ex) {
                warn.accept("Collection record into " + collectionId + " failed: " + ex.getMessage());
                return null;
            }
        }, worker);
    }

    private ProgressUpdate refresh(UUID player, LoreCollection c, int dbId) throws Exception {
        List<UUID> required = c.getRequiredEntryIds();
        Set<UUID> collected = store.collectedEntries(player, dbId);
        int have = 0;
        for (UUID r : required) {
            if (collected.contains(r)) have++;
        }
        long now = clock.getAsLong();
        boolean newly = false;
        if (!required.isEmpty() && have == required.size()) {
            newly = store.markCompletedOnce(player, c.getId(), now);
            if (newly) {
                try {
                    completionSink.completed(player, c);
                } catch (Exception ex) {
                    warn.accept("Collection completion signal for " + c.getId() + " failed: " + ex.getMessage());
                }
            }
        } else {
            store.saveProgress(player, c.getId(), required.isEmpty() ? 0.0 : (double) have / required.size(), now);
        }
        return new ProgressUpdate(c.getId(), have, required.size(), newly);
    }

    private boolean isOpenFor(UUID player, LoreCollection c) throws Exception {
        return !c.isLocked() || store.hasState(player, c.getId(), CollectionProgressStore.KEY_UNLOCKED);
    }

    private LoreCollection find(String collectionId) {
        for (LoreCollection c : collections.get()) {
            if (c.getId().equals(collectionId)) return c;
        }
        return null;
    }

    /** What a player has of one collection, for {@code view}. */
    public record CollectionState(Set<UUID> collected, boolean locked) {
    }

    /** Record the held entries, then read what the player has of one collection. Async. */
    public CompletableFuture<CollectionState> viewOne(UUID player, LoreCollection c, Collection<UUID> heldEntries) {
        Set<UUID> copy = heldEntries == null ? Set.of() : new LinkedHashSet<>(heldEntries);
        return CompletableFuture.supplyAsync(() -> {
            if (!copy.isEmpty()) recordNow(player, copy);
            try {
                int dbId = store.collectionDbId(c.getId());
                Set<UUID> collected = dbId > 0 ? store.collectedEntries(player, dbId) : Set.of();
                return new CollectionState(collected, !isOpenFor(player, c));
            } catch (Exception ex) {
                warn.accept("Collection view " + c.getId() + " failed: " + ex.getMessage());
                return new CollectionState(Set.of(), false);
            }
        }, worker);
    }

    /** Record held entries, then {@link #viewNow}. Async. */
    public CompletableFuture<List<ProgressView>> view(UUID player, Collection<UUID> heldEntries) {
        Set<UUID> copy = heldEntries == null ? Set.of() : new LinkedHashSet<>(heldEntries);
        return CompletableFuture.supplyAsync(() -> {
            if (!copy.isEmpty()) recordNow(player, copy);
            return viewNow(player);
        }, worker);
    }

    /** Async {@link #viewNow}. */
    public CompletableFuture<List<ProgressView>> view(UUID player) {
        return CompletableFuture.supplyAsync(() -> viewNow(player), worker);
    }

    /** Progress per collection that has required entries, sorted by name. */
    public List<ProgressView> viewNow(UUID player) {
        List<ProgressView> out = new ArrayList<>();
        Map<String, CollectionProgressStore.ProgressRow> rows;
        try {
            rows = store.progressRows(player);
        } catch (Exception ex) {
            warn.accept("Collection progress read failed: " + ex.getMessage());
            return out;
        }
        for (LoreCollection c : collections.get()) {
            List<UUID> required = c.getRequiredEntryIds();
            if (required.isEmpty() || !c.isActive()) continue;
            try {
                boolean locked = !isOpenFor(player, c);
                int dbId = store.collectionDbId(c.getId());
                int have = 0;
                if (dbId > 0) {
                    Set<UUID> collected = store.collectedEntries(player, dbId);
                    for (UUID r : required) {
                        if (collected.contains(r)) have++;
                    }
                }
                CollectionProgressStore.ProgressRow row = rows.get(c.getId());
                boolean completed = row != null && row.completed();
                boolean waiting = completed && hasUnclaimed(player, c);
                out.add(new ProgressView(c.getId(), c.getName(), have, required.size(), completed, locked, waiting));
            } catch (Exception ex) {
                warn.accept("Collection progress read for " + c.getId() + " failed: " + ex.getMessage());
            }
        }
        out.sort((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.name(), b.name()));
        return out;
    }

    // ---- rewards -----------------------------------------------------------------------------

    /** A reward plus the key that records its claim. */
    private record Payable(CollectionReward reward, String stateKey, String label) {
        boolean inline() { return stateKey != null; }
    }

    private List<Payable> payables(LoreCollection c) throws Exception {
        List<Payable> out = new ArrayList<>();
        for (CollectionReward r : rewards.rewardsFor(c.getId())) {
            out.add(new Payable(r, null, r.getRewardType().name()));
        }
        if (c.getRewardEntryId() != null && !c.getRewardEntryId().isBlank()) {
            JsonObject d = new JsonObject();
            d.addProperty("entryId", c.getRewardEntryId());
            out.add(new Payable(new CollectionReward(0, c.getId(), CollectionReward.RewardType.LORE_ITEM, d.toString()),
                    CollectionProgressStore.KEY_INLINE_LORE_ITEM, "LORE_ITEM"));
        }
        if (c.getRewardAchievementId() != null && !c.getRewardAchievementId().isBlank()) {
            JsonObject d = new JsonObject();
            d.addProperty("achievementId", c.getRewardAchievementId());
            out.add(new Payable(new CollectionReward(0, c.getId(), CollectionReward.RewardType.ACHIEVEMENT, d.toString()),
                    CollectionProgressStore.KEY_INLINE_ACHIEVEMENT, "ACHIEVEMENT"));
        }
        return out;
    }

    private boolean isClaimed(UUID player, LoreCollection c, Payable p, boolean legacy) throws Exception {
        if (p.inline()) {
            return legacy || store.hasState(player, c.getId(), p.stateKey());
        }
        return store.hasRewardClaim(p.reward().getId(), player);
    }

    private boolean hasUnclaimed(UUID player, LoreCollection c) throws Exception {
        boolean legacy = store.hasState(player, c.getId(), CollectionProgressStore.KEY_LEGACY_CLAIMED);
        for (Payable p : payables(c)) {
            if (!isClaimed(player, c, p, legacy)) return true;
        }
        return false;
    }

    /** Async {@link #claimNow}. */
    public CompletableFuture<ClaimResult> claim(Player player, LoreCollection c, Collection<UUID> heldEntries) {
        Set<UUID> copy = heldEntries == null ? Set.of() : new LinkedHashSet<>(heldEntries);
        return CompletableFuture.supplyAsync(() -> claimNow(player, c, copy), worker);
    }

    /**
     * Claim a collection's rewards. Records the held entries first, so a player holding the last
     * piece can claim in one step. Each reward is reserved in SQL before it is paid and the
     * reservation is released when the payout fails, so a reward pays exactly once and a failed one
     * is retried by the next claim.
     */
    public ClaimResult claimNow(Player player, LoreCollection c, Collection<UUID> heldEntries) {
        UUID id = player.getUniqueId();
        List<UUID> required = c.getRequiredEntryIds();
        if (required.isEmpty()) {
            return new ClaimResult(ClaimStatus.NO_ENTRIES, 0, 0, 0, List.of(), List.of());
        }
        try {
            if (!isOpenFor(id, c)) {
                return new ClaimResult(ClaimStatus.LOCKED, 0, 0, 0, List.of(), List.of());
            }
            if (heldEntries != null && !heldEntries.isEmpty()) {
                recordNow(id, heldEntries);
            }
            int dbId = store.collectionDbId(c.getId());
            if (dbId > 0) {
                // Re-check: completes a collection whose last piece was recorded before this
                // version but never stamped.
                refresh(id, c, dbId);
            }
            if (!store.progressRow(id, c.getId()).completed()) {
                Set<UUID> collected = dbId > 0 ? store.collectedEntries(id, dbId) : Set.of();
                List<UUID> missing = new ArrayList<>();
                for (UUID r : required) {
                    if (!collected.contains(r)) missing.add(r);
                }
                return new ClaimResult(ClaimStatus.NOT_COMPLETE, 0, 0, 0, missing, List.of());
            }
            List<Payable> payables = payables(c);
            if (payables.isEmpty()) {
                return new ClaimResult(ClaimStatus.NO_REWARDS, 0, 0, 0, List.of(), List.of());
            }
            boolean legacy = store.hasState(id, c.getId(), CollectionProgressStore.KEY_LEGACY_CLAIMED);
            int paid = 0, already = 0, failed = 0;
            List<String> labels = new ArrayList<>();
            for (Payable p : payables) {
                if (isClaimed(id, c, p, legacy)) {
                    already++;
                    continue;
                }
                CollectionRewardHandler handler = handlers.apply(p.reward().getRewardType());
                if (handler == null || !handler.validateRewardData(p.reward().getRewardData())) {
                    warn.accept("Collection " + c.getId() + ": reward " + p.reward() + " has no handler or bad data");
                    failed++;
                    continue;
                }
                if (!reserve(id, c, p)) {
                    already++;
                    continue;
                }
                boolean ok;
                try {
                    ok = handler.runsOnMainThread()
                            ? Boolean.TRUE.equals(mainThread.call(() -> player.isOnline() && handler.executeReward(player, p.reward())))
                            : handler.executeReward(player, p.reward());
                } catch (Exception ex) {
                    warn.accept("Collection " + c.getId() + ": reward " + p.reward() + " threw " + ex.getMessage());
                    ok = false;
                }
                if (ok) {
                    paid++;
                    labels.add(p.label());
                } else {
                    release(id, c, p);
                    failed++;
                }
            }
            ClaimStatus status = paid > 0 ? ClaimStatus.PAID : failed > 0 ? ClaimStatus.FAILED : ClaimStatus.ALREADY_CLAIMED;
            return new ClaimResult(status, paid, already, failed, List.of(), labels);
        } catch (Exception ex) {
            warn.accept("Collection claim " + c.getId() + " for " + player.getName() + " failed: " + ex.getMessage());
            return new ClaimResult(ClaimStatus.FAILED, 0, 0, 1, List.of(), List.of());
        }
    }

    private boolean reserve(UUID player, LoreCollection c, Payable p) throws Exception {
        long now = clock.getAsLong();
        return p.inline()
                ? store.addState(player, c.getId(), p.stateKey(), now)
                : store.reserveRewardClaim(p.reward().getId(), player, now);
    }

    private void release(UUID player, LoreCollection c, Payable p) {
        try {
            if (p.inline()) {
                store.removeState(player, c.getId(), p.stateKey());
            } else {
                store.releaseRewardClaim(p.reward().getId(), player);
            }
        } catch (Exception ex) {
            warn.accept("Could not release failed reward claim " + p.reward() + ": " + ex.getMessage());
        }
    }
}
