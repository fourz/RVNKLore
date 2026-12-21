package org.fourz.RVNKLore.wings;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WingsTiersTest {

    @Test
    void ladderIsSixTimesBelowVanillaAtTierOne() {
        assertEquals(72, WingsTiers.maxDurability(1));
        assertEquals(432, WingsTiers.maxDurability(5));
        assertEquals(WingsTiers.VANILLA_MAX_DURABILITY, WingsTiers.maxDurability(1) * 6);
        assertEquals(72, WingsTiers.maxDurability(0), "clamped");
        assertEquals("IV", WingsTiers.roman(4));
    }

    @Test
    void upgradeCosts() {
        assertEquals(10, WingsTiers.upgradeCost(1));
        assertEquals(20, WingsTiers.upgradeCost(2));
        assertEquals(35, WingsTiers.upgradeCost(3));
        assertEquals(50, WingsTiers.upgradeCost(4));
        assertEquals(-1, WingsTiers.upgradeCost(5));
    }

    @Test
    void repairIsOnePer24RoundedUp() {
        assertEquals(0, WingsTiers.repairCost(0));
        assertEquals(1, WingsTiers.repairCost(1));
        assertEquals(1, WingsTiers.repairCost(24));
        assertEquals(2, WingsTiers.repairCost(25));
        assertEquals(3, WingsTiers.repairCost(71), "a worn-out tier I pair");
        assertEquals(18, WingsTiers.repairCost(431), "a worn-out tier V pair");
    }

    @Test
    void damageKeepsItsShareAndNeverBreaksThePair() {
        assertEquals(17, WingsTiers.rescaleDamage(100, 432, 72));
        assertEquals(71, WingsTiers.rescaleDamage(431, 432, 72), "capped below the new maximum");
        assertEquals(0, WingsTiers.rescaleDamage(0, 432, 72));
        assertEquals(144, WingsTiers.rescaleDamage(72, 144, 288), "upgrade keeps the share");
    }
}
