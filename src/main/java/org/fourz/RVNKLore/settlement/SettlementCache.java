package org.fourz.RVNKLore.settlement;

import org.fourz.rvnkcore.api.settlement.SettlementClaimDTO;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Claim id to settlement, in memory, so the main thread (enter notice, /lore here) never runs JDBC.
 * Filled from the store on enable and after every change.
 */
public final class SettlementCache {

    /** What the main thread needs about a settlement. */
    public record Entry(int id, String name, String kind) { }

    private volatile Map<Long, Entry> byClaim = Map.of();

    public Optional<Entry> forClaim(long claimId) {
        return Optional.ofNullable(byClaim.get(claimId));
    }

    public void replaceAll(Collection<SettlementDTO> all) {
        Map<Long, Entry> m = new ConcurrentHashMap<>();
        for (SettlementDTO s : all) {
            Entry e = new Entry(s.id(), s.name(), s.kind().name());
            for (SettlementClaimDTO c : s.claims()) m.put(c.claimId(), e);
        }
        byClaim = m;
    }

    public int size() {
        return byClaim.size();
    }
}
