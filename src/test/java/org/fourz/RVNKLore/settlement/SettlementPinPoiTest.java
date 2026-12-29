package org.fourz.RVNKLore.settlement;

import org.bukkit.Location;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;
import org.fourz.rvnkcore.api.settlement.SettlementKind;
import org.fourz.rvnkcore.api.settlement.SettlementPoiDTO;
import org.fourz.rvnkcore.api.settlement.SettlementResult;
import org.fourz.rvnkcore.api.settlement.SettlementResult.Status;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #2878: map pin, icon and points of interest, on RVNKCore's real store (SQLite) with a fake land
 * plugin and fake lore hooks. Claim n is at x n*100..n*100+20, z 0..20 in "world".
 */
class SettlementPinPoiTest {

    private Path file;
    private SettlementRepository store;
    private SettlementServiceImpl svc;
    private final Map<Long, ClaimInfo> land = new HashMap<>();
    private final Set<UUID> staff = new HashSet<>();
    /** Lore entries the fake hooks made: id to approved. */
    private final Map<String, Boolean> lore = new HashMap<>();
    private final List<String> archived = new ArrayList<>();
    private final List<String> told = new ArrayList<>();
    private long now = 1_000L;

    private final UUID ann = UUID.randomUUID(), bob = UUID.randomUUID(), cat = UUID.randomUUID(), mod = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        file = Files.createTempFile("settle-pins", ".db");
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
            @Override public boolean isBanned(UUID p) { return false; }
        };
        SettlementHooks hooks = new SettlementHooks() {
            @Override public String created(SettlementDTO s, UUID f) { return "city-" + s.id(); }
            @Override public String poiAdded(SettlementDTO s, SettlementPoiDTO p, UUID actor) {
                String id = "landmark-" + p.id();
                lore.put(id, false);
                return id;
            }
            @Override public boolean poiRemoved(SettlementDTO s, SettlementPoiDTO p) {
                if (p.loreEntryId() == null || Boolean.TRUE.equals(lore.get(p.loreEntryId()))) return false;
                lore.remove(p.loreEntryId());
                archived.add(p.loreEntryId());
                return true;
            }
            @Override public void tell(UUID p, String m) { told.add(p + " " + m); }
        };
        Executor direct = Runnable::run;
        svc = new SettlementServiceImpl(store, claims, players, hooks, SettlementSettings::defaults, direct, direct,
                () -> now, m -> { throw new AssertionError(m); });
        claim(1, ann); claim(2, bob); claim(3, cat); claim(4, ann);
        assertTrue(r(svc.create(ann, "Willis_Landing", 1)).ok());
        assertTrue(r(svc.invite(ann, "Willis Landing", ann, 4L)).ok());
        assertTrue(r(svc.accept(ann, "Willis Landing", 4)).ok());
        assertTrue(r(svc.create(bob, "Oakvale", 2)).ok());
    }

    @AfterEach
    void tearDown() throws Exception {
        Files.deleteIfExists(file);
    }

    private void claim(long id, UUID owner) {
        land.put(id, new ClaimInfo(id, "world", owner, "p" + id, (int) id * 100, 0, (int) id * 100 + 20, 20));
    }

    private SettlementResult r(CompletableFuture<SettlementResult> f) {
        now += 10;
        return f.join();
    }

    private SettlementDTO w() {
        return store.findByName("Willis Landing").orElseThrow();
    }

    private void lockKind(SettlementKind k) {
        assertTrue(r(svc.setKind(mod, "Willis Landing", k)).ok());
    }

    // ── the inside-claims check ──

    @Test
    @DisplayName("pin: only inside the settlement's own claims, by the founder or staff")
    void pinInsideClaims() {
        assertEquals(Status.NOT_A_CLAIM, r(svc.setPin(ann, "Willis Landing", "world", 50, 5)).status(), "wild land");
        assertEquals(Status.NOT_A_CLAIM, r(svc.setPin(ann, "Willis Landing", "world", 205, 5)).status(), "Oakvale's claim");
        assertEquals(Status.NOT_A_CLAIM, r(svc.setPin(ann, "Willis Landing", "nether", 105, 5)).status(), "other world");
        assertEquals(Status.NOT_A_CLAIM, r(svc.setPin(ann, "Willis Landing", "world", 305, 5)).status(), "cat's claim, in no settlement");
        assertEquals(Status.NOT_ALLOWED, r(svc.setPin(bob, "Willis Landing", "world", 105, 5)).status(), "not the founder");
        SettlementResult ok = r(svc.setPin(ann, "Willis Landing", "world", 410, 20));
        assertTrue(ok.ok(), ok.message());
        assertEquals(4, w().pin().claimId(), "the claim the spot is in");
        assertEquals(410, w().pin().x());
        assertTrue(r(svc.setPin(mod, "Willis Landing", "world", 100, 0)).ok(), "staff, on the corner block");
        assertEquals(1, w().pin().claimId());
        assertTrue(SettlementServiceImpl.insideClaims(w(), land.get(1L), "world", 120, 20));
        assertFalse(SettlementServiceImpl.insideClaims(w(), land.get(1L), "world", 121, 20), "one past the edge");
        assertFalse(SettlementServiceImpl.insideClaims(w(), null, "world", 110, 10));
    }

    @Test
    @DisplayName("pin icon: one of the 12; reset goes back to automatic and keeps the icon")
    void pinIconAndReset() {
        assertEquals(Status.INVALID, r(svc.setPinIcon(ann, "Willis Landing", "castle")).status());
        assertEquals(Status.NOT_ALLOWED, r(svc.setPinIcon(bob, "Willis Landing", "tower")).status());
        assertTrue(r(svc.setPinIcon(ann, "Willis Landing", "LIGHTHOUSE")).ok());
        assertEquals("lighthouse", w().pinIcon());
        assertTrue(r(svc.setPin(ann, "Willis Landing", "world", 110, 10)).ok());
        assertTrue(r(svc.resetPin(ann, "Willis Landing")).ok());
        assertNull(w().pin());
        assertEquals("lighthouse", w().effectivePinIcon());
        assertTrue(r(svc.resetPin(ann, "Willis Landing")).ok(), "already automatic is fine");
        assertEquals(12, SettlementCommand.tab(new String[] {"pin", "icon", ""}, false).size(), "tab lists the 12 icons");
        assertEquals(List.of("bank", "bighouse", "beer").stream().sorted().toList(),
                SettlementCommand.tab(new String[] {"pin", "icon", "b"}, false).stream().sorted().toList());
        assertEquals(12, SettlementCommand.tab(new String[] {"poi", "add", "Mill", ""}, false).size());
        assertEquals(12, SettlementCommand.tab(new String[] {"admin", "pin", "Willis_Landing", "icon", ""}, true).size());
        assertEquals(12, SettlementCommand.tab(new String[] {"admin", "poi", "Willis_Landing", "add", "Mill", ""}, true).size());
        assertTrue(SettlementCommand.tab(new String[] {"admin", "pin", "x", "icon", ""}, false).isEmpty(), "admin is staff only");
    }

    // ── the limit by kind ──

    @Test
    @DisplayName("limit: estate 0, village 0, town 1, city 2; a faction follows its member count")
    void limitByKind() {
        SettlementSettings c = SettlementSettings.defaults();
        assertEquals(0, c.poiLimit(SettlementKind.ESTATE, 1));
        assertEquals(0, c.poiLimit(SettlementKind.VILLAGE, 4));
        assertEquals(1, c.poiLimit(SettlementKind.TOWN, 5));
        assertEquals(2, c.poiLimit(SettlementKind.CITY, 10));
        assertEquals(0, c.poiLimit(SettlementKind.FACTION, 4));
        assertEquals(1, c.poiLimit(SettlementKind.FACTION, 5));
        assertEquals(2, c.poiLimit(SettlementKind.FACTION, 10));

        assertEquals(Status.NOT_ALLOWED, r(svc.addPoi(ann, "Willis Landing", "Old Mill", null, "world", 110, 10)).status(), "estate");
        lockKind(SettlementKind.TOWN);
        assertTrue(r(svc.addPoi(ann, "Willis Landing", "Old_Mill", "factory", "world", 110, 10)).ok());
        SettlementResult full = r(svc.addPoi(ann, "Willis Landing", "Harbour", null, "world", 410, 10));
        assertEquals(Status.NOT_ALLOWED, full.status(), full.message());
        lockKind(SettlementKind.CITY);
        assertTrue(r(svc.addPoi(ann, "Willis Landing", "Harbour", "anchor", "world", 410, 10)).ok());
        assertEquals(Status.NOT_ALLOWED, r(svc.addPoi(ann, "Willis Landing", "Third", null, "world", 111, 11)).status());
        lockKind(SettlementKind.FACTION);
        assertEquals(Status.NOT_ALLOWED, r(svc.addPoi(mod, "Willis Landing", "Third", null, "world", 111, 11)).status(),
                "a one-member faction has 0, staff too");
        assertEquals(2, w().pois().size(), "a lower limit keeps the points that exist");
    }

    @Test
    @DisplayName("points of interest: name 3-32 and unique in the settlement; icon one of the 12; inside the claims; founder or staff")
    void poiRules() {
        lockKind(SettlementKind.CITY);
        assertEquals(Status.INVALID, r(svc.addPoi(ann, "Willis Landing", "ab", null, "world", 110, 10)).status());
        assertEquals(Status.INVALID, r(svc.addPoi(ann, "Willis Landing", "x".repeat(33), null, "world", 110, 10)).status());
        assertEquals(Status.INVALID, r(svc.addPoi(ann, "Willis Landing", "Mill", "castle", "world", 110, 10)).status());
        assertEquals(Status.NOT_A_CLAIM, r(svc.addPoi(ann, "Willis Landing", "Mill", null, "world", 205, 10)).status());
        assertEquals(Status.NOT_ALLOWED, r(svc.addPoi(bob, "Willis Landing", "Mill", null, "world", 110, 10)).status());
        assertTrue(r(svc.addPoi(ann, "Willis Landing", "Mill", null, "world", 110, 10)).ok());
        assertEquals(Status.NAME_TAKEN, r(svc.addPoi(ann, "Willis Landing", "MILL", null, "world", 111, 10)).status());
        assertTrue(r(svc.addPoi(mod, "Willis Landing", "Dock", "anchor", "world", 415, 15)).ok(), "staff");
        SettlementPoiDTO mill = w().poi("mill").orElseThrow();
        assertNull(mill.icon(), "no icon chosen: the default");
        assertEquals(1, mill.claimId());
        assertEquals(4, w().poi("Dock").orElseThrow().claimId());
        assertEquals(Status.NOT_FOUND, r(svc.removePoi(ann, "Willis Landing", "Nothing")).status());
        assertEquals(Status.NOT_ALLOWED, r(svc.removePoi(bob, "Willis Landing", "Mill")).status());
    }

    // ── the point of interest -> lore entry lifecycle ──

    @Test
    @DisplayName("lore: adding makes a pending LANDMARK entry; removing archives it while pending, keeps it once approved")
    void loreLifecycle() {
        lockKind(SettlementKind.CITY);
        assertTrue(r(svc.addPoi(ann, "Willis Landing", "Mill", null, "world", 110, 10)).ok());
        assertTrue(r(svc.addPoi(ann, "Willis Landing", "Dock", null, "world", 410, 10)).ok());
        SettlementPoiDTO mill = w().poi("Mill").orElseThrow();
        SettlementPoiDTO dock = w().poi("Dock").orElseThrow();
        assertEquals("landmark-" + mill.id(), mill.loreEntryId());
        assertEquals(Boolean.FALSE, lore.get(mill.loreEntryId()), "pending");

        SettlementResult gone = r(svc.removePoi(ann, "Willis Landing", "Mill"));
        assertTrue(gone.ok());
        assertTrue(gone.message().contains("archived"), gone.message());
        assertEquals(List.of(mill.loreEntryId()), archived);

        lore.put(dock.loreEntryId(), true); // staff approved it
        SettlementResult kept = r(svc.removePoi(ann, "Willis Landing", "Dock"));
        assertTrue(kept.ok());
        assertTrue(kept.message().contains("stays"), kept.message());
        assertTrue(lore.containsKey(dock.loreEntryId()), "an approved entry stays in the lore");
        assertTrue(w().pois().isEmpty());
    }

    // ── the land check when a claim leaves ──

    @Test
    @DisplayName("claim leaves: a pin in it goes back to automatic, a point of interest in it is removed and archived, the founder is told")
    void claimLeaves() {
        lockKind(SettlementKind.CITY);
        assertTrue(r(svc.setPin(ann, "Willis Landing", "world", 410, 10)).ok());
        assertTrue(r(svc.addPoi(ann, "Willis Landing", "Dock", null, "world", 415, 15)).ok());
        assertTrue(r(svc.addPoi(ann, "Willis Landing", "Mill", null, "world", 110, 10)).ok());
        String dockLore = w().poi("Dock").orElseThrow().loreEntryId();
        told.clear();

        assertTrue(r(svc.removeClaim(ann, 4)).ok());
        SettlementDTO after = w();
        assertNull(after.pin(), "pin back to automatic");
        assertEquals(List.of("Mill"), after.pois().stream().map(SettlementPoiDTO::name).toList());
        assertEquals(List.of(dockLore), archived);
        assertTrue(told.stream().anyMatch(t -> t.startsWith(ann.toString()) && t.contains("map pin") && t.contains("Dock")), told.toString());
    }

    @Test
    @DisplayName("reconcile: a deleted claim and a claim resized off a spot both release it; the last claim dissolves and archives")
    void reconcileAndDissolve() {
        lockKind(SettlementKind.CITY);
        assertTrue(r(svc.setPin(ann, "Willis Landing", "world", 118, 18)).ok());
        assertTrue(r(svc.addPoi(ann, "Willis Landing", "Mill", null, "world", 102, 2)).ok());
        assertTrue(r(svc.addPoi(ann, "Willis Landing", "Dock", null, "world", 410, 10)).ok());
        // claim 1 shrinks to x 100..110, z 0..10: the pin at (118, 18) is off it, the Mill at (102, 2) still on it
        land.put(1L, new ClaimInfo(1, "world", ann, "p1", 100, 0, 110, 10));
        // claim 4 is deleted in the land plugin
        land.remove(4L);
        told.clear();
        assertTrue(svc.reconcile().join() >= 2, "a claim left and a pin moved");
        SettlementDTO after = w();
        assertNull(after.pin());
        assertEquals(List.of("Mill"), after.pois().stream().map(SettlementPoiDTO::name).toList());
        assertEquals(1, archived.size());
        assertFalse(told.isEmpty());

        archived.clear();
        assertTrue(r(svc.dissolve(mod, "Willis Landing")).ok());
        assertEquals(1, archived.size(), "dissolving archives the pending entries of its points of interest");
    }

    @Test
    @DisplayName("leave: the founder's claims go, the successor's settlement keeps only spots on its claims")
    void founderLeaves() {
        assertTrue(r(svc.invite(ann, "Willis Landing", cat, 3L)).ok());
        assertTrue(r(svc.accept(cat, "Willis Landing", 3)).ok());
        lockKind(SettlementKind.CITY);
        assertTrue(r(svc.addPoi(ann, "Willis Landing", "Mill", null, "world", 110, 10)).ok());
        assertTrue(r(svc.addPoi(ann, "Willis Landing", "Forge", null, "world", 310, 10)).ok());
        assertTrue(r(svc.setPin(ann, "Willis Landing", "world", 310, 10)).ok());
        assertTrue(r(svc.leave(ann, "Willis Landing")).ok());
        SettlementDTO after = w();
        assertEquals(cat, after.founderUuid());
        assertEquals(List.of("Forge"), after.pois().stream().map(SettlementPoiDTO::name).toList());
        assertNotNull(after.pin(), "the pin was on cat's claim");
    }
}
