package org.fourz.RVNKLore.settlement;

import org.fourz.rvnkcore.api.settlement.SettlementDTO;
import org.fourz.rvnkcore.api.settlement.SettlementPoiDTO;

import java.util.UUID;

/**
 * Side effects of settlement changes, kept out of the rules so they can be tested (#2722): the CITY
 * lore entry, Bukkit events, the claim cache and staff notices. Called on the async thread after the
 * store write has committed; implementations hop to the main thread themselves where they must.
 */
public interface SettlementHooks {

    /** @return the id of the pending CITY lore entry made for the new settlement, or null */
    default String created(SettlementDTO s, UUID founder) { return null; }

    default void claimAdded(SettlementDTO s, long claimId) { }

    default void claimRemoved(SettlementDTO s, long claimId) { }

    default void founderChanged(SettlementDTO s, UUID previous) { }

    default void renamed(SettlementDTO s) { }

    default void dissolved(SettlementDTO s) { }

    /**
     * A point of interest was added (#2878). @return the id of the pending LANDMARK lore entry made
     * at its spot, or null
     */
    default String poiAdded(SettlementDTO s, SettlementPoiDTO poi, UUID actor) { return null; }

    /**
     * A point of interest was removed (#2878): archive its lore entry if it is still pending; an
     * approved entry stays in the lore. @return true when a pending entry was archived
     */
    default boolean poiRemoved(SettlementDTO s, SettlementPoiDTO poi) { return false; }

    /** After any successful write (refreshes the claim cache). */
    default void changed() { }

    /** A player-facing line for someone who may be online (invites, handovers). */
    default void tell(UUID player, String message) { }

    SettlementHooks NONE = new SettlementHooks() { };
}
