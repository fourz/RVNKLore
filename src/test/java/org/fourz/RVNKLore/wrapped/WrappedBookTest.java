package org.fourz.RVNKLore.wrapped;

import org.fourz.RVNKLore.lore.item.book.BookPageLayout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #2871: the book text - zero lines left out, joke lines only when their condition holds. */
class WrappedBookTest {

    private WrappedStats s;
    private WrappedStats.Totals t;
    private final WrappedSettings cfg = WrappedSettings.defaults();

    @BeforeEach
    void setUp() throws IOException {
        s = WrappedCalculator.compute(UUID.randomUUID(), WrappedCalculatorTest.sample(), WrappedCalculatorTest.BLOCKS);
        s.pct = 10;
        t = new WrappedStats.Totals();
        t.players = 40;
        t.mined = 1_234_567;
        t.placed = 765_432;
        t.totalCm = 987_654_321;
    }

    private String all() {
        return String.join("\n---\n", WrappedBook.pageTexts(s, t, "Steve", cfg));
    }

    @Test
    void coverNamesThePlayerAndTheSeasonDates() {
        String cover = WrappedBook.pageTexts(s, t, "Steve", cfg).get(0);
        assertTrue(cover.startsWith("# Ravenkraft Wrapped"));
        assertTrue(cover.contains("Here is your first season in the new world, Steve."));
        assertTrue(cover.contains("20 Dec - 31 Dec"));
    }

    @Test
    void timeAndPercentile() {
        assertEquals("# TIME\nYou played 25 hours.\nThat puts you in the top 10% of players.", WrappedBook.time(s));
        s.pct = 0;
        assertEquals("# TIME\nYou played 25 hours.", WrappedBook.time(s));
        s.playTicks = 72_000;
        assertEquals("# TIME\nYou played 1 hour.", WrappedBook.time(s));
    }

    @Test
    void groundPage() {
        String g = WrappedBook.ground(s);
        assertTrue(g.contains("Blocks mined: 12,020"));
        assertTrue(g.contains("Blocks placed: 5,100"));
        assertTrue(g.contains("Most mined:\nDeepslate x7,000"));
        assertTrue(g.contains("Favourite tool:\nDiamond Pickaxe"));
        // mined > 10000 and placed < mined
        assertTrue(g.endsWith("The ground will remember you."));
    }

    @Test
    void groundJokes() {
        s.mined = 500;
        s.placed = 2_000;
        assertEquals("You gave back more than you took.", WrappedBook.groundJoke(s));
        s.placed = 600; // more than mined, but a low number: no joke
        assertNull(WrappedBook.groundJoke(s));
        s.mined = 9_000;
        s.placed = 10;
        assertNull(WrappedBook.groundJoke(s));
    }

    @Test
    void roadPageLeavesOutZeroModes() {
        String r = WrappedBook.road(s);
        assertTrue(r.contains("You travelled 122.5 km."));
        assertTrue(r.contains("On foot: 81.0 km"));
        assertTrue(r.contains("Swimming: 2.0 km"));
        assertTrue(r.contains("By boat: 10.0 km"));
        assertTrue(r.contains("By rail: 5.0 km"));
        assertTrue(r.contains("By wing: 20.0 km"));
        assertFalse(r.contains("horseback"));
        assertTrue(r.endsWith("Your boots would like a word."));
        s.totalCm = 9_000_000; // 90 km
        assertFalse(WrappedBook.road(s).contains("boots"));
        s.totalCm = 0;
        assertNull(WrappedBook.road(s));
    }

    @Test
    void fightPageAndKillerJoke() {
        String f = WrappedBook.fight(s);
        assertTrue(f.contains("Mobs defeated: 70"));
        assertTrue(f.contains("Most often: Zombie x40"));
        assertTrue(f.contains("Deaths: 6"));
        assertTrue(f.contains("Most often by:\nCreeper"));
        assertTrue(f.endsWith("Creeper won 4 times."));
        s.topKillerN = 2;
        assertFalse(WrappedBook.fight(s).contains("won"));
    }

    @Test
    void noDeathsJoke() {
        s.deaths = 0;
        s.topKiller = null;
        s.topKillerN = 0;
        String f = WrappedBook.fight(s);
        assertTrue(f.endsWith("Not once. The Archive is impressed."));
        assertFalse(f.contains("Most often by"));
    }

    @Test
    void aDeathByAPlayerNamesNobody() {
        s.topKiller = "minecraft:player";
        s.topKillerN = 3;
        String f = WrappedBook.fight(s);
        assertTrue(f.contains("Most often by:\nanother player"));
        assertTrue(f.endsWith("Another player won 3 times."));
    }

    @Test
    void markPageLeavesOutAbsentValues() {
        s.votes = 31;
        s.streak = 1;
        s.finds = 0;
        s.badges = 2;
        s.settlement = "Dape Cove (village)";
        String m = WrappedBook.mark(s);
        assertTrue(m.contains("Votes in December: 31"));
        assertTrue(m.contains("Best vote streak: 1 day"));
        assertFalse(m.contains("Lore found"));
        assertTrue(m.contains("Badges: 2"));
        assertFalse(m.contains("Charter stamps"));
        assertFalse(m.contains("Trades"));
        assertTrue(m.contains("Settlement: Dape Cove (village)"));
        assertTrue(m.contains("Fish caught: 60"));
        assertTrue(m.endsWith("The fish have heard of you."));
    }

    @Test
    void markPageDroppedWhenEmpty() {
        s.fish = 0;
        assertNull(WrappedBook.mark(s));
        assertFalse(all().contains("YOUR MARK"));
    }

    @Test
    void fishJokeNeedsFifty() {
        s.fish = 49;
        assertFalse(WrappedBook.mark(s).contains("heard of you"));
    }

    @Test
    void atMostOneJokeAPage() {
        String[] jokes = {"You gave back more", "The ground will remember", "boots would like", "Not once.",
                " won ", "fish have heard"};
        for (String page : WrappedBook.pageTexts(s, t, "Steve", cfg)) {
            int n = 0;
            for (String j : jokes) if (page.contains(j)) n++;
            assertTrue(n <= 1, "more than one joke on: " + page);
        }
    }

    @Test
    void allOfUsAndClose() {
        String text = all();
        assertTrue(text.contains("Together we mined 1,234,567 blocks, placed 765,432, and travelled 9,876.5 km."));
        assertTrue(text.contains("40 players made the new world home."));
        assertTrue(text.endsWith("See you in 2027.\n\n- Ravenkraft Archive"));
    }

    @Test
    void asciiOnlyAndPagesFit() {
        List<String> pages = WrappedBook.pages(s, t, "Steve", cfg);
        assertEquals(WrappedBook.pageTexts(s, t, "Steve", cfg).size(), pages.size(), "each template page fits one book page");
        for (String p : pages) {
            for (char c : p.toCharArray()) {
                assertTrue(c < 128 || c == '\u00a7', "non-ASCII in page: " + p);
            }
            assertTrue(p.split("\n", -1).length <= BookPageLayout.LINES_PER_PAGE, "over 14 lines: " + p);
        }
    }

    @Test
    void displayNames() {
        assertEquals("Deepslate Iron Ore", WrappedBook.displayName("minecraft:deepslate_iron_ore"));
        assertEquals("Flint and Steel", WrappedBook.displayName("minecraft:flint_and_steel"));
        assertEquals("Carrot on a Stick", WrappedBook.displayName("minecraft:carrot_on_a_stick"));
        assertEquals("Zombie", WrappedBook.displayName("zombie"));
    }
}
