package org.fourz.RVNKLore.wrapped;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #2891: the Wrapped book says whose it is, in its title and lore. */
class WrappedBookOwnerTest {

    private final WrappedSettings cfg = WrappedSettings.defaults();

    @Test
    void titleNamesTheOwnerAndTheYear() {
        assertEquals("Ada's Wrapped 2026", WrappedBook.title("Ada", cfg));
        assertEquals("wizardofire's Wrapped 2026", WrappedBook.title("wizardofire", cfg));
        String sixteen = "ABCDEFGHIJKLMNOP";
        assertEquals(sixteen + "'s Wrapped 2026", WrappedBook.title(sixteen, cfg));
        assertTrue(WrappedBook.title(sixteen, cfg).length() <= WrappedBook.TITLE_MAX);
    }

    @Test
    void longOrMissingNamesFallBackToTheFeatureName() {
        assertEquals("Ravenkraft Wrapped 2026", WrappedBook.title(".BedrockPlayerName_1234", cfg));
        assertEquals("Ravenkraft Wrapped 2026", WrappedBook.title(null, cfg));
        assertEquals("Ravenkraft Wrapped 2026", WrappedBook.title(" ", cfg));
    }

    @Test
    void threeLoreLines() {
        assertEquals(List.of("For wizardofire", "20 Dec - 31 Dec 2026", "A record of your first season in the new world."),
                WrappedBook.loreLines("wizardofire", cfg));
    }

    @Test
    void bothYearsWhenTheSeasonCrossesNewYear() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("wrapped.since", "2026-12-20T00:00");
        y.set("wrapped.cutoff", "2027-01-05T23:59");
        WrappedSettings c = WrappedSettings.from(y.getConfigurationSection("wrapped"));
        assertEquals("20 Dec 2026 - 5 Jan 2027", WrappedBook.loreLines("Ada", c).get(1));
        assertEquals("Ada's Wrapped 2027", WrappedBook.title("Ada", c), "the year is the cutoff year");
    }

    @Test
    void descriptionComesFromConfigAndMissingKeyUsesTheDefault() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("wrapped.lore-description", "Another season, another record.");
        WrappedSettings c = WrappedSettings.from(y.getConfigurationSection("wrapped"));
        assertEquals("Another season, another record.", WrappedBook.loreLines("Ada", c).get(2));

        YamlConfiguration empty = new YamlConfiguration();
        empty.set("wrapped.enabled", true);
        assertEquals(WrappedSettings.DEFAULT_LORE_DESCRIPTION,
                WrappedSettings.from(empty.getConfigurationSection("wrapped")).loreDescription());
        assertEquals(WrappedSettings.DEFAULT_LORE_DESCRIPTION, WrappedSettings.defaults().loreDescription());
    }
}
