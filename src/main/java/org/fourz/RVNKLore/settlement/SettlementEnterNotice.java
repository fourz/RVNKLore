package org.fourz.RVNKLore.settlement;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.fourz.rvnkcore.RVNKCore;
import org.fourz.rvnkcore.api.service.PlayerPreferencesService;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Action bar "Entering &lt;name&gt;" once per visit (#2722, spec 2026-12-27 #6). A visit ends when the
 * player stands in land that is in no settlement, or in another settlement. Off unless
 * {@code settlements.enter-notice} is true; each player can turn it off with the
 * {@code rvnklore/settlement_enter} preference; quiet mode turns it off too.
 */
public final class SettlementEnterNotice implements BiConsumer<Player, Long> {

    public static final String PREF_KEY = "settlement_enter";

    private final Plugin plugin;
    private final SettlementCache cache;
    private final Supplier<SettlementSettings> settings;
    private final BooleanSupplier quiet;
    private final Map<UUID, Integer> inside = new ConcurrentHashMap<>();

    public SettlementEnterNotice(Plugin plugin, SettlementCache cache, Supplier<SettlementSettings> settings, BooleanSupplier quiet) {
        this.plugin = plugin;
        this.cache = cache;
        this.settings = settings;
        this.quiet = quiet;
    }

    /** Called on the main thread when the top-level claim under a player changes (null = no claim). */
    @Override
    public void accept(Player player, Long topClaimId) {
        UUID id = player.getUniqueId();
        SettlementCache.Entry e = topClaimId == null ? null : cache.forClaim(topClaimId).orElse(null);
        if (e == null) {
            inside.remove(id);
            return;
        }
        Integer was = inside.put(id, e.id());
        if (was != null && was == e.id()) return;          // same visit: claim to claim inside one settlement
        if (!settings.get().enterNotice() || quiet.getAsBoolean()) return;
        PlayerPreferencesService prefs = RVNKCore.getServiceSafe(PlayerPreferencesService.class);
        if (prefs == null) {
            show(player, e);
            return;
        }
        prefs.isNotificationEnabled(id, "rvnklore", PREF_KEY).whenComplete((on, err) -> {
            if (err == null && Boolean.FALSE.equals(on)) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && Integer.valueOf(e.id()).equals(inside.get(id))) show(player, e);
            });
        });
    }

    private static void show(Player p, SettlementCache.Entry e) {
        p.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                new TextComponent(ChatColor.GOLD + "Entering " + ChatColor.YELLOW + e.name()));
    }

    public void forget(UUID player) {
        inside.remove(player);
    }
}
