package org.fourz.RVNKLore.util;

import org.fourz.RVNKLore.data.repository.SubmitterRepair;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** #2114: submitter_uuid holds a player's UUID, the nil UUID for the server, or a non-player author's text. */
class SubmitterTest {

    static final UUID WIZ = UUID.fromString("94c37976-5134-40b0-9e03-722ae6664fea");
    static final UUID DUCK = UUID.fromString("28fc0be8-1afb-4b2f-8557-bc28655a8b06");

    @AfterEach
    void reset() {
        Submitter.setNameLookup(null);
    }

    @Test
    void displayResolvesTheCurrentName() {
        Submitter.setNameLookup(id -> id.equals(WIZ) ? "wizardofire" : null);
        assertEquals("wizardofire", Submitter.display(WIZ.toString()));
        assertEquals("28fc0be8", Submitter.display(DUCK.toString()), "unknown player: short form, never 36 characters");
        assertEquals("Server", Submitter.display(Submitter.SYSTEM));
        assertEquals("Server", Submitter.display("Server"), "old rows");
        assertEquals("The Hat", Submitter.display("The Hat"), "an in-story author is shown as written");
        assertEquals("rest-mint", Submitter.display("rest-mint"));
        assertNull(Submitter.display(null));
        assertNull(Submitter.display(" "));
    }

    @Test
    void displayWithoutAServerNeverThrows() {
        assertEquals("94c37976", Submitter.display(WIZ.toString()));
    }

    @Test
    void ownerMatchesByUuidOrAnOldName() {
        assertTrue(Submitter.isPlayer(WIZ.toString(), WIZ, "wizardofire"));
        assertTrue(Submitter.isPlayer("WizardOfire", WIZ, "wizardofire"));
        assertFalse(Submitter.isPlayer(DUCK.toString(), WIZ, "wizardofire"));
        assertFalse(Submitter.isPlayer(Submitter.SYSTEM, WIZ, "wizardofire"));
        assertEquals(Submitter.SYSTEM, Submitter.of(null));
        assertTrue(Submitter.player(Submitter.SYSTEM).isEmpty(), "the nil UUID is not a player");
    }

    @Test
    void repairPlan() {
        Map<String, Set<UUID>> players = new HashMap<>();
        SubmitterRepair.addPlayer(players, WIZ, "wizardofire", null);
        SubmitterRepair.addPlayer(players, DUCK, "superduck23", "oldduck");
        SubmitterRepair.addPlayer(players, UUID.randomUUID(), "Twin", null);
        SubmitterRepair.addPlayer(players, UUID.randomUUID(), "twin", null);

        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("Server", 106);
        counts.put("The Hat", 5);
        counts.put(WIZ.toString(), 3);
        counts.put("wizardofire", 2);
        counts.put("oldduck", 1);
        counts.put("Lenore", 2);
        counts.put("twin", 1);
        counts.put(Submitter.SYSTEM, 4);

        var plan = SubmitterRepair.plan(counts, players);
        assertEquals(7, plan.uuidRows());
        assertEquals(109, plan.changedRows());
        assertEquals(8, plan.keptRows());
        assertEquals(new SubmitterRepair.Change("Server", Submitter.SYSTEM, 106, "server"), plan.changes().get(0));
        assertTrue(plan.changes().contains(new SubmitterRepair.Change("wizardofire", WIZ.toString(), 2, "player")));
        assertTrue(plan.changes().contains(new SubmitterRepair.Change("oldduck", DUCK.toString(), 1, "player")), "an earlier name maps too");
        assertTrue(plan.kept().contains(new SubmitterRepair.Kept("The Hat", 5, "author text")));
        assertTrue(plan.kept().contains(new SubmitterRepair.Kept("Lenore", 2, "no player with this name")));
        assertTrue(plan.kept().contains(new SubmitterRepair.Kept("twin", 1, "2 players had this name")));
    }

    @Test
    void repairOfARepairedTableChangesNothing() {
        Map<String, Integer> counts = Map.of(Submitter.SYSTEM, 106, WIZ.toString(), 2, "The Hat", 5);
        var plan = SubmitterRepair.plan(counts, Map.of("wizardofire", Set.of(WIZ)));
        assertTrue(plan.changes().isEmpty());
    }
}
