package org.fourz.RVNKLore.command;

/** Test access to package-private helpers of {@link LoreSettlementSubCommand}. */
public final class LoreSettlementSubCommandAccess {
    private LoreSettlementSubCommandAccess() { }

    public static String join(String from, String into) {
        return LoreSettlementSubCommand.joinDescriptions(from, into);
    }
}
