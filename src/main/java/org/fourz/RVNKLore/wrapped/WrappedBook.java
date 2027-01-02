package org.fourz.RVNKLore.wrapped;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.fourz.RVNKLore.lore.item.ItemBooks;
import org.fourz.RVNKLore.lore.item.book.BookPageLayout;
import org.fourz.RVNKLore.util.AsciiPunctuation;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The Wrapped book (#2871): page text from the approved templates, laid out with
 * {@link BookPageLayout} like every other lore book.
 *
 * <p>Rules from the issue: ASCII only; a line with a zero or absent value is left out (and a page
 * with nothing left is left out); at most one joke line a page, only when its condition holds, and
 * never about a low number. No other player's name: a death by a player reads "another player".</p>
 */
public final class WrappedBook {

    public static final String TITLE = "Ravenkraft Wrapped";
    public static final String AUTHOR = ItemBooks.AUTHOR;

    /** Joke thresholds. "Placed more than mined" needs a real amount so it is never about a low number. */
    static final long PLACED_JOKE_MIN = 1000;
    static final long MINED_JOKE_OVER = 10000;
    static final double KM_JOKE_OVER = 100.0;
    static final long KILLER_JOKE_MIN = 3;
    static final long FISH_JOKE_MIN = 50;

    private static final Set<String> SMALL_WORDS = Set.of("of", "and", "on", "a", "the", "in", "with");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);

    private WrappedBook() {
    }

    /** The page texts, in BookPageLayout markup ({@code # } heading). */
    public static List<String> pageTexts(WrappedStats s, WrappedStats.Totals t, String playerName,
                                         WrappedSettings cfg) {
        List<String> pages = new ArrayList<>();
        pages.add(cover(playerName, cfg));
        pages.add(time(s));
        addIfAny(pages, ground(s));
        addIfAny(pages, road(s));
        addIfAny(pages, fight(s));
        addIfAny(pages, mark(s));
        if (t != null && t.players > 0) {
            pages.add(allOfUs(t));
        }
        pages.add("See you in 2027.\n\n- Ravenkraft Archive");
        List<String> ascii = new ArrayList<>(pages.size());
        for (String p : pages) {
            ascii.add(toAscii(p));
        }
        return ascii;
    }

    /** The legacy page strings for the written book. */
    public static List<String> pages(WrappedStats s, WrappedStats.Totals t, String playerName, WrappedSettings cfg) {
        return BookPageLayout.layout(String.join("\n---\n", pageTexts(s, t, playerName, cfg)));
    }

    /** Written-book title limit. */
    static final int TITLE_MAX = 32;
    /** {@code wrapped_format} of a book that carries its owner (#2891); a book without the key is the old form. */
    public static final int FORMAT = 2;
    private static final DateTimeFormatter DAY_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    /**
     * The book (#2891): title and lore name the owner; PDC keys {@code wrapped_season}, {@code wrapped_owner},
     * {@code wrapped_owner_name}, {@code wrapped_taken_at}, {@code wrapped_format}. The pages do not change.
     */
    public static ItemStack item(WrappedStats s, WrappedStats.Totals t, java.util.UUID owner, String playerName,
                                 long takenAt, WrappedSettings cfg, Plugin plugin) {
        ItemStack book = new ItemStack(Material.WRITTEN_BOOK);
        BookMeta meta = (BookMeta) book.getItemMeta();
        if (meta == null) {
            return book;
        }
        meta.setTitle(title(playerName, cfg));
        meta.setAuthor(AUTHOR);
        meta.setGeneration(BookMeta.Generation.ORIGINAL);
        meta.setPages(pages(s, t, playerName, cfg));
        List<String> lore = new ArrayList<>();
        for (String line : loreLines(playerName, cfg)) {
            lore.add(org.bukkit.ChatColor.GRAY + line);
        }
        meta.setLore(lore);
        if (plugin != null) {
            var pdc = meta.getPersistentDataContainer();
            pdc.set(new NamespacedKey(plugin, "wrapped_season"), PersistentDataType.STRING, cfg.season());
            if (owner != null) {
                pdc.set(new NamespacedKey(plugin, "wrapped_owner"), PersistentDataType.STRING, owner.toString());
            }
            if (playerName != null && !playerName.isBlank()) {
                pdc.set(new NamespacedKey(plugin, "wrapped_owner_name"), PersistentDataType.STRING, playerName);
            }
            if (takenAt > 0) {
                pdc.set(new NamespacedKey(plugin, "wrapped_taken_at"), PersistentDataType.LONG, takenAt);
            }
            pdc.set(new NamespacedKey(plugin, "wrapped_format"), PersistentDataType.INTEGER, FORMAT);
        }
        book.setItemMeta(meta);
        return book;
    }

    /** "{name}'s Wrapped {year}" (cutoff year); "Ravenkraft Wrapped {year}" past 32 characters or with no name. */
    static String title(String name, WrappedSettings cfg) {
        int year = cfg.cutoff().getYear();
        if (name != null && !name.isBlank()) {
            String t = name + "'s Wrapped " + year;
            if (t.length() <= TITLE_MAX) return t;
        }
        return TITLE + " " + year;
    }

    /** The three lore lines: "For {name}", the dates, the description from config. */
    static List<String> loreLines(String name, WrappedSettings cfg) {
        String who = name == null || name.isBlank() ? "traveller" : name;
        String dates = cfg.since().getYear() == cfg.cutoff().getYear()
                ? cfg.since().format(DAY) + " - " + cfg.cutoff().format(DAY_YEAR)
                : cfg.since().format(DAY_YEAR) + " - " + cfg.cutoff().format(DAY_YEAR);
        return List.of("For " + who, dates, cfg.loreDescription());
    }

    static String cover(String name, WrappedSettings cfg) {
        String who = name == null || name.isBlank() ? "traveller" : name;
        return "# Ravenkraft Wrapped\n\n"
                + "The Archive kept count.\n"
                + "Here is your first season in the new world, " + who + ".\n\n"
                + cfg.since().format(DAY) + " - " + cfg.cutoff().format(DAY);
    }

    static String time(WrappedStats s) {
        long hours = s.playTicks / WrappedCalculator.TICKS_PER_HOUR;
        StringBuilder b = new StringBuilder("# TIME\n");
        b.append("You played ").append(num(hours)).append(hours == 1 ? " hour." : " hours.");
        if (s.pct > 0 && s.pct <= 50) {
            b.append("\nThat puts you in the top ").append(s.pct).append("% of players.");
        }
        return b.toString();
    }

    static String ground(WrappedStats s) {
        List<String> lines = new ArrayList<>();
        if (s.mined > 0) lines.add("Blocks mined: " + num(s.mined));
        if (s.placed > 0) lines.add("Blocks placed: " + num(s.placed));
        if (s.topBlock != null && s.topBlockN > 0) {
            lines.add("");
            lines.add("Most mined:");
            lines.add(displayName(s.topBlock) + " x" + num(s.topBlockN));
        }
        if (s.topTool != null && s.topToolN > 0) {
            if (s.topBlock == null) lines.add("");
            lines.add("Favourite tool:");
            lines.add(displayName(s.topTool));
        }
        if (lines.isEmpty()) {
            return null;
        }
        String joke = groundJoke(s);
        return page("THE GROUND", lines, joke);
    }

    static String groundJoke(WrappedStats s) {
        if (s.placed > s.mined && s.placed >= PLACED_JOKE_MIN) {
            return "You gave back more than you took.";
        }
        if (s.mined > MINED_JOKE_OVER) {
            return "The ground will remember you.";
        }
        return null;
    }

    static String road(WrappedStats s) {
        if (km(s.totalCm).equals("0.0")) {
            return null;
        }
        List<String> lines = new ArrayList<>();
        lines.add("You travelled " + km(s.totalCm) + " km.");
        mode(lines, "On foot", s.footCm);
        mode(lines, "Swimming", s.swimCm);
        mode(lines, "By boat", s.boatCm);
        mode(lines, "By rail", s.railCm);
        mode(lines, "On horseback", s.horseCm);
        mode(lines, "By wing", s.wingCm);
        String joke = s.totalCm / 100000.0 > KM_JOKE_OVER ? "Your boots would like a word." : null;
        return page("THE ROAD", lines, joke);
    }

    static String fight(WrappedStats s) {
        List<String> lines = new ArrayList<>();
        if (s.kills > 0) lines.add("Mobs defeated: " + num(s.kills));
        if (s.topMob != null && s.topMobN > 0) lines.add("Most often: " + displayName(s.topMob) + " x" + num(s.topMobN));
        if (!lines.isEmpty()) lines.add("");
        String joke;
        if (s.deaths == 0) {
            lines.add("Deaths: none");
            joke = "Not once. The Archive is impressed.";
        } else {
            lines.add("Deaths: " + num(s.deaths));
            if (s.topKiller != null && s.topKillerN > 0) {
                lines.add("Most often by:");
                lines.add(killerName(s.topKiller));
            }
            joke = s.topKiller != null && s.topKillerN >= KILLER_JOKE_MIN
                    ? capitalize(killerName(s.topKiller)) + " won " + num(s.topKillerN) + " times."
                    : null;
        }
        return page("THE FIGHT", lines, joke);
    }

    static String mark(WrappedStats s) {
        List<String> lines = new ArrayList<>();
        if (s.votes > 0) lines.add("Votes in December: " + num(s.votes));
        if (s.streak > 0) lines.add("Best vote streak: " + num(s.streak) + (s.streak == 1 ? " day" : " days"));
        if (s.finds > 0) lines.add("Lore found: " + num(s.finds));
        if (s.badges > 0) lines.add("Badges: " + num(s.badges));
        if (s.stamps > 0) lines.add("Charter stamps: " + num(s.stamps));
        if (s.trades > 0) lines.add("Trades: " + num(s.trades));
        if (s.settlement != null && !s.settlement.isBlank()) lines.add("Settlement: " + s.settlement);
        if (s.fish > 0) lines.add("Fish caught: " + num(s.fish));
        if (lines.isEmpty()) {
            return null;
        }
        String joke = s.fish >= FISH_JOKE_MIN ? "The fish have heard of you." : null;
        return page("YOUR MARK", lines, joke);
    }

    static String allOfUs(WrappedStats.Totals t) {
        return "# ALL OF US\n"
                + "Together we mined " + num(t.mined) + " blocks, placed " + num(t.placed)
                + ", and travelled " + km(t.totalCm) + " km.\n\n"
                + num(t.players) + (t.players == 1 ? " player made" : " players made") + " the new world home.";
    }

    private static String page(String heading, List<String> lines, String joke) {
        StringBuilder b = new StringBuilder("# ").append(heading);
        for (String l : lines) {
            b.append('\n').append(l);
        }
        if (joke != null) {
            b.append("\n\n").append(joke);
        }
        return b.toString();
    }

    private static void mode(List<String> lines, String label, long cm) {
        String km = km(cm);
        if (!km.equals("0.0")) {
            lines.add(label + ": " + km + " km");
        }
    }

    private static void addIfAny(List<String> pages, String page) {
        if (page != null) {
            pages.add(page);
        }
    }

    static String num(long n) {
        return String.format(Locale.US, "%,d", n);
    }

    static String km(long cm) {
        return String.format(Locale.US, "%,.1f", cm / 100000.0);
    }

    /** A death by a player names nobody. */
    static String killerName(String key) {
        return WrappedCalculator.PLAYER.equals(RawStats.ns(key)) ? "another player" : displayName(key);
    }

    /** {@code minecraft:deepslate_iron_ore} to "Deepslate Iron Ore"; small words stay lower case. */
    public static String displayName(String key) {
        if (key == null) {
            return "";
        }
        String path = key.contains(":") ? key.substring(key.indexOf(':') + 1) : key;
        String[] words = path.split("[_/.]+");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (w.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            b.append(i > 0 && SMALL_WORDS.contains(w) ? w : capitalize(w));
        }
        return b.toString();
    }

    private static String capitalize(String w) {
        return w.isEmpty() ? w : Character.toUpperCase(w.charAt(0)) + w.substring(1);
    }

    private static String toAscii(String text) {
        String norm = AsciiPunctuation.normalize(text);
        StringBuilder b = new StringBuilder(norm.length());
        for (int i = 0; i < norm.length(); i++) {
            char c = norm.charAt(i);
            b.append(c < 128 ? c : '?');
        }
        return b.toString();
    }
}
