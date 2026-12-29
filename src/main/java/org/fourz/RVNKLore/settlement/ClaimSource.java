package org.fourz.RVNKLore.settlement;

import org.bukkit.Location;

import java.util.List;
import java.util.Optional;

/**
 * The land plugin behind settlements (GriefPrevention today). Main thread only: the land plugin's
 * claim store is not thread-safe. Only top-level claims are returned; a subdivision gives its parent.
 */
public interface ClaimSource {

    boolean isAvailable();

    /** The top-level claim at a location (the parent when the location is in a subdivision). */
    Optional<ClaimInfo> topClaimAt(Location location);

    Optional<ClaimInfo> claimById(long id);

    /** The top-level claim at block (x, z) of a world (#2878); the default scans {@link #topClaims()}. */
    default Optional<ClaimInfo> topClaimAt(String world, int x, int z) {
        return topClaims().stream().filter(c -> c.contains(world, x, z)).findFirst();
    }

    /** Every top-level claim on the server. */
    List<ClaimInfo> topClaims();
}
