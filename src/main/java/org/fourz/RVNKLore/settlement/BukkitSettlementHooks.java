package org.fourz.RVNKLore.settlement;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.lore.LoreType;
import org.fourz.rvnkcore.util.log.LogManager;
import org.fourz.rvnkcore.api.event.settlement.SettlementClaimAddedEvent;
import org.fourz.rvnkcore.api.event.settlement.SettlementClaimRemovedEvent;
import org.fourz.rvnkcore.api.event.settlement.SettlementCreatedEvent;
import org.fourz.rvnkcore.api.event.settlement.SettlementDissolvedEvent;
import org.fourz.rvnkcore.api.event.settlement.SettlementFounderChangedEvent;
import org.fourz.rvnkcore.api.settlement.ISettlementStore;
import org.fourz.rvnkcore.api.settlement.SettlementClaimDTO;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * The settlement side effects on a live server (#2722). Called on the async thread; lore entry
 * writes and Bukkit events run on the main thread, as the rest of RVNKLore does them.
 *
 * <p>The settlement's CITY lore entry carries {@code settlement_id}, {@code settlement_server} and
 * {@code claim_ids} (every member claim). The existing CLAIM_ENTER trigger then records a find once
 * staff approve the entry. {@code settlement_server} keeps a cluster-shared entry from matching
 * another server's claim with the same id.</p>
 */
public final class BukkitSettlementHooks implements SettlementHooks {

    public static final String META_SETTLEMENT_ID = "settlement_id";
    public static final String META_SERVER = "settlement_server";

    private final RVNKLore plugin;
    private final ISettlementStore store;
    private final SettlementCache cache;
    private final LogManager logger;
    private volatile Runnable afterChange = () -> { };

    public BukkitSettlementHooks(RVNKLore plugin, ISettlementStore store, SettlementCache cache) {
        this.plugin = plugin;
        this.store = store;
        this.cache = cache;
        this.logger = LogManager.getInstance(plugin, BukkitSettlementHooks.class);
    }

    private <T> T onMain(Callable<T> c) {
        try {
            if (Bukkit.isPrimaryThread()) return c.call();
            return Bukkit.getScheduler().callSyncMethod(plugin, c).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            logger.warning("Settlement main-thread step failed: " + e.getMessage());
            return null;
        }
    }

    private void fire(Event e) {
        if (!plugin.isEnabled()) return;
        Bukkit.getScheduler().runTask(plugin, () -> Bukkit.getPluginManager().callEvent(e));
    }

    private static String claimIds(SettlementDTO s) {
        return s.claims().stream().map(c -> String.valueOf(c.claimId())).collect(Collectors.joining(","));
    }

    private static String name(UUID id) {
        if (id == null) return "staff";
        OfflinePlayer p = Bukkit.getOfflinePlayer(id);
        return p.getName() != null ? p.getName() : id.toString().substring(0, 8);
    }

    @Override
    public String created(SettlementDTO s, UUID founder) {
        String id = onMain(() -> {
            Location loc = null;
            Player p = founder == null ? null : Bukkit.getPlayer(founder);
            if (p != null) loc = p.getLocation();
            if (loc == null && !s.claims().isEmpty()) {
                SettlementClaimDTO c = s.claims().get(0);
                World w = Bukkit.getWorld(c.world());
                if (w != null) loc = w.getSpawnLocation();
            }
            if (loc == null) return null;
            LoreEntry entry = new LoreEntry();
            entry.setType(LoreType.CITY);
            entry.setName(s.name());
            entry.setDescription("A settlement founded by " + name(founder) + " on " + LocalDate.now() + ".");
            entry.setLocation(loc);
            entry.setSubmittedBy(name(founder));
            entry.addMetadata(META_SETTLEMENT_ID, String.valueOf(s.id()));
            entry.addMetadata(META_SERVER, store.serverId());
            entry.addMetadata("claim_ids", claimIds(s));
            entry.addMetadata("founder_uuid", founder == null ? "" : founder.toString());
            entry.addMetadata("settlement_kind", s.kind().name());
            entry.setApproved(false);
            if (plugin.getLoreManager().getLoreEntryByNameSync(s.name()) != null) {
                logger.info("Settlement " + s.name() + ": a lore entry with that name exists; no CITY page made");
                return null;
            }
            if (!plugin.getHandlerFactory().getHandler(LoreType.CITY).validateEntry(entry)) return null;
            if (!plugin.getLoreManager().addLoreEntrySync(entry)) return null;
            Bukkit.broadcast(ChatColor.GOLD + name(founder) + " founded the settlement " + s.name()
                    + ". Its lore page waits for approval: /lore approve " + entry.getId(), "rvnklore.admin");
            return entry.getId();
        });
        fire(new SettlementCreatedEvent(s));
        return id;
    }

    /** Puts the settlement's claims, name and kind on its CITY entry. */
    private void syncLore(SettlementDTO s, boolean dissolved) {
        if (s == null || s.loreEntryId() == null) return;
        LoreEntry entry = onMain(() -> {
            Optional<LoreEntry> e = plugin.getLoreManager().getLoreEntryByIdSync(s.loreEntryId());
            if (e.isEmpty()) return null;
            LoreEntry x = e.get();
            x.addMetadata("claim_ids", dissolved ? "" : claimIds(s));
            x.addMetadata("settlement_kind", s.kind().name());
            if (dissolved) x.addMetadata("settlement_dissolved", String.valueOf(System.currentTimeMillis()));
            if (!dissolved && !s.name().equals(x.getName())) x.setName(s.name());
            return x;
        });
        if (entry == null) return;
        try {
            if (!plugin.getDatabaseManager().updateLoreEntry(entry)) {
                logger.warning("Settlement " + s.name() + ": lore entry " + s.loreEntryId() + " not updated");
            }
        } catch (RuntimeException e) {
            logger.warning("Settlement " + s.name() + ": lore update failed: " + e.getMessage());
        }
    }

    @Override
    public void claimAdded(SettlementDTO s, long claimId) {
        syncLore(s, false);
        fire(new SettlementClaimAddedEvent(s, claimId));
    }

    @Override
    public void claimRemoved(SettlementDTO s, long claimId) {
        if (s == null) return;
        syncLore(s, false);
        fire(new SettlementClaimRemovedEvent(s, claimId));
    }

    @Override
    public void founderChanged(SettlementDTO s, UUID previous) {
        fire(new SettlementFounderChangedEvent(s, previous));
    }

    @Override
    public void renamed(SettlementDTO s) {
        syncLore(s, false);
    }

    @Override
    public void dissolved(SettlementDTO s) {
        syncLore(s, true);
        fire(new SettlementDissolvedEvent(s));
    }

    @Override
    public void tell(UUID player, String message) {
        if (player == null || !plugin.isEnabled()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player p = Bukkit.getPlayer(player);
            if (p != null) p.sendMessage(ChatColor.GOLD + "[Settlement] " + ChatColor.YELLOW + message);
        });
    }

    /** Run after every successful write, once the cache is fresh (the map layer, #2723). */
    public void setAfterChange(Runnable r) {
        afterChange = r == null ? () -> { } : r;
    }

    @Override
    public void changed() {
        try {
            cache.replaceAll(store.list());
        } catch (RuntimeException e) {
            logger.warning("Settlement cache refresh failed: " + e.getMessage());
        }
        afterChange.run();
    }
}
