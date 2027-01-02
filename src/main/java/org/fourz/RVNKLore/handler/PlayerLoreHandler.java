package org.fourz.RVNKLore.handler;

import org.fourz.RVNKLore.util.Submitter;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.rvnkcore.util.log.LogManager;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.lore.LoreType;

import java.util.ArrayList;
import java.util.List;

/**
 * Handler for player character lore entries.
 * <p>
 * <b>Note:</b> This class does <u>not</u> register for or handle any player events.
 * All player join and name change event handling is performed by {@link PlayerJoinLoreHandler},
 * which delegates to PlayerManager for all player lore operations.
 * <p>
 * This handler is only used for lore entry display, validation, and item creation.
 */
public class PlayerLoreHandler implements LoreHandler {
    private final RVNKLore plugin;
    private final LogManager logger;
    
    public PlayerLoreHandler(RVNKLore plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "PlayerLoreHandler");
    }
      @Override
    public void initialize() {
        logger.debug("Initializing player lore handler");
    }
      /**
     * This method is deprecated and will be removed in a future version.
     * Use PlayerManager's processPlayerJoin method directly.
     * 
     * @deprecated Use {@link org.fourz.RVNKLore.lore.player.PlayerManager#processPlayerJoin(Player)} instead
     */    
    public void processPlayerJoin(Player player) {
        logger.warning("PlayerLoreHandler.processPlayerJoin is deprecated. Use PlayerManager directly.");
        // No-op - do not process player join events in this handler
    }    /**
     * Handles lore creation when a player changes their name.
     * 
     * @deprecated This method is deprecated in favor of using {@link org.fourz.RVNKLore.lore.player.PlayerManager#createNameChangeLoreEntry(Player, String)}
     * @param player The player who changed their name
     * @param oldName The previous name stored in the lore entry
     */
    private void handlePlayerNameChangeLore(Player player, String oldName) {
        logger.debug("Detected player name change: " + oldName + " -> " + player.getName());
        
        try {
            // Create a name change lore entry
            String uniqueName = "NameChange_" + player.getUniqueId().toString().substring(0, 8) + "_" + System.currentTimeMillis();
            
            LoreEntry entry = new LoreEntry();
            entry.setType(LoreType.PLAYER);
            entry.setName(uniqueName);
            entry.setDescription(oldName + " is now known as " + player.getName() + ".\nName changed on " + 
                                java.time.LocalDate.now().toString());
            entry.setLocation(player.getLocation());
            entry.setSubmittedBy(Submitter.SYSTEM);
            
            // Add metadata
            entry.addMetadata("player_uuid", player.getUniqueId().toString());
            entry.addMetadata("player_name", player.getName());
            entry.addMetadata("previous_name", oldName);
            entry.addMetadata("name_change_date", System.currentTimeMillis() + "");
            
            // Save to database - automatically approved since this is server-generated
            entry.setApproved(true);
            boolean success = plugin.getLoreManager().addLoreEntrySync(entry);
            
            if (success) {
                logger.debug("Player name change lore entry created for: " + player.getName());
                player.sendMessage(ChatColor.GOLD + "Your name change has been recorded in the annals of history!");
            } else {
                logger.warning("Failed to create player name change lore entry for: " + player.getName());
            }
        } catch (Exception e) {
            logger.error("Error creating player name change lore entry", e);
        }
    }/**
     * Create a new lore entry for a player
     * 
     * @deprecated This method is deprecated in favor of using {@link org.fourz.RVNKLore.lore.player.PlayerManager#createPlayerLoreEntry(Player)}
     */
    private void createPlayerLoreEntry(Player player) {
        logger.debug("Creating new player lore entry for: " + player.getName());
        
        try {
            String uniqueName = player.getName() + "_" + player.getUniqueId().toString().substring(0, 8);
            
            LoreEntry entry = new LoreEntry();
            entry.setType(LoreType.PLAYER);
            entry.setName(uniqueName);
            entry.setDescription("A player who joined the realm on " + 
                                java.time.LocalDate.now().toString());
            entry.setLocation(player.getLocation());
            entry.setSubmittedBy(Submitter.SYSTEM);
            
            // Add metadata
            entry.addMetadata("player_uuid", player.getUniqueId().toString());
            entry.addMetadata("player_name", player.getName());
            entry.addMetadata("first_join_date", System.currentTimeMillis() + "");
            
            // Save to database - automatically approved since this is server-generated
            entry.setApproved(true);
            boolean success = plugin.getLoreManager().addLoreEntrySync(entry);
            
            if (success) {
                logger.debug("Player lore entry created for: " + player.getName());
            } else {
                logger.warning("Failed to create player lore entry for: " + player.getName());
            }
        } catch (Exception e) {
            logger.error("Error creating player lore entry", e);
        }
    }

    @Override
    public boolean validateEntry(LoreEntry entry) {
        if (entry.getName() == null || entry.getName().isEmpty()) {
            logger.warning("Player lore validation failed: Name is required");
            return false;
        }
        
        if (entry.getDescription() == null || entry.getDescription().isEmpty()) {
            logger.warning("Player lore validation failed: Description is required");
            return false;
        }
        
        return true;
    }

    @Override
    public ItemStack createLoreItem(LoreEntry entry) {
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) item.getItemMeta();
        
        if (meta != null) {
            meta.setDisplayName(ChatColor.GOLD + entry.getName());
            
            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + "Type: " + ChatColor.GREEN + "Player Character");
            
            // Split description into lines for better readability
            String[] descLines = entry.getDescription().split("\\n");
            for (String line : descLines) {
                lore.add(ChatColor.WHITE + line);
            }
            
            lore.add("");
            lore.add(ChatColor.GRAY + "Biography by: " + ChatColor.YELLOW + Submitter.display(entry.getSubmittedBy()));
            
            meta.setLore(lore);
            item.setItemMeta(meta);
        }
        
        return item;
    }

    @Override
    public void displayLore(LoreEntry entry, Player player) {
        player.sendMessage(ChatColor.GOLD + "=== " + entry.getName() + " ===");
        player.sendMessage(ChatColor.GRAY + "Type: " + ChatColor.GREEN + "Player Character");
        
        player.sendMessage("");
        String[] descLines = entry.getDescription().split("\\n");
        for (String line : descLines) {
            player.sendMessage(ChatColor.WHITE + line);
        }
        
        player.sendMessage("");
        player.sendMessage(ChatColor.GRAY + "Biography by: " + ChatColor.YELLOW + Submitter.display(entry.getSubmittedBy()));
    }
    
    @Override
    public LoreType getHandlerType() {
        return LoreType.PLAYER;
    }
}
