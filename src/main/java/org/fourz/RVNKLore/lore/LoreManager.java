package org.fourz.RVNKLore.lore;

import org.bukkit.Location;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.rvnkcore.util.log.LogManager;
import org.fourz.RVNKLore.handler.LoreHandler;
import org.fourz.RVNKLore.lore.item.ItemManager;
import org.fourz.RVNKLore.lore.post.DiscoveryPostProcessor;
import org.fourz.RVNKLore.lore.post.DynmapPostProcessor;
import org.fourz.RVNKLore.lore.post.ItemLorePostProcessor;
import org.fourz.RVNKLore.service.ILoreService;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Manages lore entries and interactions with the database.
 * Implements ILoreService for cross-plugin access via RVNKCore ServiceRegistry.
 */
public class LoreManager implements ILoreService {
    private final RVNKLore plugin;
    private final LogManager logger;
    private final Map<LoreType, List<LoreEntry>> loreByType = new HashMap<>();
    private static LoreManager instance;
    private LoreFinder loreFinder;
    private ItemManager itemManager;
    private List<LorePostProcessor> postProcessors = Collections.emptyList();
    private boolean initializing = false;

    public LoreManager(RVNKLore plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "LoreManager");
        // Use the configured log level from ConfigManager instead of hardcoding Level.FINE
        //this.debug = Debug.createDebugger(plugin, "LoreManager", plugin.getConfigManager().getLogLevel());
        // Initialize lists for all lore types
        for (LoreType type : LoreType.values()) {
            loreByType.put(type, new ArrayList<>());
        }
    }

    /**
     * Singleton instance getter
     */
    public static LoreManager getInstance(RVNKLore plugin) {
        if (instance == null) {
            instance = new LoreManager(plugin);
        }
        return instance;
    }

    /**
     * Initialize the lore system and load handlers
     */    public void initializeLore() {
        if (initializing) {
            logger.debug("Lore system initialization already in progress, skipping recursive call");
            return;
        }
        try {
            initializing = true;
            logger.debug("Initializing lore system...");

            // Initialize the unified item management system
            this.itemManager = new ItemManager(plugin);
            this.postProcessors = Arrays.asList(
                new ItemLorePostProcessor(plugin, itemManager),
                new DynmapPostProcessor(plugin),
                new DiscoveryPostProcessor(plugin)
            );

            // First load entries from database (doesn't require handlers)
            loadLoreEntries();
            // Then create the LoreFinder (should be after entries are loaded)
            this.loreFinder = new LoreFinder(plugin, this);
            logger.debug("Lore system initialized successfully");
        } catch (Exception e) {
            logger.error("Error initializing lore system", e);
        } finally {
            initializing = false;
        }
    }

    /**
     * Load all lore entries from the database
     */
    private void loadLoreEntries() {
        logger.debug("Loading lore entries from database...");
        for (List<LoreEntry> list : loreByType.values()) {
            list.clear();
        }
        List<LoreEntry> entries = plugin.getDatabaseManager().getAllLoreEntries();
        for (LoreEntry entry : entries) {
            loreByType.get(entry.getType()).add(entry);
        }
        logger.debug("Loaded " + entries.size() + " lore entries");
    }

    /**
     * Validate a lore entry against its handler without persisting.
     *
     * @param entry The lore entry to validate
     * @return null if valid, or an error message describing the validation failure
     */
    public String validateEntry(LoreEntry entry) {
        if (entry == null) {
            return "Entry is null";
        }
        if (entry.getType() == null) {
            return "Entry type is required";
        }
        LoreHandler handler = plugin.getHandlerFactory().getHandler(entry.getType());
        if (handler == null) {
            return "No handler found for lore type: " + entry.getType();
        }
        if (!handler.validateEntry(entry)) {
            return "Validation failed for type " + entry.getType();
        }
        return null;
    }

    /**
     * Add a new lore entry synchronously. <strong>Must not be called from the Bukkit main
     * thread when {@code entry.getType() == LoreType.ITEM}</strong> — the ITEM post-processor
     * blocks on {@code registerLoreItem().join()} which will freeze the server.
     * Use {@link #addLoreEntry(LoreEntry)} for main-thread callers.
     *
     * @param entry The lore entry to add
     * @return True if successful, false otherwise
     */
    public boolean addLoreEntrySync(LoreEntry entry) {
        if (entry == null) {
            logger.warning("Attempted to add null lore entry");
            return false;
        }
        if (entry.getType() == null) {
            logger.warning("Lore entry has null type: " + entry.getName());
            return false;
        }
        logger.debug("Adding lore entry: " + entry.getName() + " of type " + entry.getType());
        // Validate the entry using the appropriate handler from HandlerFactory
        LoreHandler handler = plugin.getHandlerFactory().getHandler(entry.getType());
        if (handler == null) {
            logger.warning("No handler found for lore type: " + entry.getType());
            return false;
        }
        if (!handler.validateEntry(entry)) {
            logger.warning("Lore entry validation failed for: " + entry.getName());
            return false;
        }

        // Add to database
        boolean success = plugin.getDatabaseManager().addLoreEntry(entry);

        if (success) {
            loreByType.get(entry.getType()).add(entry);
            logger.debug("Lore entry added successfully: " + entry.getId());

            if (!plugin.getConfigManager().requireApproval()) {
                boolean approved = approveLoreEntrySync(entry.getUUID());
                logger.debug("Auto-approved entry '" + entry.getName() + "' (workflow disabled): " + approved);
            }

            for (LorePostProcessor processor : postProcessors) {
                if (processor.appliesTo(entry) && !processor.process(entry)) {
                    rollbackEntry(entry);
                    return false;
                }
            }
        } else {
            logger.warning("Failed to add lore entry to database: " + entry.getName());
        }
        return success;
    }

    private void rollbackEntry(LoreEntry entry) {
        logger.warning("Post-processing failed for '" + entry.getName() + "' - rolling back persisted entry");
        try {
            UUID entryUUID = UUID.fromString(entry.getId());
            plugin.getDatabaseManager().deleteLoreEntry(entryUUID);
            loreByType.get(entry.getType()).remove(entry);
        } catch (Exception e) {
            logger.warning("Rollback failed for '" + entry.getName() + "': " + e.getMessage());
        }
    }

    /**
     * Get a lore entry by ID (synchronous internal method).
     *
     * @param id The UUID of the lore entry
     * @return The lore entry, or null if not found
     */
    public LoreEntry getLoreEntrySync(UUID id) {
        return getCachedEntries().stream()
                .filter(entry -> entry.getUUID().equals(id))
                .findFirst()
                .orElse(null);
    }

    /**
     * Get a lore entry by ID string (synchronous internal method).
     *
     * @param id The string ID of the lore entry
     * @return Optional containing the lore entry, or empty if not found
     */
    public Optional<LoreEntry> getLoreEntryByIdSync(String id) {
        return getCachedEntries().stream()
                .filter(entry -> entry.getId().equals(id))
                .findFirst();
    }

    /**
     * Get all lore entries of a specific type (synchronous internal method).
     *
     * @param type The type of lore entries to get
     * @return A list of matching lore entries
     */
    public List<LoreEntry> getLoreEntriesByTypeSync(LoreType type) {
        return new ArrayList<>(loreByType.get(type));
    }

    /**
     * Get all approved lore entries (synchronous internal method).
     *
     * @return A list of approved lore entries
     */
    public List<LoreEntry> getApprovedLoreEntriesSync() {
        return getCachedEntries().stream()
            .filter(LoreEntry::isApproved)
            .collect(Collectors.toList());
    }

    /**
     * Approve a lore entry (synchronous internal method).
     *
     * @param id The UUID of the lore entry to approve
     * @return True if successful, false otherwise
     */
    public boolean approveLoreEntrySync(UUID id) {
        LoreEntry entry = loreFinder.getLoreEntry(id);
        if (entry == null) {
            logger.warning("Attempted to approve non-existent lore entry: " + id);
            return false;
        }

        // Use the dedicated approval method that only updates approval_status.
        // Previously this called updateLoreEntry() which created a new submission
        // version, causing slug UNIQUE constraint violations (bug-01/bug-02).
        boolean success = plugin.getDatabaseManager().approveLoreEntry(id.toString(), "Server");
        if (success) {
            entry.setApproved(true);
            logger.debug("Lore entry approved: " + id);

            // Create Dynmap marker now that entry is approved
            if (plugin.isDynmapAvailable()) {
                try {
                    plugin.getDynmapIntegration().getMarkerManager().createOrUpdateMarker(entry);
                } catch (Exception e) {
                    logger.debug("Failed to create Dynmap marker on approval: " + e.getMessage());
                }
            }

            // Refresh proximity cache so approved location entry is discoverable immediately
            if (entry.getLocation() != null && plugin.getDiscoveryManager() != null) {
                plugin.getDiscoveryManager().refreshLocationCache();
                plugin.getDiscoveryManager().discoverNearbyNow(entry);
            }
        } else {
            logger.warning("Failed to approve lore entry: " + id);
        }
        return success;
    }

    public boolean updateLoreEntryInPlace(LoreEntry entry) {
        boolean success = plugin.getDatabaseManager().updateLoreEntryInPlace(entry);
        if (success) {
            // Mutate the in-memory cached instance to reflect edits
            LoreEntry cached = loreFinder.getLoreEntry(entry.getUUID());
            if (cached != null) {
                cached.setName(entry.getName());
                if (entry.getDescription() != null) cached.setDescription(entry.getDescription());
                if (entry.getVisibility() != null) cached.setVisibility(entry.getVisibility());
            }
            logger.debug("Lore entry updated in-place: " + entry.getId());

            // Refresh proximity cache in case location data changed
            if (plugin.getDiscoveryManager() != null) {
                plugin.getDiscoveryManager().refreshLocationCache();
            }
        } else {
            logger.warning("Failed to update lore entry in-place: " + entry.getId());
        }
        return success;
    }

    public boolean rejectLoreEntrySync(UUID id) {
        return rejectLoreEntrySync(id, null);
    }

    public boolean rejectLoreEntrySync(UUID id, String reason) {
        LoreEntry entry = loreFinder.getLoreEntry(id);
        if (entry == null) {
            logger.warning("Attempted to reject non-existent lore entry: " + id);
            return false;
        }
        if (entry.isApproved()) {
            logger.warning("Attempted to reject already-approved lore entry: " + id);
            return false;
        }
        boolean success = plugin.getDatabaseManager().rejectLoreEntry(id.toString(), reason);
        if (success) {
            logger.info("Lore entry rejected: " + id + (reason != null ? " reason=" + reason : ""));
        } else {
            logger.warning("Failed to reject lore entry: " + id);
        }
        return success;
    }

    /**
     * Reload all lore entries from the database
     */
    /**
     * Reloads lore entries and the caches derived from them.
     *
     * <p>The proximity cache refresh is not optional (#1953). {@code reloadLore()} used to call
     * {@code loadLoreEntries()} alone, so {@code DiscoveryListener} kept the location buckets it
     * built at construction. After a reload that genuinely repaired every entry's location, a
     * player could still walk through a landmark and discover nothing, because the cache being
     * consulted was the empty snapshot from startup — and the only way out was a full restart.
     * Reload is the documented recovery path, so it has to actually recover.</p>
     */
    public void reloadLore() {
        logger.debug("Reloading lore entries...");
        loadLoreEntries();
        if (plugin.getDiscoveryManager() != null) {
            plugin.getDiscoveryManager().refreshLocationCache();
        }
    }

    /**
     * Find lore entries near a location (synchronous internal method).
     *
     * @param location The location to search near
     * @param radius The search radius in blocks
     * @return A list of nearby lore entries
     */
    public List<LoreEntry> findNearbyLoreEntriesSync(Location location, double radius) {
        if (location == null) {
            logger.warning("Attempted to find nearby lore with null location");
            return new ArrayList<>();
        }

        return getCachedEntries().stream()
                .filter(LoreEntry::isApproved)
                .filter(entry -> {
                    if (entry.getLocation() == null) return false;
                    if (entry.getLocation().getWorld() == null) return false;
                    if (location.getWorld() == null) return false;
                    try {
                        return entry.getLocation().getWorld().getName().equals(location.getWorld().getName())
                            && entry.getLocation().distance(location) <= radius;
                    } catch (IllegalArgumentException e) {
                        logger.debug("Error calculating distance for lore: " + entry.getId());
                        return false;
                    }
                })
                .collect(Collectors.toList());
    }

    /**
     * Export all lore entries to JSON
     *
     * @return A string containing the JSON representation of all lore entries
     */
    public String exportToJson() {
        return plugin.getDatabaseManager().exportLoreEntriesToJson();
    }    /**
     * Remove a lore entry from the in-memory caches.
     *
     * @param entry The lore entry to remove
     */
    public void removeLoreEntry(LoreEntry entry) {
        List<LoreEntry> typeList = loreByType.get(entry.getType());
        if (typeList != null) {
            typeList.remove(entry);
        }
    }

    /**
     * Clean up resources when the plugin is disabled
     */
    public void cleanup() {
        logger.debug("Cleaning up lore manager...");

        // Cleanup item manager first
        if (itemManager != null) {
            itemManager.cleanup();
            itemManager = null;
        }

        loreByType.clear();
        instance = null;
    }

    /**
     * Get the item manager for handling all item-related operations.
     *
     * @return The ItemManager instance, or null if not initialized
     */
    public ItemManager getItemManager() {
        return itemManager;
    }

    /**
     * Get a handler for a specific lore type
     *
     * @param type The lore type
     * @return The handler, or null if not found
     */
    public LoreHandler getHandler(LoreType type) {
        if (initializing) {
            logger.warning("Handler requested during LoreManager initialization - potential circular dependency");
        }
        return plugin.getHandlerFactory().getHandler(type);
    }

    /**
     * Get a lore entry by ID string
     */
    public Optional<LoreEntry> getLoreById(String id) {
        return getCachedEntries().stream()
                .filter(entry -> entry.getId().equals(id))
                .findFirst();
    }

    /**
     * Get lore entries by name (partial match)
     */
    public List<LoreEntry> getLoreByName(String nameFragment) {
        return getCachedEntries().stream()
                .filter(entry -> entry.getName().toLowerCase().contains(nameFragment.toLowerCase()))
                .collect(Collectors.toList());
    }

    /**
     * Handle player head lore specifically (filter by metadata)
     */
    public List<LoreEntry> getPlayerHeadLore() {
        return getLoreEntriesByTypeSync(LoreType.HEAD).stream()
            .filter(entry -> "player".equals(entry.getMetadata("head_type")))
            .collect(Collectors.toList());
    }

    /**
     * Handle mob head lore specifically (filter by metadata)
     */
    public List<LoreEntry> getMobHeadLore() {
        return getLoreEntriesByTypeSync(LoreType.HEAD).stream()
            .filter(entry -> "mob".equals(entry.getMetadata("head_type")))
            .collect(Collectors.toList());
    }

    /**
     * Get all lore related to wearable items
     */
    public List<LoreEntry> getWearableLore() {
        // Now just return all HEAD type entries, as they include all head subtypes
        return getLoreEntriesByTypeSync(LoreType.HEAD);
    }

    /**
     * Get all location-based lore
     */
    public List<LoreEntry> getLocationLore() {
        List<LoreEntry> locations = new ArrayList<>();
        locations.addAll(getLoreEntriesByTypeSync(LoreType.LANDMARK));
        locations.addAll(getLoreEntriesByTypeSync(LoreType.CITY));
        locations.addAll(getLoreEntriesByTypeSync(LoreType.PATH));
        return locations;
    }

    /**
     * Get all faction and player-related lore
     */
    public List<LoreEntry> getCharacterLore() {
        List<LoreEntry> characters = new ArrayList<>();
        characters.addAll(getLoreEntriesByTypeSync(LoreType.PLAYER));
        characters.addAll(getLoreEntriesByTypeSync(LoreType.FACTION));
        return characters;
    }

    /**
     * Get all gameplay-related lore
     */
    public List<LoreEntry> getGameplayLore() {
        List<LoreEntry> gameplay = new ArrayList<>();
        gameplay.addAll(getLoreEntriesByTypeSync(LoreType.ENCHANTMENT));
        gameplay.addAll(getLoreEntriesByTypeSync(LoreType.ITEM));
        gameplay.addAll(getLoreEntriesByTypeSync(LoreType.QUEST));
        return gameplay;
    }

    /**
     * Clear all lore entries
     */
    public void clearAllLore() {
        for (List<LoreEntry> entries : loreByType.values()) {
            entries.clear();
        }
    }

    /**
     * Get the lore finder instance
     */
    public LoreFinder getLoreFinder() {
        return loreFinder;
    }

    /**
     * Returns a derived set of all cached entries from the loreByType map.
     * This is the single authoritative source of all in-memory lore entries.
     */
    Set<LoreEntry> getCachedEntries() {
        return loreByType.values().stream()
                .flatMap(List::stream)
                .collect(Collectors.toSet());
    }

    /**
     * Get a lore entry by its name (synchronous internal method).
     *
     * @param name The name of the lore entry
     * @return The lore entry, or null if not found
     */
    /**
     * Deterministic order for resolving a name that matches more than one entry (#2009).
     *
     * getCachedEntries() collects into a Set, so iteration order is a hash artifact: it can differ
     * between two runs of the same server on the same data. Picking findFirst() out of that meant a
     * duplicated name resolved to a different entry after a restart, and /lore edit could land on a
     * different row than the one the operator had just read.
     *
     * The ranking mirrors the item fix's "ORDER BY is_obtainable DESC, id ASC": prefer the entry a
     * player could actually encounter, then break the tie on something stable. A live entry outranks
     * an archived one, an approved entry outranks a pending one, and id is the final tiebreak because
     * it never changes.
     */
    // Package-private rather than private so LoreNameResolutionTest can assert the ordering
    // directly. The property under test is "same winner regardless of input order", which cannot be
    // demonstrated through a public method without standing up a full manager and cache.
    static final Comparator<LoreEntry> NAME_RESOLUTION_ORDER =
        Comparator.comparing(LoreEntry::isArchived)                       // false (live) first
            .thenComparing(Comparator.comparing(LoreEntry::isApproved).reversed())  // true first
            .thenComparing(entry -> entry.getId() == null ? "" : entry.getId());

    public LoreEntry getLoreEntryByNameSync(String name) {
        logger.debug("Looking up lore entry by name: " + name);

        return getCachedEntries().stream()
            .filter(entry -> entry.getName().equalsIgnoreCase(name))
            .min(NAME_RESOLUTION_ORDER)
            .orElse(null);
    }

    /**
     * Get all lore entries (synchronous internal method).
     *
     * @return A list of all lore entries
     */
    public List<LoreEntry> getAllLoreEntriesSync() {
        return new ArrayList<>(getCachedEntries());
    }

    /**
     * Get total count of cached lore entries without copying the list.
     */
    public int getLoreEntryCount() {
        return loreByType.values().stream().mapToInt(List::size).sum();
    }

    /**
     * Get a paginated subset of cached lore entries.
     */
    public List<LoreEntry> getLoreEntriesPaginated(int offset, int limit) {
        return getCachedEntries().stream()
            .skip(offset)
            .limit(limit)
            .collect(Collectors.toList());
    }

    /**
     * Find lore entries whose name or UUID starts with the given fragment (case-insensitive).
     *
     * @param startsWith The string fragment to match at the start of name or UUID
     * @return A list of matching lore entries
     */
    public List<LoreEntry> findLoreEntriesSync(String startsWith) {
        String fragment = startsWith.toLowerCase();
        List<LoreEntry> result = new ArrayList<>();
        for (LoreEntry entry : getCachedEntries()) {
            if (entry.getId().toLowerCase().startsWith(fragment) ||
                entry.getName().toLowerCase().startsWith(fragment)) {
                result.add(entry);
            }
        }
        return result;
    }

    // ==================== ILoreService Interface Implementation ====================
    // These async methods wrap the synchronous methods for cross-plugin access

    @Override
    public CompletableFuture<Optional<LoreEntry>> getLoreEntry(UUID id) {
        return CompletableFuture.supplyAsync(() -> Optional.ofNullable(getLoreEntrySync(id)));
    }

    @Override
    public CompletableFuture<Optional<LoreEntry>> getLoreEntryByName(String name) {
        return CompletableFuture.supplyAsync(() -> Optional.ofNullable(getLoreEntryByNameSync(name)));
    }

    @Override
    public CompletableFuture<List<LoreEntry>> getLoreEntriesByType(LoreType type) {
        return CompletableFuture.supplyAsync(() -> getLoreEntriesByTypeSync(type));
    }

    @Override
    public CompletableFuture<List<LoreEntry>> getApprovedLoreEntries() {
        return CompletableFuture.supplyAsync(this::getApprovedLoreEntriesSync);
    }

    @Override
    public CompletableFuture<List<LoreEntry>> getAllLoreEntries() {
        return CompletableFuture.supplyAsync(this::getAllLoreEntriesSync);
    }

    @Override
    public CompletableFuture<Boolean> addLoreEntry(LoreEntry entry) {
        return CompletableFuture.supplyAsync(() -> addLoreEntrySync(entry));
    }

    @Override
    public CompletableFuture<Boolean> approveLoreEntry(UUID id) {
        return CompletableFuture.supplyAsync(() -> approveLoreEntrySync(id));
    }

    @Override
    public CompletableFuture<List<LoreEntry>> findNearbyLoreEntries(Location location, double radius) {
        return CompletableFuture.supplyAsync(() -> findNearbyLoreEntriesSync(location, radius));
    }

    @Override
    public CompletableFuture<List<LoreEntry>> findLoreEntries(String nameFragment) {
        return CompletableFuture.supplyAsync(() -> findLoreEntriesSync(nameFragment));
    }

    @Override
    public boolean isInFallbackMode() {
        // Check if database is unavailable
        return plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected();
    }
}
