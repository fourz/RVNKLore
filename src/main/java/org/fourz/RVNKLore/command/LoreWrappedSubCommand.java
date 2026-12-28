package org.fourz.RVNKLore.command;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.wrapped.WrappedBook;
import org.fourz.RVNKLore.wrapped.WrappedModule;
import org.fourz.RVNKLore.wrapped.WrappedSettings;
import org.fourz.RVNKLore.wrapped.WrappedStats;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * {@code /lore wrapped} (Ravenkraft Wrapped, #2871).
 *
 * <p>Players: {@code /lore wrapped} gives a copy of their book from {@code give-from} to
 * {@code copies-until}. Before {@code give-from} the subcommand is hidden from players (help and tab
 * complete), so nothing announces it early.</p>
 *
 * <p>Staff ({@code rvnklore.admin}): {@code status}, {@code snapshot [force]}, {@code preview <player>},
 * {@code give <player>}, {@code reset <player|all>}. All run from the console.</p>
 */
public class LoreWrappedSubCommand implements SubCommand {

    public static final String PERM_PLAYER = "rvnklore.wrapped";
    public static final String PERM_ADMIN = "rvnklore.admin";

    private static final List<String> STAFF_VERBS = List.of("status", "snapshot", "preview", "give", "reset");

    private final RVNKLore plugin;

    public LoreWrappedSubCommand(RVNKLore plugin) {
        this.plugin = plugin;
    }

    private WrappedModule module() {
        return plugin.getWrappedModule();
    }

    private static boolean isStaff(CommandSender s) {
        return s.hasPermission(PERM_ADMIN) || s.isOp();
    }

    @Override
    public boolean hasPermission(CommandSender sender) {
        if (isStaff(sender)) return true;
        WrappedModule m = module();
        if (m == null || !sender.hasPermission(PERM_PLAYER)) return false;
        WrappedSettings cfg = m.settings();
        return cfg.enabled() && cfg.copiesOpen(cfg.now());
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        WrappedModule m = module();
        if (m == null) {
            sender.sendMessage(ChatColor.RED + "Wrapped is not running on this server (see the startup log).");
            return true;
        }
        if (args.length == 0 || !isStaff(sender) || !STAFF_VERBS.contains(args[0].toLowerCase(Locale.ROOT))) {
            return copy(sender, m);
        }
        String verb = args[0].toLowerCase(Locale.ROOT);
        switch (verb) {
            case "status" -> status(sender, m);
            case "snapshot" -> snapshot(sender, m, args.length > 1 && args[1].equalsIgnoreCase("force"));
            case "preview" -> withPlayer(sender, args, id -> preview(sender, m, id.id, id.name));
            case "give" -> give(sender, m, args);
            case "reset" -> reset(sender, m, args);
            default -> copy(sender, m);
        }
        return true;
    }

    private boolean copy(CommandSender sender, WrappedModule m) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(ChatColor.YELLOW + "Usage: /lore wrapped <status|snapshot [force]|preview <player>|give <player>|reset <player|all>>");
            return true;
        }
        WrappedSettings cfg = m.settings();
        if (!isStaff(sender) && !(cfg.enabled() && cfg.copiesOpen(cfg.now()))) {
            sender.sendMessage(ChatColor.GRAY + "The Archive gives no more copies of Ravenkraft Wrapped.");
            return true;
        }
        m.giveCopy(player, err -> {
            if (err != null) player.sendMessage(ChatColor.GRAY + "The Archive has no book for you: " + err + ".");
        });
        return true;
    }

    private void status(CommandSender sender, WrappedModule m) {
        WrappedSettings cfg = m.settings();
        String dir = org.fourz.RVNKLore.wrapped.BukkitStats.statsDir(cfg.statsDir()).map(f -> f.getPath()).orElse("(not found)");
        sender.sendMessage(ChatColor.GOLD + "===== Ravenkraft Wrapped =====");
        sender.sendMessage(ChatColor.YELLOW + "enabled: " + ChatColor.WHITE + cfg.enabled()
                + ChatColor.YELLOW + "  min-play-hours: " + ChatColor.WHITE + cfg.minPlayHours());
        sender.sendMessage(ChatColor.YELLOW + "now: " + ChatColor.WHITE + cfg.now().withNano(0));
        sender.sendMessage(ChatColor.YELLOW + "since: " + ChatColor.WHITE + cfg.since());
        sender.sendMessage(ChatColor.YELLOW + "cutoff: " + ChatColor.WHITE + cfg.cutoff()
                + ChatColor.GRAY + (cfg.snapshotDue(cfg.now()) ? " (passed)" : " (ahead)"));
        sender.sendMessage(ChatColor.YELLOW + "give-from: " + ChatColor.WHITE + cfg.giveFrom()
                + ChatColor.GRAY + (cfg.giveOpen(cfg.now()) ? " (open)" : " (ahead)"));
        sender.sendMessage(ChatColor.YELLOW + "copies-until: " + ChatColor.WHITE + cfg.copiesUntil());
        sender.sendMessage(ChatColor.YELLOW + "season: " + ChatColor.WHITE + cfg.season()
                + ChatColor.YELLOW + "  stats: " + ChatColor.WHITE + dir);
        for (String w : cfg.warnings()) {
            sender.sendMessage(ChatColor.RED + "config: " + w);
        }
        String season = cfg.season();
        CompletableFuture.supplyAsync(() -> {
            try {
                return m.store().status(season);
            } catch (Exception e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        }, r -> Bukkit.getScheduler().runTaskAsynchronously(plugin, r)).whenComplete((st, e) -> {
            if (e != null) {
                sender.sendMessage(ChatColor.RED + "Snapshot table not read: " + e.getMessage());
            } else if (st.takenAt() == 0) {
                sender.sendMessage(ChatColor.YELLOW + "snapshot: " + ChatColor.WHITE + "not taken"
                        + (m.isRunning() ? " (running now)" : ""));
            } else {
                sender.sendMessage(ChatColor.YELLOW + "snapshot: " + ChatColor.WHITE + "taken "
                        + java.time.Instant.ofEpochMilli(st.takenAt()).atZone(cfg.zone()).withNano(0)
                        + ", " + st.players() + " players, " + st.given() + " books given at join");
            }
        });
    }

    private void snapshot(CommandSender sender, WrappedModule m, boolean force) {
        WrappedSettings cfg = m.settings();
        if (!cfg.enabled()) {
            sender.sendMessage(ChatColor.RED + "wrapped.enabled is false on this server. Set it to true and /lore reload first.");
            return;
        }
        String season = cfg.season();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                if (!force && m.store().isTaken(season)) {
                    sender.sendMessage(ChatColor.YELLOW + "The snapshot for season " + season
                            + " is already taken. Use /lore wrapped snapshot force to take it again"
                            + " (books already given stay given).");
                    return;
                }
            } catch (Exception e) {
                sender.sendMessage(ChatColor.RED + "Snapshot table not read: " + e.getMessage());
                return;
            }
            sender.sendMessage(ChatColor.GRAY + "Taking the Wrapped snapshot (season " + season + ")...");
            m.snapshot(cfg, true).whenComplete((r, e) -> {
                if (e != null) {
                    sender.sendMessage(ChatColor.RED + "Snapshot failed: " + e.getMessage());
                    return;
                }
                sender.sendMessage(ChatColor.GREEN + "Snapshot saved: " + r.players().size() + " players qualify"
                        + ChatColor.GRAY + " (" + r.filesRead() + " stats files from " + r.statsDir()
                        + (r.unreadable() > 0 ? ", " + r.unreadable() + " unreadable" : "") + ").");
            });
        });
    }

    private void preview(CommandSender sender, WrappedModule m, UUID id, String name) {
        WrappedSettings cfg = m.settings();
        m.stored(id).whenComplete((opt, e) -> {
            if (e == null && opt.isPresent()) {
                print(sender, name, "stored snapshot, season " + cfg.season(), opt.get().stats(), opt.get().totals(), cfg);
                return;
            }
            if (e != null) {
                sender.sendMessage(ChatColor.RED + "Snapshot table not read (" + e.getMessage() + "); trying a dry run.");
            }
            m.snapshot(cfg, false).whenComplete((r, e2) -> {
                if (e2 != null) {
                    sender.sendMessage(ChatColor.RED + "Dry run failed: " + e2.getMessage());
                    return;
                }
                Optional<WrappedStats> w = r.player(id);
                if (w.isEmpty()) {
                    sender.sendMessage(ChatColor.YELLOW + name + " does not qualify (under "
                            + cfg.minPlayHours() + " h of play, or no stats). " + r.players().size()
                            + " players qualify now.");
                    return;
                }
                print(sender, name, "DRY RUN, not saved", w.get(), r.totals(), cfg);
            });
        });
    }

    private void print(CommandSender sender, String name, String source, WrappedStats s, WrappedStats.Totals t,
                       WrappedSettings cfg) {
        List<String> pages = WrappedBook.pages(s, t, name, cfg);
        sender.sendMessage(ChatColor.GOLD + "===== " + WrappedBook.TITLE + " for " + name + " (" + source + ", "
                + pages.size() + " pages) =====");
        for (int i = 0; i < pages.size(); i++) {
            sender.sendMessage(ChatColor.YELLOW + "--- page " + (i + 1) + " ---");
            for (String line : ChatColor.stripColor(pages.get(i)).split("\n", -1)) {
                sender.sendMessage(ChatColor.WHITE + line);
            }
        }
    }

    private void give(CommandSender sender, WrappedModule m, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.YELLOW + "Usage: /lore wrapped give <player>");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + args[1] + " is not online.");
            return;
        }
        m.giveCopy(target, err -> sender.sendMessage(err == null
                ? ChatColor.GREEN + "Gave " + WrappedBook.TITLE + " to " + target.getName() + "."
                : ChatColor.RED + "Not given: " + err + "."));
    }

    private void reset(CommandSender sender, WrappedModule m, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.YELLOW + "Usage: /lore wrapped reset <player|all>");
            return;
        }
        String season = m.settings().season();
        if (args[1].equalsIgnoreCase("all")) {
            runReset(sender, m, season, null, "every player");
            return;
        }
        withPlayer(sender, args, id -> runReset(sender, m, season, id.id, id.name));
    }

    private void runReset(CommandSender sender, WrappedModule m, String season, UUID id, String label) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                int n = m.store().resetGiven(season, id);
                sender.sendMessage(ChatColor.GREEN + "Join book reset for " + label + " (" + n
                        + " rows, season " + season + "). It is given again at the next join from give-from.");
            } catch (Exception e) {
                sender.sendMessage(ChatColor.RED + "Reset failed: " + e.getMessage());
            }
        });
    }

    private record Target(UUID id, String name) {
    }

    /** Resolve args[1] (a name or a UUID) to a player on the main thread. */
    private void withPlayer(CommandSender sender, String[] args, java.util.function.Consumer<Target> then) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.YELLOW + "Usage: /lore wrapped " + args[0].toLowerCase(Locale.ROOT) + " <player>");
            return;
        }
        String arg = args[1];
        try {
            UUID id = UUID.fromString(arg);
            OfflinePlayer op = Bukkit.getOfflinePlayer(id);
            then.accept(new Target(id, op.getName() == null ? arg : op.getName()));
            return;
        } catch (IllegalArgumentException ignored) {
            // a name
        }
        Player online = Bukkit.getPlayerExact(arg);
        if (online != null) {
            then.accept(new Target(online.getUniqueId(), online.getName()));
            return;
        }
        for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
            if (op.getName() != null && op.getName().equalsIgnoreCase(arg)) {
                then.accept(new Target(op.getUniqueId(), op.getName()));
                return;
            }
        }
        sender.sendMessage(ChatColor.RED + "No player named " + arg + " has played here.");
    }

    @Override
    public String getDescription() {
        return "Your Ravenkraft Wrapped book: a copy of your season in numbers";
    }

    @Override
    public String getUsage() {
        return "/lore wrapped  |  staff: /lore wrapped <status|snapshot [force]|preview <player>|give <player>|reset <player|all>>";
    }

    @Override
    public List<String> getExamples() {
        return List.of(
                "/lore wrapped",
                "  a copy of your own book, from give-from until copies-until",
                "/lore wrapped status",
                "  config times, the season and the snapshot state (staff)",
                "/lore wrapped preview wizardofire",
                "  print the book pages; a dry run when no snapshot is taken yet (staff)",
                "/lore wrapped snapshot",
                "  take the snapshot now instead of at the cutoff (staff)");
    }

    @Override
    public List<String> getTabCompletions(CommandSender sender, String[] args) {
        List<String> out = new ArrayList<>();
        if (!isStaff(sender)) return out;
        if (args.length == 1) {
            for (String v : STAFF_VERBS) if (v.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(v);
        } else if (args.length == 2) {
            String a = args[0].toLowerCase(Locale.ROOT);
            if (a.equals("snapshot")) {
                out.add("force");
            } else if (a.equals("preview") || a.equals("give") || a.equals("reset")) {
                if (a.equals("reset")) out.add("all");
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (p.getName().toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(p.getName());
                }
            }
        }
        return out;
    }
}
