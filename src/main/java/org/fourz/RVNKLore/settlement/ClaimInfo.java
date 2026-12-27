package org.fourz.RVNKLore.settlement;

import java.util.UUID;

/**
 * A top-level land claim, without land-plugin types (#2722). {@code owner} is null for an admin claim.
 */
public record ClaimInfo(long id, String world, UUID owner, String ownerName, int minX, int minZ, int maxX, int maxZ) {

    public boolean isAdmin() {
        return owner == null;
    }

    public int centerX() {
        return (minX + maxX) / 2;
    }

    public int centerZ() {
        return (minZ + maxZ) / 2;
    }

    /** Distance in blocks from (x, z) to the nearest point of the claim; 0 inside it. */
    public double distanceTo(int x, int z) {
        int dx = Math.max(0, Math.max(minX - x, x - maxX));
        int dz = Math.max(0, Math.max(minZ - z, z - maxZ));
        return Math.sqrt((double) dx * dx + (double) dz * dz);
    }
}
