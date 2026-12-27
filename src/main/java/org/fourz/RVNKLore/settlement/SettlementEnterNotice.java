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
 * Action bar "Entering &lt;name&gt;" once per visit (#2722) and "Leaving &lt;name&gt;" when the visit ends
 * (#2862). A visit ends when the player stands in land that is in no settlement, or in another
 * settlement (then only "Entering" the new one shows). {@code settlements.enter-notice} and
 * {@code settlements.exit-notice} switch each on (both off by default); the player's
 * {@code rvnklore/settlement_enter} preference turns both off for them; quiet mode turns both off.
 */
public final class SettlementEnterNotice implements BiConsumer<Player, Long> {

    public static final String PREF_KEY = "settlement_enter";

    private final Plugin plugin;
    private final SettlementCache cache;
    private final Supplier<SettlementSettings> settings;
    private final BooleanSupplier quiet;
    private final Map<UUID, SettlementCache.Entry> inside = new ConcurrentHashMap<>();

    /** What to show when the settlement under a player changes. */
    public enum Kind { ENTER, LEAVE }

    /** A notice to show, or null for none. */
    public record Notice(Kind kind, String name) { }

    /**
     * The notice for a move from {@code was} to {@code now} (either may be null = no settlement).
     * Pure, for tests: same settlement = nothing; into a settlement = ENTER (also when coming from
     * another one); out to land with no settlement = LEAVE.
     */
    public static Notice decide(SettlementCache.Entry was, SettlementCache.Entry now, boolean enterOn, boolean exitOn) {
        if (now != null) {
            if (was != null && was.id() == now.id()) return null;
            return enterOn ? new Notice(Kind.ENTER, now.name()) : null;
        }
        if (was == null) return null;
        return exitOn ? new Notice(Kind.LEAVE, was.name()) : null;
    }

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
        SettlementCache.Entry now = topClaimId == null ? null : cache.forClaim(topClaimId).orElse(null);
        SettlementCache.Entry was = now == null ? inside.remove(id) : inside.put(id, now);
        SettlementSettings c = settings.get();
        Notice n = decide(was, now, c.enterNotice(), c.exitNotice());
        if (n == null || quiet.getAsBoolean()) return;
        PlayerPreferencesService prefs = RVNKCore.getServiceSafe(PlayerPreferencesService.class);
        if (prefs == null) {
            show(player, n);
            return;
        }
        prefs.isNotificationEnabled(id, "rvnklore", PREF_KEY).whenComplete((on, err) -> {
            if (err == null && Boolean.FALSE.equals(on)) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline()) return;
                // Still where the notice is about: inside for ENTER, outside every settlement for LEAVE
                SettlementCache.Entry here = inside.get(id);
                boolean still = n.kind() == Kind.ENTER ? here != null && here.name().equals(n.name()) : here == null;
                if (still) show(player, n);
            });
        });
    }

    private static void show(Player p, Notice n) {
        p.spigot().sendMessage(ChatMessageType.ACTION_BAR, new TextComponent(
                ChatColor.GOLD + (n.kind() == Kind.ENTER ? "Entering " : "Leaving ") + ChatColor.YELLOW + n.name()));
    }

    public void forget(UUID player) {
        inside.remove(player);
    }
}
