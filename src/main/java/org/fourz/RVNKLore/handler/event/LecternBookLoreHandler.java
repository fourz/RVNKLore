package org.fourz.RVNKLore.handler.event;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Lectern;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.handler.DefaultLoreHandler;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.lore.LoreType;
import org.fourz.RVNKLore.util.LecternSignUtil;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Handler for creating lore entries when players place written books on lecterns.
 * A signed book placed on an empty lectern is registered as a library lore entry.
 */
public class LecternBookLoreHandler extends DefaultLoreHandler {

    private static final int MAX_DESCRIPTION_LENGTH = 500;

    public LecternBookLoreHandler(RVNKLore plugin) {
        super(plugin);
    }

    @Override
    public void initialize() {
        logger.debug("Initializing lectern book lore handler");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        Block block = event.getClickedBlock();
        if (block == null || block.getType() != Material.LECTERN) return;

        Player player = event.getPlayer();
        ItemStack itemInHand = player.getInventory().getItemInMainHand();
        if (itemInHand.getType() != Material.WRITTEN_BOOK) return;

        // Only trigger when placing a book on an empty lectern
        if (block.getState() instanceof Lectern) {
            Lectern lectern = (Lectern) block.getState();
            if (lectern.getInventory().getItem(0) != null) return;
        }

        if (!player.hasPermission("rvnklore.library.submit")) return;

        // Only catalog books on lecterns explicitly designated with a [Library] sign
        // (see HandlerSignLibrary). Plain lecterns do nothing — this prevents every
        // written book placement from creating a lore entry.
        if (!LecternSignUtil.isLibraryLectern(block)) return;

        BookMeta bookMeta = (BookMeta) itemInHand.getItemMeta();
        if (bookMeta == null) return;

        // A copy of a book already in the catalogue (minted by RVNKLore, so it carries the item tag) is
        // not a new player book (#2548): no duplicate entry, no player as author, no FIRST DISCOVERY.
        String knownItem = bookMeta.getPersistentDataContainer().get(
            new org.bukkit.NamespacedKey(plugin, "lore_item_name"), org.bukkit.persistence.PersistentDataType.STRING);
        if (isCataloguedCopy(knownItem)) {
            player.sendMessage(ChatColor.GRAY + "'" + knownItem + "' is already in the lore library.");
            logger.debug("Library: " + player.getName() + " placed a copy of lore item '" + knownItem + "' - not re-catalogued");
            return;
        }

        // Books RVNKLore mints itself carry an empty title and author; the name lives only in
        // the item's custom name. Treat a blank title as missing and fall back to that name.
        String displayName = bookMeta.hasDisplayName() ? bookMeta.getDisplayName() : null;
        String bookTitle = resolveBookTitle(bookMeta.getTitle(), displayName);
        if (bookTitle == null) {
            player.sendMessage(ChatColor.RED + "This book has no title, so the library cannot catalog it. "
                + "Sign the book or give it a name, then place it again.");
            logger.debug("Library book from " + player.getName() + " has no title or custom name - not catalogued");
            return;
        }

        createLibraryEntry(player, block, bookMeta, bookTitle);
    }

    /** Whether a book is a copy of an item already in the catalogue: it carries a non-blank RVNKLore item name. */
    static boolean isCataloguedCopy(String loreItemName) {
        return loreItemName != null && !loreItemName.isBlank();
    }

    /**
     * Pick the title to catalog a book under.
     *
     * @param metaTitle   the book's own title (may be null or blank on books RVNKLore minted)
     * @param displayName the item's custom name, colour codes allowed (may be null)
     * @return the book title, else the colour-stripped custom name, else null when both are blank
     */
    static String resolveBookTitle(String metaTitle, String displayName) {
        if (metaTitle != null && !metaTitle.isBlank()) {
            return metaTitle;
        }
        if (displayName != null) {
            String stripped = ChatColor.stripColor(displayName);
            if (stripped != null && !stripped.isBlank()) {
                return stripped.trim();
            }
        }
        return null;
    }

    /**
     * @return the book's author, or the player's name when the author is null or blank
     */
    static String resolveBookAuthor(String metaAuthor, String playerName) {
        if (metaAuthor != null && !metaAuthor.isBlank()) {
            return metaAuthor;
        }
        return playerName;
    }

    /**
     * Build the library lore entry for a book. Package-private and free of Bukkit server
     * calls so a unit test can check the stored payload, including the pages (#1501).
     */
    static LoreEntry buildLibraryEntry(Player player, Location lecternLocation, String bookTitle,
                                       String bookAuthor, List<String> pages, LocalDateTime placedAt) {
        List<String> safePages = pages != null ? pages : List.of();

        // Build description from book pages
        StringBuilder description = new StringBuilder();
        for (String page : safePages) {
            if (description.length() > 0) description.append(" ");
            description.append(ChatColor.stripColor(page));
            if (description.length() >= MAX_DESCRIPTION_LENGTH) break;
        }
        if (description.length() > MAX_DESCRIPTION_LENGTH) {
            description.setLength(MAX_DESCRIPTION_LENGTH);
            description.append("...");
        }

        String entryName = (bookAuthor != null && !bookAuthor.isEmpty())
            ? bookTitle + " by " + bookAuthor : bookTitle;

        LoreEntry entry = LoreEntry.createLocationLore(
            entryName, description.toString(), LoreType.ITEM,
            lecternLocation, player
        );

        // Library entries are ITEM-type lore; the lore_item insert requires a material.
        // Written books placed on a lectern are always WRITTEN_BOOK — set it so the ITEM
        // insert is valid instead of throwing 'Material is required' on every placement (#1417).
        entry.addMetadata("material", "WRITTEN_BOOK");
        entry.addMetadata("sub_type", "library_book");
        entry.addMetadata("book_title", bookTitle);
        if (bookAuthor != null) entry.addMetadata("book_author", bookAuthor);
        entry.addMetadata("page_count", String.valueOf(safePages.size()));
        entry.addMetadata("source", "lectern");
        entry.addMetadata("placed_at", DATETIME_SHORT_FMT.format(placedAt));
        entry.addMetadata("player_uuid", player.getUniqueId().toString());
        entry.addMetadata("player_name", player.getName());
        // The page text goes to lore_item.item_properties.pages, like a minted book (#1501).
        entry.setBookPages(safePages);
        return entry;
    }

    private void createLibraryEntry(Player player, Block lecternBlock, BookMeta bookMeta, String bookTitle) {
        String bookAuthor = resolveBookAuthor(bookMeta.getAuthor(), player.getName());
        String entryName = bookTitle + " by " + bookAuthor;
        LoreEntry entry = buildLibraryEntry(player, lecternBlock.getLocation(), bookTitle, bookAuthor,
            bookMeta.getPages(), LocalDateTime.now(ZoneId.systemDefault()));

        boolean autoApprove = plugin.getConfigManager().getConfig()
            .getBoolean("library.signs.auto_approve", false);
        entry.setApproved(autoApprove || player.hasPermission("rvnklore.approve.own"));

        plugin.getLoreManager().addLoreEntry(entry).thenAccept(success -> {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (success) {
                    player.sendMessage(ChatColor.GREEN + "Book '" + bookTitle + "' has been " +
                        (entry.isApproved() ? "added to the lore library." : "submitted for approval."));
                    logger.debug("Library lore entry created: " + entryName + " by " + player.getName());
                } else {
                    logger.debug("Library entry not saved (may already exist): " + entryName);
                }
            });
        });
    }

    @Override
    public ItemStack createLoreItem(LoreEntry entry) {
        ItemStack item = new ItemStack(Material.WRITTEN_BOOK);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(ChatColor.GOLD + entry.getName());

            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + "Type: " + ChatColor.YELLOW + "Library Entry");

            String author = entry.getMetadata("book_author");
            if (author != null) {
                lore.add(ChatColor.GRAY + "Author: " + ChatColor.WHITE + author);
            }

            String pageCount = entry.getMetadata("page_count");
            if (pageCount != null) {
                lore.add(ChatColor.GRAY + "Pages: " + ChatColor.WHITE + pageCount);
            }

            lore.add("");
            // Show first ~100 chars of description as preview
            String desc = entry.getDescription();
            if (desc.length() > 100) {
                desc = desc.substring(0, 100) + "...";
            }
            lore.add(ChatColor.WHITE + desc);

            if (entry.getLocation() != null) {
                lore.add("");
                lore.add(ChatColor.GRAY + "Lectern: " + ChatColor.WHITE +
                    entry.getLocation().getWorld().getName() + " at " +
                    (int) entry.getLocation().getX() + ", " +
                    (int) entry.getLocation().getY() + ", " +
                    (int) entry.getLocation().getZ());
            }

            meta.setLore(lore);
            item.setItemMeta(meta);
        }
        return item;
    }

    @Override
    public LoreType getHandlerType() {
        return LoreType.ITEM;
    }
}
