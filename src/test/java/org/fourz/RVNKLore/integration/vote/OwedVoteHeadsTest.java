package org.fourz.RVNKLore.integration.vote;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** #2605: heads owed to offline voters, given on next join. */
class OwedVoteHeadsTest {

    private final UUID a = UUID.fromString("00000000-0000-0000-0000-00000000000a");

    @Test
    void addsAndTakesAll() {
        OwedVoteHeads o = new OwedVoteHeads();
        o.add(a, 1);
        o.add(a, 2);
        assertEquals(3, o.take(a, OwedVoteHeads.MAX_PER_JOIN));
        assertEquals(0, o.get(a));
        assertEquals(0, o.take(a, 10));
    }

    @Test
    void takeCapsAndKeepsRemainder() {
        OwedVoteHeads o = new OwedVoteHeads();
        o.add(a, 13);
        assertEquals(10, o.take(a, 10));
        assertEquals(3, o.get(a));
    }

    @Test
    void ignoresBadInput() {
        OwedVoteHeads o = new OwedVoteHeads();
        o.add(null, 1);
        o.add(a, 0);
        o.add(a, -2);
        assertEquals(0, o.get(a));
    }

    @Test
    void roundTripsAndSkipsBadEntries() {
        OwedVoteHeads o = new OwedVoteHeads();
        o.add(a, 2);
        Map<String, Object> raw = new LinkedHashMap<>(o.toMap());
        raw.put("not-a-uuid", 4);
        raw.put(UUID.randomUUID().toString(), 0);
        raw.put(UUID.randomUUID().toString(), "x");
        OwedVoteHeads back = new OwedVoteHeads();
        assertEquals(3, back.loadFrom(raw));
        assertEquals(2, back.get(a));
    }
}
