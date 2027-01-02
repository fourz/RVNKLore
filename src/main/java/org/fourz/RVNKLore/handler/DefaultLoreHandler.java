package org.fourz.RVNKLore.handler;

import org.fourz.RVNKLore.util.Submitter;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.rvnkcore.util.log.LogManager;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.lore.LoreType;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Default implementation of LoreHandler for generic lore types
 */
public class DefaultLoreHandler implements LoreHandler {
    protected final RVNKLore plugin;
    protected final LogManager logger;

    /** Shared formatter for date-only values (yyyy-MM-dd). */
    protected static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /** Shared formatter for full timestamp values (yyyy-MM-dd HH:mm:ss). */
    protected static final DateTimeFormatter DATETIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** Shared formatter for short timestamp values (yyyy-MM-dd HH:mm). */
    protected static final DateTimeFormatter DATETIME_SHORT_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public DefaultLoreHandler(RVNKLore plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "DefaultLoreHandler");
    }

    @Override
    public void initialize() {
        logger.debug("Initializing default lore handler");
    }

    @Override
    public boolean validateEntry(LoreEntry entry) {
        // Basic validation common to all lore entries
        List<String> validationErrors = new ArrayList<>();

        if (entry.getName() == null || entry.getName().isEmpty()) {
            validationErrors.add("Name is required");
        }

        if (entry.getDescription() == null || entry.getDescription().isEmpty()) {
            validationErrors.add("Description is required");
        }

        if (!validationErrors.isEmpty()) {
            entry.addMetadata("validation_errors", String.join(";", validationErrors));
            logger.debug("Lore validation failed: " + String.join(", ", validationErrors));
            return false;
        }

        return true;
    }

    @Override
    public ItemStack createLoreItem(LoreEntry entry) {
        // Default representation is a book
        ItemStack item = new ItemStack(Material.WRITTEN_BOOK);
        ItemMeta meta = item.getItemMeta();

        if (meta != null) {
            meta.setDisplayName(ChatColor.YELLOW + entry.getName());

            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + "Type: " + ChatColor.YELLOW + entry.getType().toString());

            if (entry.getSubmittedBy() != null) {
                lore.add(ChatColor.GRAY + "Documented by: " + ChatColor.WHITE + Submitter.display(entry.getSubmittedBy()));
            }

            lore.add("");

            // Split description into lines for better readability
            String[] descLines = entry.getDescription().split("\\n");
            for (String line : descLines) {
                lore.add(ChatColor.WHITE + line);
            }

            if (entry.getLocation() != null) {
                lore.add("");
                lore.add(ChatColor.GRAY + "Location: " +
                        ChatColor.WHITE + entry.getLocation().getWorld().getName() + " at " +
                        (int)entry.getLocation().getX() + ", " +
                        (int)entry.getLocation().getY() + ", " +
                        (int)entry.getLocation().getZ());
            }

            meta.setLore(lore);
            item.setItemMeta(meta);
        }

        return item;
    }

    @Override
    public void displayLore(LoreEntry entry, Player player) {
        player.sendMessage(ChatColor.YELLOW + "==== " + entry.getName() + " ====");
        player.sendMessage(ChatColor.GRAY + "Type: " + ChatColor.YELLOW + entry.getType().toString());

        if (entry.getSubmittedBy() != null) {
            player.sendMessage(ChatColor.GRAY + "Documented by: " + ChatColor.WHITE + Submitter.display(entry.getSubmittedBy()));
        }

        player.sendMessage("");

        // Display description
        String[] descLines = entry.getDescription().split("\\n");
        for (String line : descLines) {
            player.sendMessage(ChatColor.WHITE + line);
        }

        if (entry.getLocation() != null) {
            player.sendMessage("");
            player.sendMessage(ChatColor.GRAY + "Location: " +
                    ChatColor.WHITE + entry.getLocation().getWorld().getName() + " at " +
                    (int)entry.getLocation().getX() + ", " +
                    (int)entry.getLocation().getY() + ", " +
                    (int)entry.getLocation().getZ());
        }
    }

    @Override
    public LoreType getHandlerType() {
        return LoreType.GENERIC;
    }

    /**
     * Safely get metadata from entry with error handling
     */
    protected String getMetadataSafe(LoreEntry entry, String key) {
        try {
            if (entry == null) {
                logger.warning("Attempted to get metadata from null entry: " + key);
                return null;
            }

            return entry.getMetadata(key);
        } catch (Exception e) {
            logger.error("Error retrieving metadata " + key, e);
            return null;
        }
    }

    /**
     * Safely parse a long from metadata with error handling
     */
    protected Long getMetadataLong(LoreEntry entry, String key) {
        try {
            String value = getMetadataSafe(entry, key);
            if (value == null || value.isEmpty()) {
                return null;
            }
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            logger.debug("Failed to parse " + key + " as long: " + getMetadataSafe(entry, key));
            return null;
        } catch (Exception e) {
            logger.error("Error parsing " + key + " as long", e);
            return null;
        }
    }

    public RVNKLore getPlugin() {
        return plugin;
    }
}
