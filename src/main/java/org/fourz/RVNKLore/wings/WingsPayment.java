package org.fourz.RVNKLore.wings;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.fourz.rvnkcore.RVNKCore;
import org.fourz.rvnkcore.api.model.VoteSpendResult;
import org.fourz.rvnkcore.api.service.IVoteService;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Charges and refunds wings purchases (#2730) in wizbucks (Vault) or vote points (RVNKCore
 * {@link IVoteService}). RVNKLore has no compile-time Vault dependency, so Vault is reached by
 * reflection through Bukkit's services manager.
 */
public final class WingsPayment {

    public enum Currency { WIZBUCKS, POINTS }

    /** Outcome of a charge: ok, or a message for the player. */
    public record Charge(boolean ok, String error) {
        static Charge success() { return new Charge(true, null); }
        static Charge failure(String why) { return new Charge(false, why); }
    }

    private WingsPayment() {}

    public static Currency parse(String arg) {
        if (arg == null) return Currency.WIZBUCKS;
        String a = arg.toLowerCase();
        return a.startsWith("point") || a.startsWith("vote") ? Currency.POINTS : Currency.WIZBUCKS;
    }

    /** Charges {@code cost}. Wizbucks complete at once (main thread); points complete later. */
    public static CompletableFuture<Charge> charge(UUID player, Currency currency, int cost, String reason) {
        if (cost <= 0) return CompletableFuture.completedFuture(Charge.success());
        if (currency == Currency.POINTS) {
            IVoteService votes = RVNKCore.getServiceSafe(IVoteService.class);
            if (votes == null || !votes.isAvailable()) {
                return CompletableFuture.completedFuture(Charge.failure("Vote points are not available on this server."));
            }
            return votes.spendPoints(player, cost, reason).thenApply(r -> r.status() == VoteSpendResult.Status.OK
                    ? Charge.success()
                    : Charge.failure(r.status() == VoteSpendResult.Status.INSUFFICIENT
                        ? "Not enough vote points: you have " + r.before() + ", this costs " + cost + "."
                        : "Vote points could not be spent (" + r.status() + ")."));
        }
        Object eco = economy();
        if (eco == null) return CompletableFuture.completedFuture(Charge.failure("Wizbucks are not available on this server."));
        OfflinePlayer op = Bukkit.getOfflinePlayer(player);
        try {
            double balance = (double) eco.getClass().getMethod("getBalance", OfflinePlayer.class).invoke(eco, op);
            if (balance < cost) {
                return CompletableFuture.completedFuture(Charge.failure("Not enough wizbucks: you have "
                        + (long) Math.floor(balance) + ", this costs " + cost + "."));
            }
            Object resp = eco.getClass().getMethod("withdrawPlayer", OfflinePlayer.class, double.class).invoke(eco, op, (double) cost);
            boolean ok = (boolean) resp.getClass().getMethod("transactionSuccessful").invoke(resp);
            return CompletableFuture.completedFuture(ok ? Charge.success() : Charge.failure("The wizbuck payment failed."));
        } catch (ReflectiveOperationException | ClassCastException e) {
            return CompletableFuture.completedFuture(Charge.failure("The wizbuck payment failed."));
        }
    }

    /** Gives back a charge that could not be used. Best effort; returns false when it failed. */
    public static CompletableFuture<Boolean> refund(UUID player, Currency currency, int amount, String reason) {
        if (amount <= 0) return CompletableFuture.completedFuture(true);
        if (currency == Currency.POINTS) {
            IVoteService votes = RVNKCore.getServiceSafe(IVoteService.class);
            if (votes == null) return CompletableFuture.completedFuture(false);
            return votes.refundPoints(player, amount, reason).thenApply(r -> r.status() == VoteSpendResult.Status.OK);
        }
        Object eco = economy();
        if (eco == null) return CompletableFuture.completedFuture(false);
        try {
            Method dep = eco.getClass().getMethod("depositPlayer", OfflinePlayer.class, double.class);
            Object resp = dep.invoke(eco, Bukkit.getOfflinePlayer(player), (double) amount);
            return CompletableFuture.completedFuture((boolean) resp.getClass().getMethod("transactionSuccessful").invoke(resp));
        } catch (ReflectiveOperationException | ClassCastException e) {
            return CompletableFuture.completedFuture(false);
        }
    }

    /** Vault's Economy provider, or null. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static Object economy() {
        try {
            Class economyClass = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider rsp = Bukkit.getServicesManager().getRegistration(economyClass);
            return rsp == null ? null : rsp.getProvider();
        } catch (ClassNotFoundException | NoClassDefFoundError e) {
            return null;
        }
    }
}
