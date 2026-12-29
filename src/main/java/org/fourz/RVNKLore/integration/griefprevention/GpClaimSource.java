package org.fourz.RVNKLore.integration.griefprevention;

import me.ryanhamshire.GriefPrevention.Claim;
import org.bukkit.Location;
import org.fourz.RVNKLore.settlement.ClaimInfo;
import org.fourz.RVNKLore.settlement.ClaimSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * GriefPrevention behind {@link ClaimSource} (#2722). Only this class and the integration touch GP
 * types, so RVNKLore still loads on a server without GriefPrevention (#1444).
 */
public final class GpClaimSource implements ClaimSource {

    private final GriefPreventionIntegration gp;

    public GpClaimSource(GriefPreventionIntegration gp) {
        this.gp = gp;
    }

    static Claim top(Claim c) {
        Claim t = c;
        while (t != null && t.parent != null) t = t.parent;
        return t;
    }

    static ClaimInfo info(Claim c) {
        Location lo = c.getLesserBoundaryCorner();
        Location hi = c.getGreaterBoundaryCorner();
        String world = lo.getWorld() != null ? lo.getWorld().getName() : "";
        return new ClaimInfo(c.getID(), world, c.isAdminClaim() ? null : c.getOwnerID(),
                c.isAdminClaim() ? "an administrator" : c.getOwnerName(),
                lo.getBlockX(), lo.getBlockZ(), hi.getBlockX(), hi.getBlockZ());
    }

    @Override
    public boolean isAvailable() {
        return gp.isEnabled() && gp.getDataStore() != null;
    }

    @Override
    public Optional<ClaimInfo> topClaimAt(Location location) {
        return gp.getClaimAt(location).map(GpClaimSource::top).map(GpClaimSource::info);
    }

    @Override
    public Optional<ClaimInfo> topClaimAt(String world, int x, int z) {
        org.bukkit.World w = world == null ? null : org.bukkit.Bukkit.getWorld(world);
        if (w == null) return Optional.empty();
        return topClaimAt(new Location(w, x + 0.5, w.getMinHeight() + 1.0, z + 0.5));
    }

    @Override
    public Optional<ClaimInfo> claimById(long id) {
        // Only a top-level claim may be in a settlement; a subdivision id gives nothing.
        return gp.getClaimById(id).filter(c -> c.parent == null && c.inDataStore).map(GpClaimSource::info);
    }

    @Override
    public List<ClaimInfo> topClaims() {
        List<ClaimInfo> out = new ArrayList<>();
        if (!isAvailable()) return out;
        for (Claim c : new ArrayList<>(gp.getDataStore().getClaims())) {
            if (c.parent == null && c.inDataStore) out.add(info(c));
        }
        return out;
    }
}
