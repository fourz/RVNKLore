package org.fourz.RVNKLore.util;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Vault's economy, reached by reflection: RVNKLore has no compile-time Vault dependency, so a
 * server without Vault loads fine and money rewards just report "not available" (#2870).
 */
public final class VaultEconomy {

    private VaultEconomy() {
    }

    /** The registered {@code net.milkbowl.vault.economy.Economy} provider, or null. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Object provider() {
        try {
            Class economyClass = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider rsp = Bukkit.getServicesManager().getRegistration(economyClass);
            return rsp == null ? null : rsp.getProvider();
        } catch (ClassNotFoundException | NoClassDefFoundError e) {
            return null;
        }
    }

    /**
     * Deposit into a player's account. Call on the main thread (Vault providers expect it).
     *
     * @return true when the provider reported the transaction successful
     */
    public static boolean deposit(Object economy, OfflinePlayer player, double amount) throws ReflectiveOperationException {
        if (economy == null || player == null || !(amount > 0)) return false;
        Object resp = economy.getClass().getMethod("depositPlayer", OfflinePlayer.class, double.class)
                .invoke(economy, player, amount);
        return resp != null && (boolean) resp.getClass().getMethod("transactionSuccessful").invoke(resp);
    }
}
