package org.fourz.RVNKLore.settlement;

import org.fourz.rvnkcore.api.settlement.EstateStewardDTO;
import org.fourz.rvnkcore.api.settlement.ISettlementService;
import org.fourz.rvnkcore.api.settlement.ISettlementStore;
import org.fourz.rvnkcore.api.settlement.SettlementClaimDTO;
import org.fourz.rvnkcore.api.settlement.SettlementConflictException;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;
import org.fourz.rvnkcore.api.settlement.SettlementIcon;
import org.fourz.rvnkcore.api.settlement.SettlementInviteDTO;
import org.fourz.rvnkcore.api.settlement.SettlementKind;
import org.fourz.rvnkcore.api.settlement.SettlementMemberDTO;
import org.fourz.rvnkcore.api.settlement.SettlementPinDTO;
import org.fourz.rvnkcore.api.settlement.SettlementPoiDTO;
import org.fourz.rvnkcore.api.settlement.SettlementResult;
import org.fourz.rvnkcore.api.settlement.SettlementResult.Status;
import org.fourz.rvnkcore.api.settlement.SettlementRole;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The settlement rules (#2722, spec #2717 2026-12-20 + 2026-12-27). Data in RVNKCore's
 * {@link ISettlementStore}; claims from a {@link ClaimSource}; side effects through
 * {@link SettlementHooks}.
 *
 * <p>Threads: land-plugin and player facts are read on {@code main}; store work runs on
 * {@code async}. Writes are serialised on one lock so two confirmations of one claim cannot race.</p>
 */
public final class SettlementServiceImpl implements ISettlementService {

    private static final long DAY_MS = 86_400_000L;

    private final ISettlementStore store;
    private final ClaimSource claims;
    private final PlayerChecks players;
    private final SettlementHooks hooks;
    private final Supplier<SettlementSettings> settings;
    private final Executor main;
    private final Executor async;
    private final LongSupplier clock;
    private final Consumer<String> warn;
    private final Object lock = new Object();

    public SettlementServiceImpl(ISettlementStore store, ClaimSource claims, PlayerChecks players, SettlementHooks hooks,
                                 Supplier<SettlementSettings> settings, Executor main, Executor async,
                                 LongSupplier clock, Consumer<String> warn) {
        this.store = store;
        this.claims = claims;
        this.players = players;
        this.hooks = hooks == null ? SettlementHooks.NONE : hooks;
        this.settings = settings;
        this.main = main;
        this.async = async;
        this.clock = clock;
        this.warn = warn;
    }

    /** Settlement names in commands use underscores for spaces. */
    public static String norm(String name) {
        return name == null ? "" : name.replace('_', ' ').trim().replaceAll("\\s+", " ");
    }

    // ── plumbing ──────────────────────────────────────────────────────────────

    private record Facts(boolean staff, ClaimInfo claim) { }

    private CompletableFuture<Facts> facts(UUID actor, Long claimId) {
        return CompletableFuture.supplyAsync(() -> new Facts(players.isStaff(actor),
                claimId == null || !claims.isAvailable() ? null : claims.claimById(claimId).orElse(null)), main);
    }

    /** Facts for an action at a spot (#2878): the top-level claim at block (x, z) of the world. */
    private CompletableFuture<Facts> factsAt(UUID actor, String world, int x, int z) {
        return CompletableFuture.supplyAsync(() -> new Facts(players.isStaff(actor),
                world == null || !claims.isAvailable() ? null : claims.topClaimAt(world, x, z).orElse(null)), main);
    }

    private interface Work {
        SettlementResult run();
    }

    private SettlementResult guard(Work w) {
        try {
            return w.run();
        } catch (SettlementConflictException e) {
            return switch (e.getReason()) {
                case NAME_TAKEN -> SettlementResult.fail(Status.NAME_TAKEN, "That name is taken.");
                case CLAIM_TAKEN -> SettlementResult.fail(Status.CLAIM_TAKEN, "That claim is already in a settlement.");
                case NOT_FOUND -> SettlementResult.fail(Status.NOT_FOUND, "No such settlement.");
            };
        } catch (RuntimeException e) {
            warn.accept("Settlement action failed: " + e.getMessage());
            return SettlementResult.fail(Status.UNAVAILABLE, "Settlements are not available right now.");
        }
    }

    private CompletableFuture<SettlementResult> act(UUID actor, Long claimId, java.util.function.Function<Facts, SettlementResult> body) {
        return facts(actor, claimId).thenApplyAsync(f -> guard(() -> {
            synchronized (lock) {
                SettlementResult r = body.apply(f);
                if (r.ok()) hooks.changed();
                return r;
            }
        }), async);
    }

    private CompletableFuture<SettlementResult> actAt(UUID actor, String world, int x, int z,
                                                      Function<Facts, SettlementResult> body) {
        return factsAt(actor, world, x, z).thenApplyAsync(f -> guard(() -> {
            synchronized (lock) {
                SettlementResult r = body.apply(f);
                if (r.ok()) hooks.changed();
                return r;
            }
        }), async);
    }

    private static SettlementResult fail(Status s, String m) {
        return SettlementResult.fail(s, m);
    }

    private SettlementDTO reload(int id) {
        return store.findById(id).orElse(null);
    }

    private Optional<SettlementDTO> byName(String name) {
        return store.findByName(norm(name));
    }

    /** Applies the automatic kind unless staff locked it. @return the settlement after the change */
    private SettlementDTO autoKind(SettlementDTO s) {
        if (s == null || s.kindLocked()) return s;
        SettlementSettings c = settings.get();
        SettlementKind k = SettlementKind.byMembers(s.members().size(), c.villageFrom(), c.townFrom(), c.cityFrom());
        if (k == s.kind()) return s;
        store.setKind(s.id(), k, false);
        return reload(s.id());
    }

    /** The member who joined first, other than {@code except}, who is not banned in {@code banned}. */
    private static Optional<UUID> longestMember(SettlementDTO s, UUID except, Set<UUID> banned) {
        return s.members().stream()
                .filter(m -> !m.playerUuid().equals(except) && !banned.contains(m.playerUuid()))
                .min(Comparator.comparingLong(SettlementMemberDTO::joinedAt))
                .map(SettlementMemberDTO::playerUuid);
    }

    private static boolean ownsAny(SettlementDTO s, UUID player) {
        return s.claims().stream().anyMatch(c -> player.equals(c.ownerUuid()));
    }

    /**
     * After claims left: drop members (not the founder) who own no claim, dissolve a settlement with
     * no claims, apply the automatic kind. @return the settlement after, or null when dissolved
     */
    private SettlementDTO tidy(int id, List<Long> removedClaims) {
        SettlementDTO s = reload(id);
        if (s == null) return null;
        if (s.claims().isEmpty()) {
            for (SettlementPoiDTO p : s.pois()) hooks.poiRemoved(s, p);
            store.delete(id);
            hooks.dissolved(s);
            return null;
        }
        landCheck(s, null);
        for (SettlementMemberDTO m : s.members()) {
            if (m.role() != SettlementRole.FOUNDER && !ownsAny(s, m.playerUuid())) store.removeMember(id, m.playerUuid());
        }
        s = autoKind(reload(id));
        for (Long c : removedClaims) hooks.claimRemoved(s, c);
        return s;
    }

    // ── map pin and points of interest (#2878) ────────────────────────────────

    /**
     * True when block (x, z) of {@code world} is inside one of the settlement's claims. {@code at} is
     * the top-level claim the land plugin has there (null for none).
     */
    static boolean insideClaims(SettlementDTO s, ClaimInfo at, String world, int x, int z) {
        return s != null && at != null && s.hasClaim(at.id()) && at.contains(world, x, z);
    }

    /** True when the spot no longer belongs: its claim left the settlement, or (live bounds given) shrank off it. */
    private static boolean spotGone(SettlementDTO s, long claimId, String world, int x, int z,
                                    Function<Long, Optional<ClaimInfo>> live) {
        if (!s.hasClaim(claimId)) return true;
        if (live == null) return false;
        Optional<ClaimInfo> c = live.apply(claimId);
        return c.isPresent() && !c.get().contains(world, x, z);
    }

    /**
     * The land check (#2878): a pin whose claim left goes back to automatic; a point of interest whose
     * claim left is removed and its pending lore entry archived. The founder is told.
     *
     * @param live claim id to live bounds, to catch a claim resized off a spot; null skips that check
     * @return the number of changes
     */
    private int landCheck(SettlementDTO s, Function<Long, Optional<ClaimInfo>> live) {
        if (s == null) return 0;
        List<String> notes = new ArrayList<>();
        SettlementPinDTO pin = s.pin();
        if (pin != null && spotGone(s, pin.claimId(), pin.world(), pin.x(), pin.z(), live)) {
            store.clearPin(s.id());
            notes.add("the map pin went back to automatic");
        }
        for (SettlementPoiDTO p : s.pois()) {
            if (!spotGone(s, p.claimId(), p.world(), p.x(), p.z(), live)) continue;
            store.removePoi(p.id());
            boolean archived = hooks.poiRemoved(s, p);
            notes.add("the point of interest " + p.name() + " was removed"
                    + (archived ? " and its pending lore page archived" : ""));
        }
        if (!notes.isEmpty()) {
            hooks.tell(s.founderUuid(), "Land left " + s.name() + ": " + String.join("; ", notes) + ".");
        }
        return notes.size();
    }

    /** The points of interest this settlement may have, by its kind (faction: by member count). */
    public int poiLimit(SettlementDTO s) {
        return settings.get().poiLimit(s.kind(), s.members().size());
    }

    private static SettlementResult founderOnly(Facts f, SettlementDTO s, UUID actor) {
        if (f.staff() || s.founderUuid().equals(actor)) return null;
        return fail(Status.NOT_ALLOWED, "Only the founder of " + s.name() + " or staff can do this.");
    }

    private static SettlementResult notInside(SettlementDTO s) {
        return fail(Status.NOT_A_CLAIM, "Stand inside one of " + s.name() + "'s claims.");
    }

    private static String iconList() {
        return String.join(", ", SettlementIcon.ids());
    }

    @Override
    public CompletableFuture<SettlementResult> setPin(UUID actor, String settlement, String world, int x, int z) {
        return actAt(actor, world, x, z, f -> {
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            SettlementResult no = founderOnly(f, s, actor);
            if (no != null) return no;
            if (!insideClaims(s, f.claim(), world, x, z)) return notInside(s);
            store.setPin(s.id(), world, x, z, f.claim().id());
            return SettlementResult.ok(reload(s.id()), "The map pin of " + s.name() + " is now here.");
        });
    }

    @Override
    public CompletableFuture<SettlementResult> resetPin(UUID actor, String settlement) {
        return act(actor, null, f -> {
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            SettlementResult no = founderOnly(f, s, actor);
            if (no != null) return no;
            if (s.pin() == null) return SettlementResult.ok(s, "The map pin of " + s.name() + " is already automatic.");
            store.clearPin(s.id());
            return SettlementResult.ok(reload(s.id()), "The map pin of " + s.name()
                    + " went back to automatic (the middle of its largest claim). The icon stays.");
        });
    }

    @Override
    public CompletableFuture<SettlementResult> setPinIcon(UUID actor, String settlement, String icon) {
        SettlementIcon i = SettlementIcon.parse(icon);
        if (i == null) return CompletableFuture.completedFuture(fail(Status.INVALID, "Pick an icon: " + iconList() + "."));
        return act(actor, null, f -> {
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            SettlementResult no = founderOnly(f, s, actor);
            if (no != null) return no;
            store.setPinIcon(s.id(), i.id());
            return SettlementResult.ok(reload(s.id()), "The map pin of " + s.name() + " now shows " + i.id() + ".");
        });
    }

    @Override
    public CompletableFuture<SettlementResult> addPoi(UUID actor, String settlement, String name, String icon,
                                                      String world, int x, int z) {
        String n = norm(name);
        if (!SettlementSettings.validName(n)) {
            return CompletableFuture.completedFuture(fail(Status.INVALID,
                    "A point of interest name is 3-32 letters, digits, spaces or hyphens."));
        }
        SettlementIcon i = icon == null || icon.isBlank() ? null : SettlementIcon.parse(icon);
        if (icon != null && !icon.isBlank() && i == null) {
            return CompletableFuture.completedFuture(fail(Status.INVALID, "Pick an icon: " + iconList() + "."));
        }
        return actAt(actor, world, x, z, f -> {
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            SettlementResult no = founderOnly(f, s, actor);
            if (no != null) return no;
            if (!insideClaims(s, f.claim(), world, x, z)) return notInside(s);
            int limit = poiLimit(s);
            if (limit == 0) {
                String k = s.kind().name().toLowerCase();
                return fail(Status.NOT_ALLOWED, ("aeiou".indexOf(k.charAt(0)) >= 0 ? "An " : "A ") + k + " has no points of interest."
                        + " A town has 1, a city 2" + (s.kind() == SettlementKind.FACTION
                                ? "; a faction counts as a town from " + settings.get().townFrom() + " members." : "."));
            }
            if (s.pois().size() >= limit) {
                return fail(Status.NOT_ALLOWED, s.name() + " has all " + limit + " of its points of interest."
                        + " Remove one first: /settlement poi remove <name>.");
            }
            if (s.poi(n).isPresent()) return fail(Status.NAME_TAKEN, s.name() + " already has a point of interest called " + n + ".");
            SettlementPoiDTO poi = store.addPoi(s.id(), n, i == null ? null : i.id(), world, x, z, f.claim().id(),
                    actor, clock.getAsLong());
            String lore = hooks.poiAdded(s, poi, actor);
            if (lore != null) store.setPoiLoreEntryId(poi.id(), lore);
            return SettlementResult.ok(reload(s.id()), "Added the point of interest " + n + " to " + s.name() + "."
                    + (lore != null ? " Its lore page waits for staff approval." : " No lore page was made; please tell staff."));
        });
    }

    @Override
    public CompletableFuture<SettlementResult> removePoi(UUID actor, String settlement, String name) {
        String n = norm(name);
        return act(actor, null, f -> {
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            SettlementResult no = founderOnly(f, s, actor);
            if (no != null) return no;
            SettlementPoiDTO p = s.poi(n).orElse(null);
            if (p == null) return fail(Status.NOT_FOUND, s.name() + " has no point of interest called " + n + ".");
            store.removePoi(p.id());
            boolean archived = hooks.poiRemoved(s, p);
            return SettlementResult.ok(reload(s.id()), "Removed the point of interest " + p.name() + "."
                    + (archived ? " Its pending lore page was archived."
                            : p.loreEntryId() != null ? " An approved lore page stays in the lore." : ""));
        });
    }

    private String inviteLine(SettlementDTO s) {
        return "You are invited to " + s.name() + ". Stand in your claim and type /settlement accept "
                + s.name().replace(' ', '_') + " (open for " + settings.get().inviteDays() + " days).";
    }

    // ── reads ─────────────────────────────────────────────────────────────────

    @Override
    public boolean isAvailable() {
        return claims.isAvailable();
    }

    @Override
    public CompletableFuture<Optional<SettlementDTO>> find(String name) {
        return CompletableFuture.supplyAsync(() -> byName(name), async);
    }

    @Override
    public CompletableFuture<Optional<SettlementDTO>> findByClaim(long claimId) {
        return CompletableFuture.supplyAsync(() -> store.findByClaim(claimId), async);
    }

    @Override
    public CompletableFuture<List<SettlementDTO>> list() {
        return CompletableFuture.supplyAsync(store::list, async);
    }

    @Override
    public CompletableFuture<List<SettlementDTO>> forPlayer(UUID player) {
        return CompletableFuture.supplyAsync(() -> store.listForPlayer(player), async);
    }

    @Override
    public CompletableFuture<List<EstateStewardDTO>> stewards(UUID owner) {
        return CompletableFuture.supplyAsync(() -> store.stewardsOf(owner), async);
    }

    /** Open invites for a player: as the owner, and for every owner they steward. */
    public CompletableFuture<List<SettlementInviteDTO>> invitesFor(UUID player) {
        return CompletableFuture.supplyAsync(() -> {
            long now = clock.getAsLong();
            List<SettlementInviteDTO> out = new ArrayList<>(store.invitesForOwner(player));
            for (EstateStewardDTO st : store.stewardshipsOf(player)) out.addAll(store.invitesForOwner(st.ownerUuid()));
            out.removeIf(i -> i.isExpired(now));
            return out;
        }, async);
    }

    // ── player actions ────────────────────────────────────────────────────────

    @Override
    public CompletableFuture<SettlementResult> create(UUID founder, String name, long claimId) {
        String n = norm(name);
        if (!SettlementSettings.validName(n)) {
            return CompletableFuture.completedFuture(fail(Status.INVALID, "A name is 3-32 letters, digits, spaces or hyphens."));
        }
        return act(founder, claimId, f -> {
            ClaimInfo c = f.claim();
            if (c == null) return fail(Status.NOT_A_CLAIM, "Stand in a claim of your own.");
            if (c.isAdmin() ? !f.staff() : !c.owner().equals(founder)) {
                return fail(Status.NOT_ALLOWED, "You can found a settlement only from a claim you own.");
            }
            if (byName(n).isPresent()) return fail(Status.NAME_TAKEN, "That name is taken.");
            Optional<SettlementDTO> in = store.findByClaim(c.id());
            if (in.isPresent()) return fail(Status.CLAIM_TAKEN, "This claim is already in " + in.get().name() + ".");
            long now = clock.getAsLong();
            SettlementDTO s = store.create(n, SettlementKind.ESTATE, founder,
                    new SettlementClaimDTO(c.id(), c.world(), c.owner(), founder, now), now);
            String lore = hooks.created(s, founder);
            if (lore != null) {
                store.setLoreEntryId(s.id(), lore);
                s = reload(s.id());
            }
            return SettlementResult.ok(s, "Founded " + s.name() + " (estate). Its lore page waits for staff approval.");
        });
    }

    @Override
    public CompletableFuture<SettlementResult> invite(UUID actor, String settlement, UUID owner, Long claimId) {
        return act(actor, claimId, f -> {
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            if (!f.staff() && !s.founderUuid().equals(actor)) return fail(Status.NOT_ALLOWED, "Only the founder or staff can invite.");
            if (owner == null) return fail(Status.INVALID, "Name the claim owner to invite.");
            if (claimId != null) {
                ClaimInfo c = f.claim();
                if (c == null) return fail(Status.NOT_A_CLAIM, "No such claim.");
                if (c.isAdmin()) return fail(Status.INVALID, "Admin claims are added by staff: /settlement admin add.");
                if (!c.owner().equals(owner)) return fail(Status.INVALID, "That claim belongs to someone else.");
                if (store.findByClaim(c.id()).isPresent()) return fail(Status.CLAIM_TAKEN, "That claim is already in a settlement.");
            }
            long now = clock.getAsLong();
            for (SettlementInviteDTO old : store.invitesOf(s.id())) {
                if (old.ownerUuid().equals(owner) && Objects.equals(old.claimId(), claimId)) store.deleteInvite(old.id());
            }
            store.createInvite(s.id(), owner, claimId, actor, now, now + settings.get().inviteDays() * DAY_MS);
            hooks.tell(owner, inviteLine(s));
            return SettlementResult.ok(s, "Invite sent. The owner, or one of their stewards, confirms each claim.");
        });
    }

    @Override
    public CompletableFuture<SettlementResult> accept(UUID actor, String settlement, long claimId) {
        return act(actor, claimId, f -> {
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            ClaimInfo c = f.claim();
            if (c == null) return fail(Status.NOT_A_CLAIM, "Stand in the claim you want to bring.");
            if (c.isAdmin()) return fail(Status.NOT_ALLOWED, "Admin claims are added by staff.");
            UUID owner = c.owner();
            if (!actor.equals(owner) && !store.isSteward(owner, actor)) {
                return fail(Status.NOT_ALLOWED, "Only the claim's owner, or one of their stewards, can bring it in.");
            }
            Optional<SettlementDTO> in = store.findByClaim(c.id());
            if (in.isPresent()) return fail(Status.CLAIM_TAKEN, "This claim is already in " + in.get().name() + ".");
            long now = clock.getAsLong();
            Optional<SettlementInviteDTO> inv = store.invitesForOwner(owner).stream()
                    .filter(i -> i.settlementId() == s.id() && !i.isExpired(now)
                            && (i.claimId() == null || i.claimId() == c.id()))
                    .findFirst();
            if (inv.isEmpty()) return fail(Status.NOT_ALLOWED, "There is no open invite from " + s.name() + " for this claim.");
            store.addClaim(s.id(), new SettlementClaimDTO(c.id(), c.world(), owner, actor, now));
            if (!s.isMember(owner)) store.putMember(s.id(), owner, SettlementRole.MEMBER, now);
            if (inv.get().claimId() != null) store.deleteInvite(inv.get().id());
            SettlementDTO after = autoKind(reload(s.id()));
            hooks.claimAdded(after, c.id());
            if (!actor.equals(owner)) hooks.tell(owner, "Your steward brought claim #" + c.id() + " into " + s.name() + ".");
            return SettlementResult.ok(after, "Claim #" + c.id() + " joined " + after.name() + " ("
                    + after.kind().name().toLowerCase() + ").");
        });
    }

    @Override
    public CompletableFuture<SettlementResult> decline(UUID actor, String settlement) {
        return act(actor, null, f -> {
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            int n = 0;
            for (SettlementInviteDTO i : store.invitesOf(s.id())) {
                if (i.ownerUuid().equals(actor) && store.deleteInvite(i.id())) n++;
            }
            return n == 0 ? fail(Status.NOT_FOUND, "You have no invite from " + s.name() + ".")
                    : SettlementResult.ok(s, "Declined the invite from " + s.name() + ".");
        });
    }

    @Override
    public CompletableFuture<SettlementResult> removeClaim(UUID actor, long claimId) {
        return act(actor, null, f -> {
            SettlementDTO s = store.findByClaim(claimId).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "That claim is not in a settlement.");
            SettlementClaimDTO cl = s.claims().stream().filter(c -> c.claimId() == claimId).findFirst().orElseThrow();
            UUID owner = cl.ownerUuid();
            boolean may = f.staff() || s.founderUuid().equals(actor)
                    || (owner != null && (owner.equals(actor) || store.isSteward(owner, actor)));
            if (!may) return fail(Status.NOT_ALLOWED, "Only the claim's owner, a steward of theirs, the founder or staff can remove it.");
            store.removeClaim(claimId);
            SettlementDTO after = tidy(s.id(), List.of(claimId));
            return SettlementResult.ok(after, "Claim #" + claimId + " left " + s.name() + "."
                    + (after == null ? " It had no claims left and was dissolved." : ""));
        });
    }

    @Override
    public CompletableFuture<SettlementResult> leave(UUID player, String settlement) {
        return act(player, null, f -> {
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            if (!s.isMember(player) && !ownsAny(s, player)) return fail(Status.NOT_FOUND, "You are not in " + s.name() + ".");
            List<Long> removed = new ArrayList<>();
            for (SettlementClaimDTO c : s.claims()) {
                if (player.equals(c.ownerUuid()) && store.removeClaim(c.claimId())) removed.add(c.claimId());
            }
            store.removeMember(s.id(), player);
            String extra = "";
            if (s.founderUuid().equals(player)) {
                Optional<UUID> next = longestMember(reload(s.id()), player, Set.of());
                if (next.isPresent()) {
                    store.setFounder(s.id(), next.get());
                    hooks.founderChanged(reload(s.id()), player);
                    hooks.tell(next.get(), "You are now the founder of " + s.name() + ".");
                    extra = " The longest member is the new founder.";
                }
            }
            SettlementDTO after = tidy(s.id(), removed);
            return SettlementResult.ok(after, "You left " + s.name() + "." + extra
                    + (after == null ? " It had no claims left and was dissolved." : ""));
        });
    }

    @Override
    public CompletableFuture<SettlementResult> transferFounder(UUID actor, String settlement, UUID newFounder) {
        return act(actor, null, f -> {
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            if (!f.staff() && !s.founderUuid().equals(actor)) return fail(Status.NOT_ALLOWED, "Only the founder or staff can hand it over.");
            if (newFounder == null || !s.isMember(newFounder)) return fail(Status.INVALID, "The new founder must be a member.");
            if (s.founderUuid().equals(newFounder)) return fail(Status.INVALID, "They are already the founder.");
            UUID prev = s.founderUuid();
            store.setFounder(s.id(), newFounder);
            SettlementDTO after = reload(s.id());
            hooks.founderChanged(after, prev);
            hooks.tell(newFounder, "You are now the founder of " + s.name() + ".");
            return SettlementResult.ok(after, "The founder of " + s.name() + " changed.");
        });
    }

    @Override
    public CompletableFuture<SettlementResult> addSteward(UUID owner, UUID steward) {
        return act(owner, null, f -> {
            if (steward == null || steward.equals(owner)) return fail(Status.INVALID, "Name another player.");
            store.addSteward(owner, steward, clock.getAsLong());
            hooks.tell(steward, "You are now a steward: you can accept settlement invites and add or remove that player's claims for them.");
            return SettlementResult.ok(null, "Steward added: they can now accept settlement invites and add or remove your claims for you.");
        });
    }

    @Override
    public CompletableFuture<SettlementResult> removeSteward(UUID owner, UUID steward) {
        return act(owner, null, f -> store.removeSteward(owner, steward)
                ? SettlementResult.ok(null, "Steward removed.")
                : fail(Status.NOT_FOUND, "That player is not your steward."));
    }

    // ── staff ─────────────────────────────────────────────────────────────────

    private static SettlementResult notStaff() {
        return fail(Status.NOT_ALLOWED, "Staff only.");
    }

    @Override
    public CompletableFuture<SettlementResult> rename(UUID staff, String settlement, String newName) {
        String n = norm(newName);
        return act(staff, null, f -> {
            if (!f.staff()) return notStaff();
            if (!SettlementSettings.validName(n)) return fail(Status.INVALID, "A name is 3-32 letters, digits, spaces or hyphens.");
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            store.rename(s.id(), n);
            SettlementDTO after = reload(s.id());
            hooks.renamed(after);
            return SettlementResult.ok(after, "Renamed to " + n + ".");
        });
    }

    /**
     * Staff (#2893): make an existing lore entry the settlement's lore page. The settlement marker then
     * carries that page. The caller tags the entry and removes its own map icon.
     */
    public CompletableFuture<SettlementResult> linkLore(UUID staff, String settlement, String loreEntryId) {
        return act(staff, null, f -> {
            if (!f.staff()) return notStaff();
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            store.setLoreEntryId(s.id(), loreEntryId);
            return SettlementResult.ok(reload(s.id()), "Linked.");
        });
    }

    /**
     * Staff (#2893, merge): every settlement whose lore page is {@code fromId} uses {@code intoId} instead.
     * Returns the names of the settlements moved. Runs in the caller's thread (store I/O).
     */
    public java.util.List<String> relinkLore(String fromId, String intoId) {
        java.util.List<String> moved = new java.util.ArrayList<>();
        if (fromId == null || intoId == null || fromId.equals(intoId)) return moved;
        for (SettlementDTO s : store.list()) {
            if (fromId.equals(s.loreEntryId())) {
                store.setLoreEntryId(s.id(), intoId);
                moved.add(s.name());
            }
        }
        return moved;
    }

    /** The settlement by name, for staff tools (#2893). */
    public Optional<SettlementDTO> findByName(String name) {
        return byName(name);
    }

    /** This server's id in the settlement store, as a settlement's lore entry carries it (#2893). */
    public String serverId() {
        return store.serverId();
    }

    @Override
    public CompletableFuture<SettlementResult> dissolve(UUID staff, String settlement) {
        return act(staff, null, f -> {
            if (!f.staff()) return notStaff();
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            for (SettlementPoiDTO p : s.pois()) hooks.poiRemoved(s, p);
            store.delete(s.id());
            hooks.dissolved(s);
            return SettlementResult.ok(null, "Dissolved " + s.name() + ".");
        });
    }

    @Override
    public CompletableFuture<SettlementResult> setKind(UUID staff, String settlement, SettlementKind kind) {
        return act(staff, null, f -> {
            if (!f.staff()) return notStaff();
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            SettlementDTO after;
            if (kind == null) {
                store.setKind(s.id(), s.kind(), false);
                after = autoKind(reload(s.id()));
            } else {
                store.setKind(s.id(), kind, true);
                after = reload(s.id());
            }
            hooks.renamed(after);
            String k = after.kind().name().toLowerCase();
            return SettlementResult.ok(after, s.name() + " is now " + ("aeiou".indexOf(k.charAt(0)) >= 0 ? "an " : "a ") + k
                    + (after.kindLocked() ? " (locked by staff)." : " (follows its size)."));
        });
    }

    @Override
    public CompletableFuture<SettlementResult> adminAddClaim(UUID staff, String settlement, long claimId) {
        return act(staff, claimId, f -> {
            if (!f.staff()) return notStaff();
            SettlementDTO s = byName(settlement).orElse(null);
            if (s == null) return fail(Status.NOT_FOUND, "No settlement called " + norm(settlement) + ".");
            ClaimInfo c = f.claim();
            if (c == null) return fail(Status.NOT_A_CLAIM, "No such top-level claim: #" + claimId + ".");
            Optional<SettlementDTO> in = store.findByClaim(c.id());
            if (in.isPresent()) return fail(Status.CLAIM_TAKEN, "Claim #" + c.id() + " is already in " + in.get().name() + ".");
            long now = clock.getAsLong();
            if (!c.isAdmin()) {
                // A player-owned claim still needs its owner's confirmation (spec 2026-12-27 #3).
                for (SettlementInviteDTO old : store.invitesOf(s.id())) {
                    if (old.ownerUuid().equals(c.owner()) && Objects.equals(old.claimId(), c.id())) store.deleteInvite(old.id());
                }
                store.createInvite(s.id(), c.owner(), c.id(), staff == null ? c.owner() : staff, now,
                        now + settings.get().inviteDays() * DAY_MS);
                hooks.tell(c.owner(), inviteLine(s));
                return SettlementResult.ok(s, "Claim #" + c.id() + " belongs to " + c.ownerName()
                        + ": an invite was sent; it joins when they or a steward confirm.");
            }
            store.addClaim(s.id(), new SettlementClaimDTO(c.id(), c.world(), null, staff, now));
            SettlementDTO after = reload(s.id());
            hooks.claimAdded(after, c.id());
            return SettlementResult.ok(after, "Admin claim #" + c.id() + " joined " + s.name() + ".");
        });
    }

    /**
     * Brings the store in step with the land plugin (see #2721 PR for the edge-case rules):
     * <ul>
     *   <li>a deleted claim leaves; a resized claim keeps its id and stays;</li>
     *   <li>a transferred claim leaves, and its new owner gets an invite for it;</li>
     *   <li>a banned founder hands over to the longest member who is not banned;</li>
     *   <li>members with no claim left (not the founder) leave; 0 claims dissolves;</li>
     *   <li>expired invites are deleted; the automatic kind is applied.</li>
     * </ul>
     */
    @Override
    public CompletableFuture<Integer> reconcile() {
        return CompletableFuture.supplyAsync(store::list, async)
                .thenApplyAsync(all -> {
                    Map<Long, Optional<ClaimInfo>> live = new HashMap<>();
                    Set<UUID> banned = new HashSet<>();
                    boolean available = claims.isAvailable();
                    for (SettlementDTO s : all) {
                        if (available) for (SettlementClaimDTO c : s.claims()) live.put(c.claimId(), claims.claimById(c.claimId()));
                        for (SettlementMemberDTO m : s.members()) if (players.isBanned(m.playerUuid())) banned.add(m.playerUuid());
                    }
                    return new Object[] {all, live, banned, available};
                }, main)
                .thenApplyAsync(x -> {
                    @SuppressWarnings("unchecked") List<SettlementDTO> all = (List<SettlementDTO>) x[0];
                    @SuppressWarnings("unchecked") Map<Long, Optional<ClaimInfo>> live = (Map<Long, Optional<ClaimInfo>>) x[1];
                    @SuppressWarnings("unchecked") Set<UUID> banned = (Set<UUID>) x[2];
                    boolean available = (Boolean) x[3];
                    int changes = 0;
                    synchronized (lock) {
                        try {
                            long now = clock.getAsLong();
                            for (SettlementDTO s : all) {
                                List<Long> removed = new ArrayList<>();
                                if (available) {
                                    for (SettlementClaimDTO c : s.claims()) {
                                        Optional<ClaimInfo> info = live.getOrDefault(c.claimId(), Optional.empty());
                                        if (info.isEmpty()) {
                                            if (store.removeClaim(c.claimId())) removed.add(c.claimId());
                                        } else if (!Objects.equals(info.get().owner(), c.ownerUuid())) {
                                            if (store.removeClaim(c.claimId())) removed.add(c.claimId());
                                            UUID newOwner = info.get().owner();
                                            if (newOwner != null) {
                                                store.createInvite(s.id(), newOwner, c.claimId(), s.founderUuid(), now,
                                                        now + settings.get().inviteDays() * DAY_MS);
                                                hooks.tell(newOwner, inviteLine(s));
                                            }
                                        }
                                    }
                                }
                                int before = s.members().size();
                                // Claims first, then members without a claim, then succession, so a
                                // successor is someone who still holds land here.
                                SettlementDTO after = tidy(s.id(), removed);
                                changes += removed.size();
                                if (after == null) {
                                    changes++;
                                    continue;
                                }
                                if (after.members().size() != before || after.kind() != s.kind()) changes++;
                                if (available) {
                                    // #2878: a claim resized off the pin or a point of interest
                                    int moved = landCheck(after, id -> live.getOrDefault(id, Optional.empty()));
                                    if (moved > 0) {
                                        changes += moved;
                                        after = reload(after.id());
                                    }
                                }
                                if (banned.contains(after.founderUuid())) {
                                    Optional<UUID> next = longestMember(after, after.founderUuid(), banned);
                                    if (next.isPresent()) {
                                        store.setFounder(after.id(), next.get());
                                        hooks.founderChanged(reload(after.id()), after.founderUuid());
                                        hooks.tell(next.get(), "You are now the founder of " + after.name() + ".");
                                        changes++;
                                    }
                                }
                            }
                            changes += store.deleteExpiredInvites(now);
                        } catch (RuntimeException e) {
                            warn.accept("Settlement reconcile failed: " + e.getMessage());
                        }
                    }
                    if (changes > 0) hooks.changed();
                    return changes;
                }, async);
    }
}
