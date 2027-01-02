package org.fourz.RVNKLore.wrapped;

import com.google.gson.Gson;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.data.DatabaseConnection;
import org.fourz.RVNKLore.util.InventoryGive;
import org.fourz.rvnkcore.util.log.LogManager;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Ravenkraft Wrapped (#2871): the snapshot at {@code wrapped.cutoff}, the book at the first join from
 * {@code wrapped.give-from}, and copies until {@code wrapped.copies-until}.
 *
 * <p>Threads: Bukkit reads (online players' stats, the world folder, giving the book) run on the main
 * thread; stats files and every database read or write run async. Nothing is said in public chat;
 * the only message goes to the player who gets the book. Quiet mode does not stop it.</p>
 */
public final class WrappedModule implements Listener {

    public static final String GIVE_MESSAGE = ChatColor.GOLD + "The Ravenkraft Archive left you a book: "
            + ChatColor.YELLOW + WrappedBook.TITLE;
    private static final long TIMER_TICKS = 20L * 20L;
    private static final long JOIN_DELAY_TICKS = 60L;

    private final RVNKLore plugin;
    private final LogManager log;
    private final WrappedStore store;
    private final Gson gson = new Gson();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Set<String> takenSeasons = ConcurrentHashMap.newKeySet();
    /** Seasons whose give-from pass over the online players has run in this process (Derek 2026-12-27). */
    private final Set<String> onlineGiven = ConcurrentHashMap.newKeySet();
    private volatile String lastWarnings = "";
    private BukkitTask timer;

    /** What a snapshot run produced. {@code players} are the qualifying players only. */
    public record Result(String season, List<WrappedStats> players, WrappedStats.Totals totals, String statsDir,
                         int filesRead, int unreadable, boolean saved) {
        public Optional<WrappedStats> player(UUID id) {
            String key = id.toString();
            return players.stream().filter(w -> key.equals(w.uuid)).findFirst();
        }
    }

    /** A player's stored book: the numbers, the server totals, and whether the join book was given. */
    public record Stored(WrappedStats stats, WrappedStats.Totals totals, long givenAt, long takenAt) {
    }

    private WrappedModule(RVNKLore plugin, WrappedStore store) {
        this.plugin = plugin;
        this.store = store;
        this.log = LogManager.getInstance(plugin, WrappedModule.class);
    }

    public static WrappedModule start(RVNKLore plugin) {
        DatabaseConnection db = plugin.getDatabaseManager().getDatabaseConnection();
        // The live DatabaseConnection is looked up per call: a fallback switch replaces it.
        WrappedStore store = new WrappedStore(
                () -> plugin.getDatabaseManager().getDatabaseConnection().getConnection(),
                db.table("wrapped_snapshot"));
        WrappedModule m = new WrappedModule(plugin, store);
        Bukkit.getPluginManager().registerEvents(m, plugin);
        m.timer = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, m::tick, 20L * 30L, TIMER_TICKS);
        WrappedSettings cfg = m.settings();
        m.logWarnings(cfg);
        m.log.info("Wrapped registered: enabled=" + cfg.enabled() + ", cutoff=" + cfg.cutoff()
                + ", give-from=" + cfg.giveFrom() + ", table=" + store.table());
        return m;
    }

    public void stop() {
        if (timer != null) {
            timer.cancel();
            timer = null;
        }
    }

    /** Read live from config.yml, so {@code /lore reload} applies a change. */
    public WrappedSettings settings() {
        return WrappedSettings.from(plugin.getConfig().getConfigurationSection("wrapped"));
    }

    public WrappedStore store() {
        return store;
    }

    public boolean isRunning() {
        return running.get();
    }

    private void logWarnings(WrappedSettings cfg) {
        String w = String.join("; ", cfg.warnings());
        if (!w.equals(lastWarnings)) {
            lastWarnings = w;
            if (!w.isEmpty()) {
                log.warning("Wrapped config: " + w);
            }
        }
    }

    // ── the cutoff timer ─────────────────────────────────────────────────────

    /** Async, every 20 s: run the snapshot once the cutoff has passed and it has not run yet. */
    private void tick() {
        WrappedSettings cfg = settings();
        logWarnings(cfg);
        giveOnlineIfDue(cfg);
        if (!cfg.enabled() || !cfg.snapshotDue(cfg.now())) {
            return;
        }
        String season = cfg.season();
        if (takenSeasons.contains(season) || running.get()) {
            return;
        }
        try {
            if (store.isTaken(season)) {
                takenSeasons.add(season);
                return;
            }
        } catch (Exception e) {
            log.warning("Wrapped: snapshot check failed, retry in 20 s: " + e.getMessage());
            return;
        }
        log.info("Wrapped: cutoff " + cfg.cutoff() + " passed - taking the snapshot (season " + season + ")");
        snapshot(cfg, true).whenComplete((r, e) -> {
            if (e != null) {
                log.warning("Wrapped: snapshot failed, retry in 20 s: " + rootMessage(e));
            }
        });
    }

    // ── snapshot ─────────────────────────────────────────────────────────────

    /**
     * Take the snapshot: online players live through Bukkit, everyone else from their stats file;
     * keep the players with {@code min-play-hours}; add percentiles, totals and the Ravenkraft extras;
     * with {@code save}, replace the season's rows. Any thread.
     */
    public CompletableFuture<Result> snapshot(WrappedSettings cfg, boolean save) {
        if (!running.compareAndSet(false, true)) {
            return CompletableFuture.failedFuture(new IllegalStateException("a Wrapped snapshot is already running"));
        }
        CompletableFuture<Result> out = new CompletableFuture<>();
        Runnable onMain = () -> {
            Map<UUID, RawStats> live = new HashMap<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                try {
                    live.put(p.getUniqueId(), BukkitStats.live(p));
                } catch (Throwable t) {
                    log.warning("Wrapped: live stats failed for one player: " + t.getMessage());
                }
            }
            Optional<File> dir = BukkitStats.statsDir(cfg.statsDir());
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                try {
                    out.complete(compute(cfg, live, dir.orElse(null), save));
                } catch (Throwable t) {
                    out.completeExceptionally(t);
                } finally {
                    running.set(false);
                }
            });
        };
        try {
            if (Bukkit.isPrimaryThread()) onMain.run();
            else Bukkit.getScheduler().runTask(plugin, onMain);
        } catch (Throwable t) {
            running.set(false);
            out.completeExceptionally(t);
        }
        return out;
    }

    private Result compute(WrappedSettings cfg, Map<UUID, RawStats> live, File dir, boolean save) throws Exception {
        Map<UUID, RawStats> all = new LinkedHashMap<>();
        int read = 0;
        int unreadable = 0;
        File[] files = dir == null ? null : dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".json"));
        if (files != null) {
            for (File f : files) {
                UUID id;
                try {
                    id = UUID.fromString(f.getName().substring(0, f.getName().length() - 5));
                } catch (IllegalArgumentException e) {
                    continue;
                }
                if (live.containsKey(id)) continue;
                try {
                    all.put(id, BukkitStats.readFile(f));
                    read++;
                } catch (Exception e) {
                    unreadable++;
                }
            }
        } else {
            log.warning("Wrapped: no stats folder found (set wrapped.stats-dir) - online players only");
        }
        all.putAll(live);

        List<WrappedStats> qualifying = new ArrayList<>();
        long minTicks = cfg.minPlayTicks();
        for (Map.Entry<UUID, RawStats> e : all.entrySet()) {
            WrappedStats w = WrappedCalculator.compute(e.getKey(), e.getValue(), BukkitStats::isBlockItem);
            if (WrappedCalculator.qualifies(w, minTicks)) {
                qualifying.add(w);
            }
        }
        WrappedCalculator.assignPercentiles(qualifying);
        new WrappedExtras(plugin, log::warning).fill(qualifying, cfg.since().toInstant().toEpochMilli());
        // totals after the extras, so finds and votes are in the server row (results card, #2871)
        WrappedStats.Totals totals = WrappedCalculator.totals(qualifying);

        String season = cfg.season();
        if (save) {
            Map<String, String> rows = new LinkedHashMap<>();
            for (WrappedStats w : qualifying) {
                rows.put(w.uuid, gson.toJson(w));
            }
            store.save(season, rows, gson.toJson(totals), System.currentTimeMillis());
            takenSeasons.add(season);
            log.info("Wrapped snapshot saved (season " + season + "): " + qualifying.size() + " of " + all.size()
                    + " players qualify (" + live.size() + " online, " + read + " files"
                    + (unreadable > 0 ? ", " + unreadable + " unreadable" : "") + ")");
        }
        return new Result(season, qualifying, totals, dir == null ? "(none)" : dir.getPath(), read, unreadable, save);
    }

    // ── stored books ─────────────────────────────────────────────────────────

    /** The player's stored book for the current season. Async. */
    public CompletableFuture<Optional<Stored>> stored(UUID player) {
        String season = settings().season();
        return CompletableFuture.supplyAsync(() -> {
            try {
                Optional<WrappedStore.Row> row = store.load(season, player.toString());
                if (row.isEmpty()) return Optional.empty();
                WrappedStats.Totals totals = store.load(season, WrappedStore.SERVER_KEY)
                        .map(r -> gson.fromJson(r.json(), WrappedStats.Totals.class)).orElse(null);
                return Optional.of(new Stored(gson.fromJson(row.get().json(), WrappedStats.class), totals,
                        row.get().givenAt(), row.get().takenAt()));
            } catch (Exception e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        }, asyncExecutor());
    }

    public ItemStack book(Stored s, java.util.UUID owner, String playerName) {
        return WrappedBook.item(s.stats(), s.totals(), owner, playerName, s.takenAt(), settings(), plugin);
    }

    /**
     * Give the stored book to an online player (main thread inside). Marks the join book as given,
     * so a copy taken by command is not followed by a second one at the next join.
     *
     * @param done gets null when given, else the reason it was not
     */
    public void giveCopy(Player player, Consumer<String> done) {
        UUID id = player.getUniqueId();
        String season = settings().season();
        stored(id).whenComplete((opt, e) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (e != null) {
                done.accept("the Archive could not be read just now (" + rootMessage(e) + ")");
                return;
            }
            if (opt.isEmpty()) {
                done.accept("no Wrapped book was kept for " + player.getName() + " (it needs "
                        + hoursText(settings().minPlayHours()) + " of play before the cutoff)");
                return;
            }
            if (!player.isOnline()) {
                done.accept(player.getName() + " is not online");
                return;
            }
            InventoryGive.giveOrDrop(player, book(opt.get(), player.getUniqueId(), player.getName()));
            player.sendMessage(GIVE_MESSAGE);
            if (opt.get().givenAt() == 0) {
                Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                    try {
                        store.claimGive(season, id, System.currentTimeMillis());
                    } catch (Exception ex) {
                        log.warning("Wrapped: could not mark the book given: " + ex.getMessage());
                    }
                });
            }
            done.accept(null);
        }));
    }

    // ── first join ───────────────────────────────────────────────────────────

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        WrappedSettings cfg = settings();
        if (!cfg.enabled() || !cfg.giveOpen(cfg.now())) {
            return;
        }
        giveOnce(event.getPlayer(), cfg.season(), JOIN_DELAY_TICKS, "at join");
    }

    /**
     * Players already online when {@code give-from} passes get their book then, not at their next join
     * (Derek 2026-12-27). Runs once per season per process; "given once" in the table keeps a restart
     * or a later join from giving a second book. Async (timer thread).
     */
    private void giveOnlineIfDue(WrappedSettings cfg) {
        if (!cfg.enabled() || !cfg.giveOpen(cfg.now())) return;
        String season = cfg.season();
        if (onlineGiven.contains(season)) return;
        try {
            if (!store.isTaken(season)) return;          // snapshot first; retry next tick
        } catch (Exception e) {
            log.warning("Wrapped: give-from check failed, retry in 20 s: " + e.getMessage());
            return;
        }
        onlineGiven.add(season);
        Bukkit.getScheduler().runTask(plugin, () -> {
            int n = 0;
            for (Player p : Bukkit.getOnlinePlayers()) {
                giveOnce(p, season, 0L, "at give-from");
                n++;
            }
            log.info("Wrapped: give-from passed - checking " + n + " online player(s) (season " + season + ")");
        });
    }

    /** Give the season's book once: only with a snapshot row and no earlier give; feet if full. */
    private void giveOnce(Player player, String season, long delayTicks, String how) {
        UUID id = player.getUniqueId();
        Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, () -> {
            try {
                if (!store.isTaken(season)) return;
                if (store.load(season, id.toString()).isEmpty()) return;
                if (!store.claimGive(season, id, System.currentTimeMillis())) return; // given before
            } catch (Exception e) {
                log.warning("Wrapped: give check failed: " + e.getMessage());
                return;
            }
            stored(id).whenComplete((opt, e) -> Bukkit.getScheduler().runTask(plugin, () -> {
                if (e == null && opt.isPresent() && player.isOnline()) {
                    InventoryGive.giveOrDrop(player, book(opt.get(), player.getUniqueId(), player.getName()));
                    player.sendMessage(GIVE_MESSAGE);
                    log.info("Wrapped: book given " + how + " (season " + season + ")");
                    return;
                }
                // not given after all: let the next join try again
                Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                    try {
                        store.resetGiven(season, id);
                    } catch (Exception ex) {
                        log.warning("Wrapped: could not undo a give claim: " + ex.getMessage());
                    }
                });
            }));
        }, delayTicks);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    java.util.concurrent.Executor asyncExecutor() {
        return r -> Bukkit.getScheduler().runTaskAsynchronously(plugin, r);
    }

    static String hoursText(double hours) {
        if (hours == Math.rint(hours)) {
            long h = (long) hours;
            return h + (h == 1 ? " hour" : " hours");
        }
        return hours + " hours";
    }

    static String rootMessage(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) c = c.getCause();
        return c.getMessage() == null ? c.getClass().getSimpleName() : c.getMessage();
    }
}
