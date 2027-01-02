package org.fourz.RVNKLore.settlement;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.scheduler.BukkitTask;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.integration.dynmap.DynmapIntegration;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.rvnkcore.api.event.settlement.SettlementClaimAddedEvent;
import org.fourz.rvnkcore.api.event.settlement.SettlementClaimRemovedEvent;
import org.fourz.rvnkcore.api.event.settlement.SettlementCreatedEvent;
import org.fourz.rvnkcore.api.event.settlement.SettlementDissolvedEvent;
import org.fourz.rvnkcore.api.event.settlement.SettlementFounderChangedEvent;
import org.fourz.rvnkcore.api.settlement.ISettlementStore;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;
import org.fourz.rvnkcore.api.settlement.SettlementSpotDTO;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * The "Settlements" Dynmap layer (#2723). Redraws after every settlement event and on a slow timer
 * ({@code settlements.map-refresh-minutes}). The store is read on an async thread; claim bounds
 * (GriefPrevention) and the Dynmap marker API are used on the main thread. Several requests close
 * together give one redraw.
 */
public final class SettlementMapLayer implements Listener {

    /** Ticks to wait after a request, so a burst of events gives one redraw. */
    static final long DEBOUNCE_TICKS = 40L;

    private final RVNKLore plugin;
    private final ISettlementStore store;
    private final ClaimSource claims;
    private final Supplier<SettlementSettings> settings;
    private final LogManager log;
    private final AtomicBoolean pending = new AtomicBoolean(false);
    private BukkitTask timer;
    private int lastCount = -1;

    public SettlementMapLayer(RVNKLore plugin, ISettlementStore store, ClaimSource claims,
                              Supplier<SettlementSettings> settings) {
        this.plugin = plugin;
        this.store = store;
        this.claims = claims;
        this.settings = settings;
        this.log = LogManager.getInstance(plugin, SettlementMapLayer.class);
    }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        long period = settings.get().mapRefreshMinutes() * 60L * 20L;
        // First draw shortly after enable (worlds and Dynmap are up), then on the timer.
        timer = Bukkit.getScheduler().runTaskTimer(plugin, this::requestRedraw, 20L * 20L, period);
    }

    public void stop() {
        if (timer != null) timer.cancel();
        HandlerList.unregisterAll(this);
    }

    /** Safe from any thread. */
    public void requestRedraw() {
        if (!plugin.isEnabled() || !plugin.isDynmapAvailable()) return;
        if (!pending.compareAndSet(false, true)) return;
        Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, () -> {
            pending.set(false);
            List<SettlementDTO> all;
            try {
                all = store.list();
            } catch (RuntimeException e) {
                log.warning("Settlement map: store read failed: " + e.getMessage());
                return;
            }
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> draw(all));
        }, DEBOUNCE_TICKS);
    }

    private void draw(List<SettlementDTO> all) {
        DynmapIntegration dynmap = plugin.getDynmapIntegration();
        if (dynmap == null || !dynmap.isEnabled()) return;
        if (!settings.get().mapLayer()) {
            dynmap.clearSettlements();
            lastCount = -1;
            return;
        }
        if (!claims.isAvailable()) return;
        List<SettlementMapModel.Drawing> drawings = new ArrayList<>();
        for (SettlementDTO s : all) {
            SettlementMapModel.plan(s, claims::claimById,
                    w -> Bukkit.getWorld(w) != null && dynmap.isWorldKnown(w),
                    this::approvedLoreName).ifPresent(drawings::add);
        }
        int count = dynmap.drawSettlements(drawings);
        saveMapSpots(all, drawings);
        if (count != lastCount) {
            log.info("Settlement map: " + drawings.size() + " of " + all.size() + " settlements drawn ("
                    + count + " markers)");
            lastCount = count;
        }
    }

    /**
     * Stores where each pin was drawn when it moved (#2878), so the REST can send the automatic
     * pin's spot and the website can open the map there. Async; only changed spots are written.
     */
    private void saveMapSpots(List<SettlementDTO> all, List<SettlementMapModel.Drawing> drawings) {
        java.util.Map<Integer, SettlementDTO> byId = new java.util.HashMap<>();
        for (SettlementDTO s : all) byId.put(s.id(), s);
        List<Object[]> changed = new ArrayList<>();
        for (SettlementMapModel.Drawing d : drawings) {
            SettlementDTO s = byId.get(d.settlementId());
            if (s == null) continue;
            int[] b = SettlementMapModel.block(d.pin());
            SettlementSpotDTO spot = new SettlementSpotDTO(d.pin().world(), b[0], b[1]);
            if (!spot.equals(s.mapSpot())) changed.add(new Object[] {s.id(), spot});
        }
        if (changed.isEmpty()) return;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            for (Object[] c : changed) {
                SettlementSpotDTO spot = (SettlementSpotDTO) c[1];
                try {
                    store.setMapSpot((Integer) c[0], spot.world(), spot.x(), spot.z());
                } catch (RuntimeException e) {
                    log.warning("Settlement map: map spot write failed: " + e.getMessage());
                }
            }
        });
    }

    private Optional<String> approvedLoreName(String loreEntryId) {
        if (plugin.getLoreManager() == null) return Optional.empty();
        // #2893: name and description; the popup shows the description under the name
        return plugin.getLoreManager().getLoreEntryByIdSync(loreEntryId)
                .filter(LoreEntry::isApproved)
                .map(e -> SettlementMapModel.loreLine(e.getName(), e.getDescription()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCreated(SettlementCreatedEvent e) {
        requestRedraw();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClaimAdded(SettlementClaimAddedEvent e) {
        requestRedraw();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClaimRemoved(SettlementClaimRemovedEvent e) {
        requestRedraw();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDissolved(SettlementDissolvedEvent e) {
        requestRedraw();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onFounderChanged(SettlementFounderChangedEvent e) {
        requestRedraw();
    }
}
