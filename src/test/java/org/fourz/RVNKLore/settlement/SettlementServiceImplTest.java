package org.fourz.RVNKLore.settlement;

import org.bukkit.Location;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;
import org.fourz.rvnkcore.api.settlement.SettlementKind;
import org.fourz.rvnkcore.api.settlement.SettlementResult;
import org.fourz.rvnkcore.api.settlement.SettlementResult.Status;
import org.fourz.rvnkcore.api.settlement.SettlementRole;
import org.fourz.rvnkcore.database.connection.ConnectionProvider;
import org.fourz.rvnkcore.database.repository.SettlementRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.*;

/** #2722: the settlement rules, on RVNKCore's real store (SQLite) with a fake land plugin. */
class SettlementServiceImplTest {

    private Path file;
    private SettlementRepository store;
    private SettlementServiceImpl svc;
    private final Map<Long, ClaimInfo> land = new HashMap<>();
    private final Set<UUID> staff = new HashSet<>();
    private final Set<UUID> banned = new HashSet<>();
    private final List<String> events = new ArrayList<>();
    private long now = 1_000L;

    private final UUID ann = UUID.randomUUID(), bob = UUID.randomUUID(), cat = UUID.randomUUID(),
            dan = UUID.randomUUID(), mod = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        file = Files.createTempFile("settle", ".db");
        store = new SettlementRepository(new ConnectionProvider() {
            @Override public Connection getConnection() throws SQLException {
                return DriverManager.getConnection("jdbc:sqlite:" + file);
            }
            @Override public boolean isValid() { return true; }
            @Override public String getDatabaseType() { return "SQLite"; }
            @Override public void close() { }
        }, "test");
        store.ensureSchema();
        staff.add(mod);
        ClaimSource claims = new ClaimSource() {
            @Override public boolean isAvailable() { return true; }
            @Override public Optional<ClaimInfo> topClaimAt(Location l) { return Optional.empty(); }
            @Override public Optional<ClaimInfo> claimById(long id) { return Optional.ofNullable(land.get(id)); }
            @Override public List<ClaimInfo> topClaims() { return new ArrayList<>(land.values()); }
        };
        PlayerChecks players = new PlayerChecks() {
            @Override public boolean isStaff(UUID a) { return a == null || staff.contains(a); }
            @Override public boolean isBanned(UUID p) { return banned.contains(p); }
        };
        SettlementHooks hooks = new SettlementHooks() {
            @Override public String created(SettlementDTO s, UUID f) { events.add("created " + s.name()); return "lore-" + s.id(); }
            @Override public void claimAdded(SettlementDTO s, long c) { events.add("added " + c); }
            @Override public void claimRemoved(SettlementDTO s, long c) { events.add("removed " + c); }
            @Override public void founderChanged(SettlementDTO s, UUID p) { events.add("founder " + s.founderUuid()); }
            @Override public void dissolved(SettlementDTO s) { events.add("dissolved " + s.name()); }
            @Override public void tell(UUID p, String m) { events.add("tell " + p + " " + m); }
        };
        Executor direct = Runnable::run;
        svc = new SettlementServiceImpl(store, claims, players, hooks, SettlementSettings::defaults, direct, direct,
                () -> now, m -> { throw new AssertionError(m); });
        claim(1, ann); claim(2, bob); claim(3, cat); claim(4, ann); claim(5, dan);
        land.put(9L, new ClaimInfo(9, "world", null, "an administrator", 0, 0, 10, 10));
    }

    @AfterEach
    void tearDown() throws Exception {
        Files.deleteIfExists(file);
    }

    private void claim(long id, UUID owner) {
        land.put(id, new ClaimInfo(id, "world", owner, "p" + id, (int) id * 100, 0, (int) id * 100 + 20, 20));
    }

    private SettlementResult r(java.util.concurrent.CompletableFuture<SettlementResult> f) {
        now += 10;
        return f.join();
    }

    private SettlementDTO s(String name) {
        return store.findByName(name).orElse(null);
    }

    private void join(String name, UUID owner, long claimId) {
        assertTrue(r(svc.invite(ann, name, owner, null)).ok());
        assertTrue(r(svc.accept(owner, name, claimId)).ok());
    }

    @Test
    @DisplayName("create: from your own claim only; name and claim are unique; a pending lore page is linked")
    void create() {
        assertEquals(Status.INVALID, r(svc.create(ann, "x", 1)).status());
        assertEquals(Status.NOT_ALLOWED, r(svc.create(ann, "Bobtown", 2)).status());
        assertEquals(Status.NOT_ALLOWED, r(svc.create(ann, "Adminton", 9)).status(), "admin claim needs staff");
        SettlementResult ok = r(svc.create(ann, "Willis_Landing", 1));
        assertTrue(ok.ok(), ok.message());
        SettlementDTO w = s("willis landing");
        assertEquals(SettlementKind.ESTATE, w.kind());
        assertEquals("lore-" + w.id(), w.loreEntryId());
        assertEquals(Status.NAME_TAKEN, r(svc.create(ann, "Willis Landing", 4)).status());
        assertEquals(Status.CLAIM_TAKEN, r(svc.create(ann, "Other", 1)).status());
        assertTrue(r(svc.create(mod, "Adminton", 9)).ok(), "staff may found from an admin claim");
    }

    @Test
    @DisplayName("join: an invite and the owner's confirmation; the kind grows with members")
    void joinAndKind() {
        r(svc.create(ann, "Dape Cove", 1));
        assertEquals(Status.NOT_ALLOWED, r(svc.accept(bob, "Dape Cove", 2)).status(), "no invite yet");
        assertEquals(Status.NOT_ALLOWED, r(svc.invite(bob, "Dape Cove", cat, null)).status(), "only the founder invites");
        join("Dape Cove", bob, 2);
        assertEquals(SettlementKind.VILLAGE, s("Dape Cove").kind());
        assertTrue(events.contains("added 2"));
        assertEquals(Status.NOT_ALLOWED, r(svc.accept(bob, "Dape Cove", 3)).status(), "bob cannot bring cat's claim");
        join("Dape Cove", cat, 3);
        join("Dape Cove", dan, 5);
        claim(6, mod);
        join("Dape Cove", mod, 6);
        assertEquals(5, s("Dape Cove").members().size());
        assertEquals(SettlementKind.TOWN, s("Dape Cove").kind());
    }

    @Test
    @DisplayName("stewards: a steward accepts an invite for the owner; others cannot")
    void stewards() {
        r(svc.create(ann, "Bankrekka", 1));
        assertTrue(r(svc.invite(ann, "Bankrekka", bob, 2L)).ok());
        assertEquals(Status.NOT_ALLOWED, r(svc.accept(cat, "Bankrekka", 2)).status());
        assertTrue(r(svc.addSteward(bob, cat)).ok());
        SettlementResult ok = r(svc.accept(cat, "Bankrekka", 2));
        assertTrue(ok.ok(), ok.message());
        assertTrue(s("Bankrekka").isMember(bob), "the owner is the member, not the steward");
        assertFalse(s("Bankrekka").isMember(cat));
        assertTrue(r(svc.removeClaim(cat, 2)).ok(), "a steward may also remove the owner's claim");
        assertFalse(s("Bankrekka").isMember(bob));
        assertEquals(Status.INVALID, r(svc.addSteward(bob, bob)).status());
    }

    @Test
    @DisplayName("leave and remove: the founder hands over to the longest member; 0 claims dissolves")
    void succession() {
        r(svc.create(ann, "Petra", 1));
        join("Petra", bob, 2);
        join("Petra", cat, 3);
        assertEquals(Status.NOT_ALLOWED, r(svc.removeClaim(dan, 2)).status());
        assertTrue(r(svc.leave(ann, "Petra")).ok());
        SettlementDTO p = s("Petra");
        assertEquals(bob, p.founderUuid(), "bob joined before cat");
        assertEquals(1, p.members().stream().filter(m -> m.role() == SettlementRole.FOUNDER).count());
        assertTrue(r(svc.transferFounder(bob, "Petra", cat)).ok());
        assertEquals(Status.INVALID, r(svc.transferFounder(cat, "Petra", dan)).status(), "dan is no member");
        assertTrue(r(svc.removeClaim(cat, 2)).ok());
        SettlementResult last = r(svc.removeClaim(cat, 3));
        assertTrue(last.ok());
        assertNull(s("Petra"));
        assertTrue(events.contains("dissolved Petra"));
    }

    @Test
    @DisplayName("reconcile: deleted claim leaves, transferred claim leaves and invites the new owner, banned founder hands over")
    void reconcile() {
        r(svc.create(ann, "Willow", 1));
        join("Willow", bob, 2);
        join("Willow", cat, 3);
        land.remove(2L);                       // bob's claim deleted in GP
        claim(3, dan);                         // cat's claim transferred to dan
        banned.add(ann);                       // the founder was banned
        int n = svc.reconcile().join();
        assertTrue(n >= 3, "changes " + n);
        SettlementDTO w = s("Willow");
        assertFalse(w.hasClaim(2));
        assertFalse(w.hasClaim(3));
        assertFalse(w.isMember(bob));
        assertFalse(w.isMember(cat));
        assertTrue(store.invitesForOwner(dan).stream().anyMatch(i -> i.claimId() != null && i.claimId() == 3));
        assertTrue(w.hasClaim(1), "the banned founder's claim stays until staff remove it");
        assertEquals(ann, w.founderUuid(), "no member left to hand over to");
        assertEquals(0, svc.reconcile().join(), "a second run changes nothing");
        land.remove(1L);
        svc.reconcile().join();
        assertNull(s("Willow"), "0 claims dissolves");
    }

    @Test
    @DisplayName("reconcile: a banned founder hands over to the longest member who is not banned")
    void bannedFounder() {
        r(svc.create(ann, "Ravenhold", 1));
        join("Ravenhold", bob, 2);
        join("Ravenhold", cat, 3);
        banned.add(ann);
        banned.add(bob);
        svc.reconcile().join();
        assertEquals(cat, s("Ravenhold").founderUuid());
    }

    @Test
    @DisplayName("staff: admin claims join directly, player claims get an invite; kind lock and auto")
    void staffTools() {
        r(svc.create(ann, "Hub", 1));
        assertEquals(Status.NOT_ALLOWED, r(svc.adminAddClaim(ann, "Hub", 9)).status());
        assertTrue(r(svc.adminAddClaim(mod, "Hub", 9)).ok());
        assertTrue(s("Hub").hasClaim(9));
        SettlementResult inv = r(svc.adminAddClaim(mod, "Hub", 2));
        assertTrue(inv.ok());
        assertFalse(s("Hub").hasClaim(2), "a player claim waits for its owner");
        assertTrue(r(svc.accept(bob, "Hub", 2)).ok());
        assertTrue(r(svc.setKind(mod, "Hub", SettlementKind.FACTION)).ok());
        assertEquals(SettlementKind.FACTION, s("Hub").kind());
        assertTrue(s("Hub").kindLocked());
        join("Hub", cat, 3);
        assertEquals(SettlementKind.FACTION, s("Hub").kind(), "a locked kind does not follow size");
        assertTrue(r(svc.setKind(mod, "Hub", null)).ok());
        assertEquals(SettlementKind.VILLAGE, s("Hub").kind());
        assertEquals(Status.NOT_ALLOWED, r(svc.setKind(ann, "Hub", SettlementKind.CITY)).status());
        assertTrue(r(svc.rename(mod, "Hub", "Hub Town")).ok());
        assertNotNull(s("hub town"));
        assertTrue(r(svc.dissolve(mod, "Hub_Town")).ok());
        assertNull(s("Hub Town"));
    }
}
