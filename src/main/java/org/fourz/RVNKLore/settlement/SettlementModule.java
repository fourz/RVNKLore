package org.fourz.RVNKLore.settlement;

import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.integration.griefprevention.GpClaimSource;
import org.fourz.RVNKLore.integration.griefprevention.GriefPreventionIntegration;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.rvnkcore.RVNKCore;
import org.fourz.rvnkcore.api.settlement.ISettlementService;
import org.fourz.rvnkcore.api.settlement.ISettlementStore;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Wires settlements (#2722): needs GriefPrevention and RVNKCore 1.5.176+ (the settlement store with
 * map pins and points of interest, #2878).
 * Referenced only from inside a try/catch(Throwable) in {@link RVNKLore}, so an older RVNKCore
 * without the settlement classes leaves the rest of RVNKLore running.
 */
public final class SettlementModule {

    private final RVNKLore plugin;
    private final SettlementCache cache = new SettlementCache();
    private SettlementServiceImpl service;
    private BukkitTask reconcileTask;
    private SettlementMapLayer mapLayer;

    private SettlementModule(RVNKLore plugin) {
        this.plugin = plugin;
    }

    public SettlementCache cache() {
        return cache;
    }

    public SettlementServiceImpl service() {
        return service;
    }

    /** Redraw the Dynmap settlement layer soon (#2723); no-op when the layer is off. Any thread. */
    public void requestMapRedraw() {
        if (mapLayer != null) mapLayer.requestRedraw();
    }

    /** @return the module, or null when settlements cannot run here */
    public static SettlementModule start(RVNKLore plugin, GriefPreventionIntegration gp) {
        LogManager log = LogManager.getInstance(plugin, SettlementModule.class);
        ISettlementStore store = RVNKCore.getServiceSafe(ISettlementStore.class);
        if (store == null) {
            log.info("Settlements off: RVNKCore has no settlement store (needs RVNKCore 1.5.176+)");
            return null;
        }
        if (!hasPinContract()) {
            // 1.5.174/175 have the store but not the pin columns; this build reads them (#2878).
            log.warning("Settlements off: RVNKCore is older than 1.5.176 (no map pins). Update RVNKCore first.");
            return null;
        }
        SettlementModule m = new SettlementModule(plugin);
        ClaimSource claims = new GpClaimSource(gp);
        Supplier<SettlementSettings> settings = () -> SettlementSettings.from(plugin.getConfig().getConfigurationSection("settlements"));
        BukkitSettlementHooks hooks = new BukkitSettlementHooks(plugin, store, m.cache);
        PlayerChecks players = new PlayerChecks() {
            @Override
            public boolean isStaff(UUID actor) {
                if (actor == null) return true;
                Player p = Bukkit.getPlayer(actor);
                return p != null && p.hasPermission(SettlementCommand.PERM_ADMIN);
            }

            @Override
            public boolean isBanned(UUID player) {
                return Bukkit.getOfflinePlayer(player).isBanned();
            }
        };
        Executor main = r -> {
            if (Bukkit.isPrimaryThread()) r.run();
            else Bukkit.getScheduler().runTask(plugin, r);
        };
        Executor async = r -> Bukkit.getScheduler().runTaskAsynchronously(plugin, r);
        m.service = new SettlementServiceImpl(store, claims, players, hooks, settings, main, async,
                System::currentTimeMillis, log::warning);
        try {
            RVNKCore.getInstance().getServiceRegistry().registerService(ISettlementService.class, m.service);
        } catch (Exception e) {
            log.warning("ISettlementService not registered: " + e.getMessage());
        }
        SettlementCommand cmd = new SettlementCommand(plugin, m.service, claims, m.cache, id ->
                plugin.getLoreManager().getLoreEntryByIdSync(id)
                        .map(LoreEntry::isApproved)
                        .map(ok -> ok ? "approved" : "waiting for staff approval")
                        .orElse("missing"));
        for (String name : new String[] {"settlement", "estate"}) {
            PluginCommand pc = plugin.getCommand(name);
            if (pc != null) {
                pc.setExecutor(cmd);
                pc.setTabCompleter(cmd);
            }
        }
        gp.setServerId(store.serverId());
        gp.setClaimChangeListener(new SettlementEnterNotice(plugin, m.cache, settings,
                () -> plugin.getConfigManager().getMode().suppressesNotifications()));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, hooks::changed);
        long period = settings.get().reconcileMinutes() * 60L * 20L;
        m.reconcileTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, () -> m.service.reconcile()
                .whenComplete((n, e) -> {
                    if (n != null && n > 0) log.info("Settlement reconcile: " + n + " changes");
                }), 20L * 60L, period);
        if (settings.get().mapLayer()) {
            m.mapLayer = new SettlementMapLayer(plugin, store, claims, settings);
            m.mapLayer.start();
            hooks.setAfterChange(m.mapLayer::requestRedraw);
        }
        log.info("Settlements enabled (server " + store.serverId() + ", enter-notice " + settings.get().enterNotice()
                + ", map-layer " + settings.get().mapLayer() + ")");
        return m;
    }

    /** True when RVNKCore has the #2878 settlement store and DTO (pins and points of interest). */
    static boolean hasPinContract() {
        try {
            org.fourz.rvnkcore.api.settlement.SettlementDTO.class.getMethod("pois");
            ISettlementStore.class.getMethod("setPin", int.class, String.class, int.class, int.class, long.class);
            return true;
        } catch (NoSuchMethodException | LinkageError e) {
            return false;
        }
    }

    public void stop() {
        if (reconcileTask != null) reconcileTask.cancel();
        if (mapLayer != null) mapLayer.stop();
        try {
            RVNKCore core = RVNKCore.getInstance();
            if (core != null) core.getServiceRegistry().unregisterService(ISettlementService.class);
        } catch (Exception ignored) {
            // RVNKCore may be disabling too
        }
    }
}
