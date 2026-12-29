package org.fourz.RVNKLore.settlement;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.fourz.rvnkcore.api.settlement.EstateStewardDTO;
import org.fourz.rvnkcore.api.settlement.SettlementClaimDTO;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;
import org.fourz.rvnkcore.api.settlement.SettlementIcon;
import org.fourz.rvnkcore.api.settlement.SettlementInviteDTO;
import org.fourz.rvnkcore.api.settlement.SettlementKind;
import org.fourz.rvnkcore.api.settlement.SettlementMemberDTO;
import org.fourz.rvnkcore.api.settlement.SettlementPoiDTO;
import org.fourz.rvnkcore.api.settlement.SettlementResult;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * {@code /settlement} and {@code /estate} (#2722). Names with spaces are typed with underscores
 * ({@code Willis_Landing}); {@code create} takes the rest of the line. Map pin and points of interest
 * (#2878): {@code pin}, {@code poi}, and the staff forms {@code admin pin} and {@code admin poi}.
 */
public final class SettlementCommand implements TabExecutor {

    public static final String PERM_USE = "rvnklore.settlement";
    public static final String PERM_ADMIN = "rvnklore.settlement.admin";

    private final Plugin plugin;
    private final SettlementServiceImpl service;
    private final ClaimSource claims;
    private final SettlementCache cache;
    private final java.util.function.Function<String, String> loreState;
    private final Map<UUID, List<ClaimInfo>> previews = new ConcurrentHashMap<>();

    public SettlementCommand(Plugin plugin, SettlementServiceImpl service, ClaimSource claims, SettlementCache cache,
                             java.util.function.Function<String, String> loreState) {
        this.plugin = plugin;
        this.service = service;
        this.claims = claims;
        this.cache = cache;
        this.loreState = loreState;
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static String g(String s) { return ChatColor.GRAY + s; }

    private static String slug(String name) { return name.replace(' ', '_'); }

    private void reply(CommandSender to, String msg) {
        if (Bukkit.isPrimaryThread()) to.sendMessage(msg);
        else Bukkit.getScheduler().runTask(plugin, () -> to.sendMessage(msg));
    }

    private void result(CommandSender to, CompletableFuture<SettlementResult> f) {
        f.whenComplete((r, e) -> {
            if (e != null) reply(to, ChatColor.RED + "✖ Something went wrong. Please tell staff.");
            else reply(to, (r.ok() ? ChatColor.GREEN + "✓ " : ChatColor.RED + "✖ ") + r.message());
        });
    }

    private static UUID actor(CommandSender s) {
        return s instanceof Player p ? p.getUniqueId() : null;
    }

    private Optional<ClaimInfo> standingIn(CommandSender s) {
        if (!(s instanceof Player p)) return Optional.empty();
        return claims.topClaimAt(p.getLocation());
    }

    @SuppressWarnings("deprecation")
    static OfflinePlayer findPlayer(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return online;
        for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
            if (op.getName() != null && op.getName().equalsIgnoreCase(name)) return op;
        }
        return null;
    }

    static String nameOf(UUID id) {
        if (id == null) return "staff";
        OfflinePlayer p = Bukkit.getOfflinePlayer(id);
        return p.getName() != null ? p.getName() : id.toString().substring(0, 8);
    }

    private static String join(String[] a, int from) {
        return String.join(" ", Arrays.copyOfRange(a, from, a.length));
    }

    private void usage(CommandSender s) {
        s.sendMessage(ChatColor.GOLD + "=== /settlement ===");
        s.sendMessage(g("/settlement create <name> - found one from the claim you stand in"));
        s.sendMessage(g("/settlement info [name] - the settlement here, or by name"));
        s.sendMessage(g("/settlement list | invites"));
        s.sendMessage(g("/settlement invite <name> [owner <player>] - invite the claim you stand in, or an owner"));
        s.sendMessage(g("/settlement accept|decline <name> - bring the claim you stand in, or say no"));
        s.sendMessage(g("/settlement remove <name> - take the claim you stand in out"));
        s.sendMessage(g("/settlement leave <name> | successor <player> [name]"));
        s.sendMessage(g("/settlement pin [reset | icon <icon>] - put the map pin where you stand (founder)"));
        s.sendMessage(g("/settlement poi add <name> [icon] | remove <name> | list - points of interest (founder)"));
        s.sendMessage(g("/estate steward add|remove|list [player]"));
        if (s.hasPermission(PERM_ADMIN)) {
            s.sendMessage(ChatColor.GOLD + "Staff: " + g("/settlement admin rename|dissolve|kind|founder|add|remove|radius|reconcile|pin|poi"));
        }
        s.sendMessage(ChatColor.DARK_GRAY + "Type spaces in names as _ (Willis_Landing).");
    }

    // ── dispatch ──────────────────────────────────────────────────────────────

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!s.hasPermission(PERM_USE)) {
            s.sendMessage(ChatColor.RED + "✖ You don't have permission to use settlements.");
            return true;
        }
        if (!claims.isAvailable()) {
            s.sendMessage(ChatColor.RED + "✖ Settlements need GriefPrevention, which is not running here.");
            return true;
        }
        if ("estate".equalsIgnoreCase(cmd.getName())) return estate(s, a);
        if (a.length == 0 || a[0].equalsIgnoreCase("help")) { usage(s); return true; }
        String sub = a[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "create" -> create(s, a);
            case "info" -> info(s, a);
            case "list" -> list(s);
            case "invites" -> invites(s);
            case "invite" -> invite(s, a);
            case "accept" -> accept(s, a);
            case "decline" -> needPlayer(s, a, 2, "/settlement decline <name>",
                    p -> result(s, service.decline(p.getUniqueId(), a[1])));
            case "remove" -> remove(s, a);
            case "leave" -> needPlayer(s, a, 2, "/settlement leave <name>",
                    p -> result(s, service.leave(p.getUniqueId(), a[1])));
            case "successor" -> successor(s, a);
            case "pin" -> pin(s, a);
            case "poi" -> poi(s, a);
            case "admin" -> admin(s, a);
            default -> usage(s);
        }
        return true;
    }

    private void needPlayer(CommandSender s, String[] a, int min, String use, Consumer<Player> run) {
        if (!(s instanceof Player p)) { s.sendMessage(ChatColor.RED + "✖ Only a player can do this."); return; }
        if (a.length < min) { s.sendMessage(ChatColor.RED + "▶ Usage: " + use); return; }
        run.accept(p);
    }

    private void create(CommandSender s, String[] a) {
        needPlayer(s, a, 2, "/settlement create <name>", p -> {
            Optional<ClaimInfo> c = standingIn(p);
            if (c.isEmpty()) { p.sendMessage(ChatColor.RED + "✖ Stand in a claim of your own first."); return; }
            result(p, service.create(p.getUniqueId(), join(a, 1), c.get().id()));
        });
    }

    private void invite(CommandSender s, String[] a) {
        if (a.length < 2) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement invite <name> [owner <player>]"); return; }
        if (a.length >= 4 && a[2].equalsIgnoreCase("owner")) {
            OfflinePlayer target = findPlayer(a[3]);
            if (target == null) { s.sendMessage(ChatColor.RED + "✖ No player called " + a[3] + "."); return; }
            result(s, service.invite(actor(s), a[1], target.getUniqueId(), null));
            return;
        }
        Optional<ClaimInfo> c = standingIn(s);
        if (c.isEmpty()) { s.sendMessage(ChatColor.RED + "✖ Stand in the claim to invite, or use: owner <player>."); return; }
        if (c.get().isAdmin()) { s.sendMessage(ChatColor.RED + "✖ Admin claims are added by staff: /settlement admin add."); return; }
        result(s, service.invite(actor(s), a[1], c.get().owner(), c.get().id()));
    }

    private void accept(CommandSender s, String[] a) {
        needPlayer(s, a, 2, "/settlement accept <name>", p -> {
            Optional<ClaimInfo> c = standingIn(p);
            if (c.isPresent()) { result(p, service.accept(p.getUniqueId(), a[1], c.get().id())); return; }
            // Not in a claim: use the only claim-named invite, if there is exactly one.
            service.invitesFor(p.getUniqueId()).thenCompose(list -> service.find(a[1]).thenApply(st -> {
                if (st.isEmpty()) return null;
                List<SettlementInviteDTO> named = list.stream()
                        .filter(i -> i.settlementId() == st.get().id() && i.claimId() != null).toList();
                return named.size() == 1 ? named.get(0).claimId() : null;
            })).whenComplete((claimId, e) -> {
                if (claimId == null) reply(p, ChatColor.RED + "✖ Stand in the claim you want to bring in.");
                else result(p, service.accept(p.getUniqueId(), a[1], claimId));
            });
        });
    }

    private void remove(CommandSender s, String[] a) {
        needPlayer(s, a, 2, "/settlement remove <name>", p -> {
            Optional<ClaimInfo> c = standingIn(p);
            if (c.isEmpty()) { p.sendMessage(ChatColor.RED + "✖ Stand in the claim to take out."); return; }
            Optional<SettlementCache.Entry> in = cache.forClaim(c.get().id());
            if (in.isEmpty() || !in.get().name().equalsIgnoreCase(SettlementServiceImpl.norm(a[1]))) {
                p.sendMessage(ChatColor.RED + "✖ This claim is not in " + SettlementServiceImpl.norm(a[1]) + ".");
                return;
            }
            result(p, service.removeClaim(p.getUniqueId(), c.get().id()));
        });
    }

    private void successor(CommandSender s, String[] a) {
        needPlayer(s, a, 2, "/settlement successor <player> [name]", p -> {
            OfflinePlayer target = findPlayer(a[1]);
            if (target == null) { p.sendMessage(ChatColor.RED + "✖ No player called " + a[1] + "."); return; }
            if (a.length >= 3) { result(p, service.transferFounder(p.getUniqueId(), a[2], target.getUniqueId())); return; }
            service.forPlayer(p.getUniqueId()).whenComplete((list, e) -> {
                List<SettlementDTO> mine = list == null ? List.of()
                        : list.stream().filter(x -> x.founderUuid().equals(p.getUniqueId())).toList();
                if (mine.size() != 1) reply(p, ChatColor.RED + "✖ Name the settlement: /settlement successor <player> <name>.");
                else result(p, service.transferFounder(p.getUniqueId(), mine.get(0).name(), target.getUniqueId()));
            });
        });
    }

    // ── map pin and points of interest (#2878) ────────────────────────────────

    /** The settlement whose claim the player stands in. */
    private Optional<String> settlementHere(CommandSender s) {
        return standingIn(s).flatMap(c -> cache.forClaim(c.id())).map(SettlementCache.Entry::name);
    }

    /**
     * The settlement a command means: the named one, else the one whose claim the sender stands in,
     * else the only one the player founded. {@code run} may run on another thread.
     */
    private void withSettlement(CommandSender s, String explicit, Consumer<String> run) {
        if (explicit != null && !explicit.isBlank()) { run.accept(explicit); return; }
        Optional<String> here = settlementHere(s);
        if (here.isPresent()) { run.accept(here.get()); return; }
        if (!(s instanceof Player p)) { s.sendMessage(ChatColor.RED + "✖ Name the settlement."); return; }
        service.forPlayer(p.getUniqueId()).whenComplete((list, e) -> {
            List<SettlementDTO> mine = list == null ? List.of()
                    : list.stream().filter(x -> x.founderUuid().equals(p.getUniqueId())).toList();
            if (mine.size() != 1) reply(p, ChatColor.RED + "✖ Name the settlement (type spaces as _), or stand in its claim.");
            else run.accept(mine.get(0).name());
        });
    }

    /** Runs {@code run} with the settlement whose claim the player stands in, or says to stand in one. */
    private void here(CommandSender s, Consumer<Player> run) {
        if (!(s instanceof Player p)) { s.sendMessage(ChatColor.RED + "✖ Only a player can do this (it uses where you stand)."); return; }
        run.accept(p);
    }

    private void setPinHere(Player p, String settlement) {
        org.bukkit.Location l = p.getLocation();
        result(p, service.setPin(p.getUniqueId(), settlement, p.getWorld().getName(), l.getBlockX(), l.getBlockZ()));
    }

    private void addPoiHere(Player p, String settlement, String name, String icon) {
        org.bukkit.Location l = p.getLocation();
        result(p, service.addPoi(p.getUniqueId(), settlement, name, icon, p.getWorld().getName(), l.getBlockX(), l.getBlockZ()));
    }

    private void pin(CommandSender s, String[] a) {
        String op = a.length >= 2 ? a[1].toLowerCase(Locale.ROOT) : "";
        switch (op) {
            case "" -> here(s, p -> {
                Optional<String> st = settlementHere(p);
                if (st.isEmpty()) { p.sendMessage(ChatColor.RED + "✖ Stand inside one of your settlement's claims."); return; }
                setPinHere(p, st.get());
            });
            case "reset" -> withSettlement(s, a.length >= 3 ? a[2] : null, n -> result(s, service.resetPin(actor(s), n)));
            case "icon" -> {
                if (a.length < 3) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement pin icon <" + String.join("|", SettlementIcon.ids()) + "> [name]"); return; }
                withSettlement(s, a.length >= 4 ? a[3] : null, n -> result(s, service.setPinIcon(actor(s), n, a[2])));
            }
            default -> s.sendMessage(ChatColor.RED + "▶ Usage: /settlement pin [reset [name] | icon <icon> [name]]");
        }
    }

    private void poi(CommandSender s, String[] a) {
        String op = a.length >= 2 ? a[1].toLowerCase(Locale.ROOT) : "";
        switch (op) {
            case "add" -> here(s, p -> {
                if (a.length < 3) { p.sendMessage(ChatColor.RED + "▶ Usage: /settlement poi add <name> [icon]"); return; }
                Optional<String> st = settlementHere(p);
                if (st.isEmpty()) { p.sendMessage(ChatColor.RED + "✖ Stand inside one of your settlement's claims."); return; }
                addPoiHere(p, st.get(), a[2], a.length >= 4 ? a[3] : null);
            });
            case "remove" -> {
                if (a.length < 3) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement poi remove <name> [settlement]"); return; }
                withSettlement(s, a.length >= 4 ? a[3] : null, n -> result(s, service.removePoi(actor(s), n, a[2])));
            }
            case "list" -> withSettlement(s, a.length >= 3 ? a[2] : null, n -> showPois(s, n));
            default -> s.sendMessage(ChatColor.RED + "▶ Usage: /settlement poi add <name> [icon] | remove <name> | list");
        }
    }

    private void showPois(CommandSender s, String settlement) {
        service.find(settlement).whenComplete((o, e) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (e != null || o == null || o.isEmpty()) { s.sendMessage(ChatColor.RED + "✖ No such settlement."); return; }
            SettlementDTO st = o.get();
            s.sendMessage(ChatColor.GOLD + "Points of interest in " + st.name() + " (" + st.pois().size() + " of "
                    + service.poiLimit(st) + "):");
            if (st.pois().isEmpty()) s.sendMessage(g(" none"));
            for (SettlementPoiDTO p : st.pois()) {
                s.sendMessage(ChatColor.YELLOW + " " + p.name() + g(" [" + SettlementIcon.effective(p.icon()) + "]"
                        + (p.loreEntryId() == null ? "" : " lore page " + loreState.apply(p.loreEntryId()))));
            }
        }));
    }

    private void info(CommandSender s, String[] a) {
        CompletableFuture<Optional<SettlementDTO>> f;
        if (a.length >= 2) {
            f = service.find(join(a, 1));
        } else {
            Optional<ClaimInfo> c = standingIn(s);
            Optional<SettlementCache.Entry> e = c.flatMap(ci -> cache.forClaim(ci.id()));
            if (e.isEmpty()) { s.sendMessage(ChatColor.GRAY + "No settlement here. /settlement info <name>"); return; }
            f = service.find(e.get().name());
        }
        f.whenComplete((o, e) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (e != null || o == null || o.isEmpty()) { s.sendMessage(ChatColor.RED + "✖ No such settlement."); return; }
            SettlementDTO st = o.get();
            s.sendMessage(ChatColor.GOLD + "=== " + st.name() + " ===");
            s.sendMessage(g("Kind: ") + ChatColor.WHITE + st.kind().name().toLowerCase()
                    + (st.kindLocked() ? g(" (set by staff)") : ""));
            s.sendMessage(g("Founder: ") + ChatColor.WHITE + nameOf(st.founderUuid()));
            String members = st.members().stream().sorted(Comparator.comparingLong(SettlementMemberDTO::joinedAt))
                    .map(m -> nameOf(m.playerUuid())).collect(Collectors.joining(", "));
            s.sendMessage(g("Members (" + st.members().size() + "): ") + ChatColor.WHITE + members);
            String cl = st.claims().stream().map(c -> "#" + c.claimId() + " " + (c.ownerUuid() == null ? "admin" : nameOf(c.ownerUuid())))
                    .collect(Collectors.joining(", "));
            s.sendMessage(g("Claims (" + st.claims().size() + "): ") + ChatColor.WHITE + cl);
            if (st.loreEntryId() != null) s.sendMessage(g("Lore page: ") + ChatColor.WHITE + loreState.apply(st.loreEntryId()));
            s.sendMessage(g("Map pin: ") + ChatColor.WHITE + (st.pin() == null ? "automatic" : "placed by the founder")
                    + g(" (" + st.effectivePinIcon() + ")"));
            int limit = service.poiLimit(st);
            if (!st.pois().isEmpty() || limit > 0) {
                String names = st.pois().isEmpty() ? "none"
                        : st.pois().stream().map(SettlementPoiDTO::name).collect(Collectors.joining(", "));
                s.sendMessage(g("Points of interest (" + st.pois().size() + " of " + limit + "): ") + ChatColor.WHITE + names);
            }
        }));
    }

    private void list(CommandSender s) {
        service.list().whenComplete((all, e) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (e != null || all == null) { s.sendMessage(ChatColor.RED + "✖ Settlements are not available right now."); return; }
            s.sendMessage(ChatColor.GOLD + "=== Settlements (" + all.size() + ") ===");
            for (SettlementDTO st : all) {
                s.sendMessage(ChatColor.YELLOW + st.name() + g(" - " + st.kind().name().toLowerCase() + ", "
                        + st.members().size() + " members, " + st.claims().size() + " claims"));
            }
        }));
    }

    private void invites(CommandSender s) {
        needPlayer(s, new String[] {"invites"}, 1, "", p -> service.invitesFor(p.getUniqueId())
                .thenCombine(service.list(), (inv, all) -> {
                    if (inv.isEmpty()) return List.of(g("You have no open invites."));
                    List<String> out = new ArrayList<>();
                    for (SettlementInviteDTO i : inv) {
                        String n = all.stream().filter(x -> x.id() == i.settlementId()).map(SettlementDTO::name).findFirst().orElse("?");
                        out.add(ChatColor.YELLOW + n + g(" - " + (i.claimId() == null ? "any claim of " : "claim #" + i.claimId() + " of ")
                                + nameOf(i.ownerUuid()) + ": /settlement accept " + slug(n)));
                    }
                    return out;
                }).whenComplete((lines, e) -> {
                    if (lines != null) lines.forEach(l -> reply(p, l));
                }));
    }

    // ── /estate ───────────────────────────────────────────────────────────────

    private boolean estate(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { s.sendMessage(ChatColor.RED + "✖ Only a player can do this."); return true; }
        if (a.length < 2 || !a[0].equalsIgnoreCase("steward")) {
            s.sendMessage(ChatColor.GOLD + "/estate steward add|remove <player>" + g(" - a steward can accept settlement invites and add or remove your claims for you"));
            s.sendMessage(ChatColor.GOLD + "/estate steward list");
            return true;
        }
        switch (a[1].toLowerCase(Locale.ROOT)) {
            case "list" -> service.stewards(p.getUniqueId()).whenComplete((l, e) -> reply(p, l == null || l.isEmpty()
                    ? g("You have no stewards.")
                    : g("Your stewards: ") + ChatColor.WHITE + l.stream().map(EstateStewardDTO::stewardUuid)
                            .map(SettlementCommand::nameOf).collect(Collectors.joining(", "))));
            case "add", "remove" -> {
                if (a.length < 3) { p.sendMessage(ChatColor.RED + "▶ Usage: /estate steward " + a[1] + " <player>"); return true; }
                OfflinePlayer t = findPlayer(a[2]);
                if (t == null) { p.sendMessage(ChatColor.RED + "✖ No player called " + a[2] + "."); return true; }
                result(p, a[1].equalsIgnoreCase("add") ? service.addSteward(p.getUniqueId(), t.getUniqueId())
                        : service.removeSteward(p.getUniqueId(), t.getUniqueId()));
            }
            default -> p.sendMessage(ChatColor.RED + "▶ Usage: /estate steward add|remove|list [player]");
        }
        return true;
    }

    // ── staff ─────────────────────────────────────────────────────────────────

    private void admin(CommandSender s, String[] a) {
        if (!s.hasPermission(PERM_ADMIN)) { s.sendMessage(ChatColor.RED + "✖ Staff only."); return; }
        String sub = a.length < 2 ? "" : a[1].toLowerCase(Locale.ROOT);
        UUID me = actor(s);
        switch (sub) {
            case "rename" -> {
                if (a.length < 4) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin rename <name> <new name>"); return; }
                result(s, service.rename(me, a[2], join(a, 3)));
            }
            case "dissolve" -> {
                if (a.length < 3) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin dissolve <name>"); return; }
                result(s, service.dissolve(me, a[2]));
            }
            case "kind" -> {
                if (a.length < 4) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin kind <name> <estate|village|town|city|faction|auto>"); return; }
                SettlementKind k = a[3].equalsIgnoreCase("auto") ? null : SettlementKind.parse(a[3]);
                if (k == null && !a[3].equalsIgnoreCase("auto")) { s.sendMessage(ChatColor.RED + "✖ Unknown kind: " + a[3]); return; }
                result(s, service.setKind(me, a[2], k));
            }
            case "founder" -> {
                if (a.length < 4) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin founder <name> <player>"); return; }
                OfflinePlayer t = findPlayer(a[3]);
                if (t == null) { s.sendMessage(ChatColor.RED + "✖ No player called " + a[3] + "."); return; }
                result(s, service.transferFounder(me, a[2], t.getUniqueId()));
            }
            case "add" -> {
                if (a.length < 3) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin add <name> [claimId]"); return; }
                Long id = a.length >= 4 ? parseLong(a[3]) : standingIn(s).map(ClaimInfo::id).orElse(null);
                if (id == null) { s.sendMessage(ChatColor.RED + "✖ Stand in the claim, or give its id."); return; }
                result(s, service.adminAddClaim(me, a[2], id));
            }
            case "remove" -> {
                Long id = a.length >= 3 ? parseLong(a[2]) : standingIn(s).map(ClaimInfo::id).orElse(null);
                if (id == null) { s.sendMessage(ChatColor.RED + "✖ Stand in the claim, or give its id."); return; }
                result(s, service.removeClaim(me, id));
            }
            case "radius" -> radius(s, a);
            case "pin" -> adminPin(s, a, me);
            case "poi" -> adminPoi(s, a, me);
            case "reconcile" -> service.reconcile().whenComplete((n, e) ->
                    reply(s, e != null ? ChatColor.RED + "✖ Reconcile failed." : ChatColor.GREEN + "✓ Reconcile: " + n + " changes."));
            default -> s.sendMessage(ChatColor.RED + "▶ /settlement admin rename|dissolve|kind|founder|add|remove|radius|reconcile|pin|poi");
        }
    }

    /** {@code /settlement admin pin <name> [reset | icon <icon>]}: with no action, the pin goes where you stand. */
    private void adminPin(CommandSender s, String[] a, UUID me) {
        if (a.length < 3) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin pin <name> [reset | icon <icon>]"); return; }
        String st = a[2];
        String op = a.length >= 4 ? a[3].toLowerCase(Locale.ROOT) : "";
        switch (op) {
            case "" -> here(s, p -> setPinHere(p, st));
            case "reset" -> result(s, service.resetPin(me, st));
            case "icon" -> {
                if (a.length < 5) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin pin <name> icon <icon>"); return; }
                result(s, service.setPinIcon(me, st, a[4]));
            }
            default -> s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin pin <name> [reset | icon <icon>]");
        }
    }

    /** {@code /settlement admin poi <name> add <poi> [icon] | remove <poi> | list}. */
    private void adminPoi(CommandSender s, String[] a, UUID me) {
        if (a.length < 4) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin poi <name> add <poi> [icon] | remove <poi> | list"); return; }
        String st = a[2];
        switch (a[3].toLowerCase(Locale.ROOT)) {
            case "add" -> here(s, p -> {
                if (a.length < 5) { p.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin poi <name> add <poi> [icon]"); return; }
                addPoiHere(p, st, a[4], a.length >= 6 ? a[5] : null);
            });
            case "remove" -> {
                if (a.length < 5) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin poi <name> remove <poi>"); return; }
                result(s, service.removePoi(me, st, a[4]));
            }
            case "list" -> showPois(s, st);
            default -> s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin poi <name> add <poi> [icon] | remove <poi> | list");
        }
    }

    private static Long parseLong(String v) {
        try {
            return Long.parseLong(v.replace("#", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * {@code /settlement admin radius <name> <blocks> [owner <player>] [confirm]}: top-level claims
     * within the radius of you that are in no settlement, optionally of one owner. Without
     * {@code confirm} it only lists them; with it, admin claims join and player claims get an invite.
     */
    private void radius(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { s.sendMessage(ChatColor.RED + "✖ Only a player can do this (it measures from you)."); return; }
        if (a.length < 4) { s.sendMessage(ChatColor.RED + "▶ Usage: /settlement admin radius <name> <blocks> [owner <player>] [confirm]"); return; }
        Long r = parseLong(a[3]);
        int max = 256;
        if (r == null || r < 1 || r > max) { s.sendMessage(ChatColor.RED + "✖ Radius is 1-" + max + " blocks."); return; }
        UUID ownerFilter = null;
        boolean confirm = false;
        for (int i = 4; i < a.length; i++) {
            if (a[i].equalsIgnoreCase("confirm")) confirm = true;
            else if (a[i].equalsIgnoreCase("owner") && i + 1 < a.length) {
                OfflinePlayer t = findPlayer(a[++i]);
                if (t == null) { s.sendMessage(ChatColor.RED + "✖ No player called " + a[i] + "."); return; }
                ownerFilter = t.getUniqueId();
            }
        }
        String world = p.getWorld().getName();
        int x = p.getLocation().getBlockX(), z = p.getLocation().getBlockZ();
        final UUID of = ownerFilter;
        List<ClaimInfo> found = claims.topClaims().stream()
                .filter(c -> c.world().equals(world) && c.distanceTo(x, z) <= r)
                .filter(c -> of == null || of.equals(c.owner()))
                .filter(c -> cache.forClaim(c.id()).isEmpty())
                .sorted(Comparator.comparingDouble(c -> c.distanceTo(x, z)))
                .toList();
        if (!confirm) {
            previews.put(p.getUniqueId(), found);
            p.sendMessage(ChatColor.GOLD + "Preview: " + found.size() + " claims within " + r + " blocks, in no settlement:");
            for (ClaimInfo c : found.subList(0, Math.min(20, found.size()))) {
                p.sendMessage(g(" #" + c.id() + " " + c.ownerName() + " (" + (int) c.distanceTo(x, z) + " blocks)"
                        + (c.isAdmin() ? " - joins" : " - owner gets an invite")));
            }
            if (found.size() > 20) p.sendMessage(g(" ... and " + (found.size() - 20) + " more"));
            if (!found.isEmpty()) p.sendMessage(ChatColor.YELLOW + "Run the same command with confirm to add them.");
            return;
        }
        List<ClaimInfo> seen = previews.remove(p.getUniqueId());
        if (seen == null || !seen.stream().map(ClaimInfo::id).collect(Collectors.toSet())
                .equals(found.stream().map(ClaimInfo::id).collect(Collectors.toSet()))) {
            p.sendMessage(ChatColor.RED + "✖ Run it without confirm first, to see the list (the list changed or was not shown).");
            return;
        }
        for (ClaimInfo c : found) result(p, service.adminAddClaim(p.getUniqueId(), a[2], c.id()));
    }

    // ── tab ───────────────────────────────────────────────────────────────────

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        if ("estate".equalsIgnoreCase(cmd.getName())) {
            if (a.length == 1) return List.of("steward");
            if (a.length == 2) return filter(List.of("add", "remove", "list"), a[1]);
            return null;
        }
        if (a.length == 1) {
            List<String> subs = new ArrayList<>(List.of("create", "info", "list", "invites", "invite", "accept", "decline",
                    "remove", "leave", "successor", "pin", "poi"));
            if (s.hasPermission(PERM_ADMIN)) subs.add("admin");
            return filter(subs, a[0]);
        }
        return tab(a, s.hasPermission(PERM_ADMIN));
    }

    /** Tab completion after the first word (pure, for tests). The 12 icons are offered wherever an icon goes. */
    static List<String> tab(String[] a, boolean staff) {
        String sub = a[0].toLowerCase(Locale.ROOT);
        if (sub.equals("pin")) {
            if (a.length == 2) return filter(List.of("reset", "icon"), a[1]);
            if (a.length == 3 && a[1].equalsIgnoreCase("icon")) return filter(SettlementIcon.ids(), a[2]);
        }
        if (sub.equals("poi")) {
            if (a.length == 2) return filter(List.of("add", "remove", "list"), a[1]);
            if (a.length == 4 && a[1].equalsIgnoreCase("add")) return filter(SettlementIcon.ids(), a[3]);
        }
        if (sub.equals("admin") && staff) {
            if (a.length == 2) {
                return filter(List.of("rename", "dissolve", "kind", "founder", "add", "remove", "radius", "reconcile", "pin", "poi"), a[1]);
            }
            if (a.length == 4 && a[1].equalsIgnoreCase("kind")) {
                return filter(List.of("estate", "village", "town", "city", "faction", "auto"), a[3]);
            }
            if (a[1].equalsIgnoreCase("pin")) {
                if (a.length == 4) return filter(List.of("reset", "icon"), a[3]);
                if (a.length == 5 && a[3].equalsIgnoreCase("icon")) return filter(SettlementIcon.ids(), a[4]);
            }
            if (a[1].equalsIgnoreCase("poi")) {
                if (a.length == 4) return filter(List.of("add", "remove", "list"), a[3]);
                if (a.length == 6 && a[3].equalsIgnoreCase("add")) return filter(SettlementIcon.ids(), a[5]);
            }
        }
        return List.of();
    }

    private static List<String> filter(List<String> opts, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return opts.stream().filter(o -> o.startsWith(p)).toList();
    }

    @SuppressWarnings("unused")
    private static String claimsLine(List<SettlementClaimDTO> cl) {
        return cl.stream().map(c -> "#" + c.claimId()).collect(Collectors.joining(", "));
    }
}
