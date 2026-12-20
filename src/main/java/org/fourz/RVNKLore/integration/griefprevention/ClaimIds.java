package org.fourz.RVNKLore.integration.griefprevention;

import org.fourz.RVNKLore.lore.LoreEntry;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The GriefPrevention claim ids a lore entry is tied to (#2718).
 *
 * <p>{@code /lore registerfaction}, {@code /lore faction addterritory} and {@code refresh} store
 * them as {@code claim_ids} (comma list). Claim-enter discovery and the claim-owner edit check read
 * a single {@code claim_id}, which no command writes, so neither ever fired. Every reader goes
 * through here; a legacy {@code claim_id} still counts.</p>
 */
public final class ClaimIds {

    private ClaimIds() {
    }

    /** The claim ids of {@code entry}; empty when it has none. */
    public static Set<Long> of(LoreEntry entry) {
        if (entry == null) return Collections.emptySet();
        return of(entry.getMetadata("claim_ids"), entry.getMetadata("claim_id"));
    }

    /** Parses a {@code claim_ids} list and a legacy {@code claim_id}; bad parts are skipped. */
    public static Set<Long> of(String claimIds, String legacyClaimId) {
        Set<Long> ids = new LinkedHashSet<>();
        if (claimIds != null) {
            for (String part : claimIds.split(",")) {
                add(ids, part);
            }
        }
        add(ids, legacyClaimId);
        return ids;
    }

    private static void add(Set<Long> ids, String raw) {
        if (raw == null) return;
        String s = raw.trim();
        if (s.isEmpty()) return;
        try {
            ids.add(Long.parseLong(s));
        } catch (NumberFormatException ignored) {
            // a malformed part is not a claim; the rest still count
        }
    }
}
