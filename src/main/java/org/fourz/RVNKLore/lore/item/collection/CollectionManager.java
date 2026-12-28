package org.fourz.RVNKLore.lore.item.collection;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.rvnkcore.util.log.LogManager;
import org.fourz.RVNKLore.lore.item.ItemProperties;
import org.fourz.RVNKLore.lore.item.cosmetic.HeadCollection;
import org.fourz.RVNKLore.data.DatabaseConnection;
import org.fourz.RVNKLore.data.DatabaseHelper;
import org.fourz.RVNKLore.data.ItemRepository;
import org.fourz.RVNKLore.data.model.CollectionReward;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.fourz.RVNKLore.data.repository.CollectionRewardRepository;
import org.fourz.RVNKLore.lore.item.collection.reward.RewardHandlerRegistry;
import org.fourz.RVNKLore.lore.item.collection.event.CollectionChangeEvent;
import org.fourz.RVNKLore.lore.item.collection.event.CollectionEventType;
import org.fourz.RVNKLore.service.ICollectionService;
import org.fourz.RVNKLore.achievement.Achievement;
import org.fourz.RVNKLore.achievement.AchievementManager;
import org.fourz.RVNKLore.lore.item.collection.progress.BukkitMainThread;
import org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressStore;
import org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressTracker;
import org.fourz.RVNKLore.lore.item.collection.progress.CollectionSql;
import org.fourz.RVNKLore.lore.item.collection.reward.CollectionAchievements;
import org.fourz.RVNKLore.lore.item.collection.reward.CollectionUnlockRewardHandler;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages item collections and thematic groupings within the lore system.
 * Handles organization, tracking, and distribution of items across different collections.
 * This manager coordinates with the CosmeticItem for head collections while
 * also providing a unified interface for managing different types of items.
 * 
 * Implements ICollectionService for cross-plugin access via RVNKCore ServiceRegistry.
 */
public class CollectionManager implements ICollectionService {
    
    /** Tracks whether the service is operating in degraded mode due to errors */
    private volatile boolean fallbackMode = false;
    private final RVNKLore plugin;
    private final LogManager logger;
    private final Map<String, LoreCollection> collections = new ConcurrentHashMap<>();
    private final Map<String, CollectionTheme> themes = new ConcurrentHashMap<>();
    private final RewardHandlerRegistry rewardHandlers;
    private final DatabaseHelper dbHelper;
    /** One thread for all collection progress and claim work: no main-thread I/O, no races in-process (#2870). */
    private final ExecutorService progressWorker;
    private final CollectionProgressStore progressStore;
    private final CollectionProgressTracker progressTracker;

    public CollectionManager(RVNKLore plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "CollectionManager");
        // Own instance, as ItemRepository does. DatabaseHelper is stateless beyond the plugin
        // handle and resolves the DatabaseManager at use time, so this carries no ordering risk —
        // unlike reading DatabaseManager.getDatabaseHelper() from a manager that may not have
        // finished constructing.
        this.dbHelper = new DatabaseHelper(plugin);
        this.rewardHandlers = new RewardHandlerRegistry(plugin);
        this.progressWorker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "RVNKLore-collections");
            t.setDaemon(true);
            return t;
        });
        // Every table the store touches is cluster-shared (LoreTableScope), so reads use the
        // cluster pool when there is one, matching where DatabaseHelper sends the writes (#1834).
        this.progressStore = new CollectionProgressStore(
                CollectionSql.of(dbHelper, sql -> {
                    var dm = plugin.getDatabaseManager();
                    DatabaseConnection pool = dm.getClusterConnection() != null ? dm.getClusterConnection() : dm.getDatabaseConnection();
                    return pool.getConnection();
                }),
                base -> plugin.getDatabaseManager().getDatabaseConnection().table(base));
        rewardHandlers.register(new CollectionUnlockRewardHandler(progressStore, this::getCollectionSync, logger));
        this.progressTracker = new CollectionProgressTracker(
                progressStore,
                () -> new ArrayList<>(collections.values()),
                rewardHandlers::getHandler,
                collectionId -> {
                    CollectionRewardRepository repo = getRewardRepository();
                    return repo == null ? List.of() : repo.findByCollection(collectionId).join();
                },
                new BukkitMainThread(plugin),
                this::onCollectionCompleted,
                progressWorker,
                logger::warning,
                System::currentTimeMillis);
        initializeCollections();
        logger.debug("CollectionManager initialized with reward handlers");
    }

    private void initializeCollections() {
        createDefaultThemes();

        // Load collections from database if available
        try {
            loadCollectionsFromDatabase();
        } catch (Exception e) {
            logger.warning("Failed to load collections from database, using defaults");
            // Fall through to create defaults
        }

        // Create defaults if no collections loaded
        if (collections.isEmpty()) {
            createCollection("starter_items", "Starter Collection", "Basic items for new players");
            createCollection("rare_finds", "Rare Discoveries", "Uncommon items found throughout the world");
            createCollection("legendary_artifacts", "Legendary Artifacts", "Powerful items of great significance");
            logger.debug("Default collections initialized");
        }

        // Load items for all collections from database
        for (LoreCollection collection : new ArrayList<>(collections.values())) {
            try {
                loadItemsForCollectionSync(collection);
            } catch (Exception e) {
                logger.warning("Failed to load items for collection " + collection.getId() + ": " + e.getMessage());
            }
        }
    }

    private void createDefaultThemes() {
        for (CollectionTheme theme : CollectionTheme.values()) {
            themes.put(theme.name().toLowerCase(), theme);
            logger.debug("Registered collection theme: " + theme.getDisplayName());
        }
    }

    /**
     * Creates a new collection with validation (sync internal method)
     * 
     * @param id Collection identifier
     * @param name Display name
     * @param description Collection description
     * @return The created collection, or null if validation failed
     */
    public LoreCollection createCollectionSync(String id, String name, String description) {
        // Validate the collection before creation
        if (!validateNewCollection(id, name, description)) {
            logger.warning("Failed to create collection due to validation errors: " + id);
            return null;
        }
        
        LoreCollection collection = new LoreCollection(id, name, description);
        collections.put(id, collection);
        logger.debug("Created collection: " + name + " (" + id + ")");
        return collection;
    }
    
    /**
     * Creates a new collection with validation (async interface method).
     * Implements ICollectionService.createCollection().
     */
    @Override
    public CompletableFuture<Optional<LoreCollection>> createCollection(String id, String name, String description) {
        return CompletableFuture.supplyAsync(() -> Optional.ofNullable(createCollectionSync(id, name, description)));
    }
    
    /**
     * Validate a new collection before creation
     * 
     * @param id Collection identifier
     * @param name Display name
     * @param description Collection description
     * @return True if valid, false otherwise
     */
    private boolean validateNewCollection(String id, String name, String description) {
        if (id == null || id.trim().isEmpty()) {
            logger.warning("Collection validation failed: missing or empty ID");
            return false;
        }
        
        if (name == null || name.trim().isEmpty()) {
            logger.warning("Collection validation failed: missing or empty name");
            return false;
        }
        
        // Check for duplicate IDs
        if (collections.containsKey(id)) {
            logger.warning("Collection validation failed: duplicate ID - " + id);
            return false;
        }
        
        // Validate ID format (lowercase alphanumeric + underscore)
        if (!id.matches("^[a-z0-9_]+$")) {
            logger.warning("Collection validation failed: invalid ID format - " + id);
            return false;
        }
        
        logger.debug("Collection validation passed: " + id);
        return true;
    }
    
    /**
     * Validate an existing collection
     * 
     * @param collection The collection to validate
     * @return True if valid, false otherwise
     */
    private boolean validateCollection(LoreCollection collection) {
        if (collection == null) {
            logger.warning("Collection validation failed: null collection");
            return false;
        }
        
        if (collection.getId() == null || collection.getId().trim().isEmpty()) {
            logger.warning("Collection validation failed: missing or empty ID");
            return false;
        }
        
        if (collection.getName() == null || collection.getName().trim().isEmpty()) {
            logger.warning("Collection validation failed: missing or empty name");
            return false;
        }
        
        logger.debug("Collection validation passed: " + collection.getId());
        return true;
    }
    
    /**
     * Gets a collection by its ID (sync internal method).
     */
    public LoreCollection getCollectionSync(String id) {
        if (id == null || id.trim().isEmpty()) {
            logger.warning("Cannot retrieve collection: null or empty ID provided");
            return null;
        }
        
        LoreCollection collection = collections.get(id);
        if (collection == null) {
            logger.debug("Collection not found: " + id);
        }
        
        return collection;
    }
    
    /**
     * Gets a collection by its ID (async interface method).
     * Implements ICollectionService.getCollection().
     */
    @Override
    public CompletableFuture<Optional<LoreCollection>> getCollection(String id) {
        return CompletableFuture.supplyAsync(() -> Optional.ofNullable(getCollectionSync(id)));
    }

    /**
     * Gets all collections (sync internal method).
     */
    public Map<String, LoreCollection> getAllCollectionsSync() {
        return new HashMap<>(collections);
    }
    
    /**
     * Gets all collections (async interface method).
     * Implements ICollectionService.getAllCollections().
     */
    @Override
    public CompletableFuture<Map<String, LoreCollection>> getAllCollections() {
        return CompletableFuture.supplyAsync(this::getAllCollectionsSync);
    }

    public ItemStack createCollectionItem(ItemProperties properties) {
        if (properties == null) {
            throw new IllegalArgumentException("ItemProperties cannot be null");
        }
        Material material = properties.getMaterial();
        if (material == null) {
            material = Material.PAPER;
        }
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            if (properties.getDisplayName() != null) {
                meta.setDisplayName(properties.getDisplayName());
            }
            List<String> lore = properties.getLore();
            if (lore == null) {
                lore = new ArrayList<>();
            }
            String collectionId = properties.getCollectionId();
            if (collectionId != null) {
                LoreCollection collection = getCollectionSync(collectionId);
                if (collection != null) {
                    lore.add("§7Collection: §a" + collection.getName());
                }
            }
            if (properties.getRarityLevel() != null) {
                lore.add("§7Rarity: §e" + properties.getRarityLevel());
            }
            meta.setLore(lore);            
            meta.setCustomModelData(properties.getCustomModelData());            
            item.setItemMeta(meta);
        }
        logger.debug("Created collection item: " + properties.getDisplayName());
        return item;
    }

    /**
     * Adds an item to a collection (sync internal method).
     */
    public boolean addItemToCollectionSync(String collectionId, ItemStack item) {
        LoreCollection collection = getCollectionSync(collectionId);
        if (collection == null) {
            logger.warning("Cannot add item to non-existent collection: " + collectionId);
            return false;
        }
        collection.addItem(item);
        logger.debug("Added item to collection: " + collectionId);
        return true;
    }
    
    /**
     * Adds an item to a collection (async interface method).
     * Implements ICollectionService.addItemToCollection().
     */
    @Override
    public CompletableFuture<Boolean> addItemToCollection(String collectionId, ItemStack item) {
        return CompletableFuture.supplyAsync(() -> addItemToCollectionSync(collectionId, item));
    }

    /**
     * Removes an item from a collection (sync internal method).
     */
    public boolean removeItemFromCollectionSync(String collectionId, ItemStack item) {
        LoreCollection collection = getCollectionSync(collectionId);
        if (collection == null) {
            return false;
        }
        boolean removed = collection.removeItem(item);
        if (removed) {
            logger.debug("Removed item from collection: " + collectionId);
        }
        return removed;
    }
    
    /**
     * Removes an item from a collection (async interface method).
     * Implements ICollectionService.removeItemFromCollection().
     */
    @Override
    public CompletableFuture<Boolean> removeItemFromCollection(String collectionId, ItemStack item) {
        return CompletableFuture.supplyAsync(() -> removeItemFromCollectionSync(collectionId, item));
    }

    /**
     * Gets items in a collection (sync internal method).
     */
    public List<ItemStack> getCollectionItemsSync(String collectionId) {
        LoreCollection collection = getCollectionSync(collectionId);
        return collection != null ? collection.getItems() : new ArrayList<>();
    }
    
    /**
     * Gets items in a collection (async interface method).
     * Implements ICollectionService.getCollectionItems().
     */
    @Override
    public CompletableFuture<List<ItemStack>> getCollectionItems(String collectionId) {
        return CompletableFuture.supplyAsync(() -> getCollectionItemsSync(collectionId));
    }

    public Integer getItemCount(String collectionId) {
        LoreCollection collection = getCollectionSync(collectionId);
        return collection != null ? collection.getItemCount() : 0;
    }

    public void registerTheme(CollectionTheme theme) {
        if (theme == null) return;
        themes.put(theme.name().toLowerCase(), theme);
        logger.debug("Registered collection theme: " + theme.getDisplayName());
    }

    public CollectionTheme getTheme(String id) {
        return themes.get(id);
    }

    public Map<String, CollectionTheme> getAllThemes() {
        return new HashMap<>(themes);
    }

    public void shutdown() {
        // shutdownNow, never await: a queued claim may be waiting on the main thread, which is us.
        progressWorker.shutdownNow();
        collections.clear();
        themes.clear();
        logger.debug("CollectionManager shutdown");
    }

    /**
     * Initialize collections from database on startup
     */
    private void loadCollectionsFromDatabase() {
        if (plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected()) {
            logger.warning("Database not available - using default collections only");
            return;
        }
        ItemRepository repository = new ItemRepository(plugin, plugin.getDatabaseManager().getDatabaseConnection());
        List<LoreCollection> loadedCollections = repository.loadAllCollections().join();
        for (LoreCollection collection : loadedCollections) {
            collections.put(collection.getId(), collection);
            logger.debug("Loaded collection from database: " + collection.getName());
        }
        Map<String, List<UUID>> entryIds = repository.loadCollectionEntryIds().join();
        for (Map.Entry<String, List<UUID>> e : entryIds.entrySet()) {
            LoreCollection col = collections.get(e.getKey());
            if (col != null) e.getValue().forEach(col::addRequiredEntry);
        }
        logger.debug("Loaded " + loadedCollections.size() + " collections from database");
    }

    /**
     * Save a collection to the database with enhanced error handling (sync internal method)
     *
     * @param collection The collection to persist
     * @return True if successfully saved
     */
    public boolean saveCollectionSync(LoreCollection collection) {
        if (!validateCollection(collection)) {
            logger.warning("Cannot save invalid collection");
            return false;
        }
        
        if (plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected()) {
            logger.warning("Database not available - collection will not be persisted");
            fallbackMode = true;
            return false;
        }
        
        try {
            ItemRepository repository = new ItemRepository(plugin, plugin.getDatabaseManager().getDatabaseConnection());
            boolean saved = repository.saveCollection(collection).join();
            
            if (saved) {
                logger.debug("Successfully saved collection: " + collection.getId());
                // Update the in-memory collection
                collections.put(collection.getId(), collection);
            } else {
                logger.warning("Failed to save collection: " + collection.getId());
            }
            
            return saved;
        } catch (Exception e) {
            logger.error("Error saving collection: " + collection.getId(), e);
            fallbackMode = true;
            return false;
        }
    }
    
    /**
     * Save a collection to the database (async interface method).
     * Implements ICollectionService.saveCollection().
     */
    @Override
    public CompletableFuture<Boolean> saveCollection(LoreCollection collection) {
        return CompletableFuture.supplyAsync(() -> saveCollectionSync(collection));
    }

    /**
     * Load items for a collection from the database (sync internal method).
     * Populates the collection with items persisted to the collection_item junction table.
     *
     * @param collection The collection to load items into
     * @return True if items were loaded successfully
     */
    public boolean loadItemsForCollectionSync(LoreCollection collection) {
        if (collection == null) {
            logger.warning("Cannot load items for null collection");
            return false;
        }

        if (plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected()) {
            logger.debug("Database not available - skipping item loading for collection: " + collection.getId());
            return false;
        }

        try {
            // First, get item IDs from the junction table
            ItemRepository repository = new ItemRepository(plugin, plugin.getDatabaseManager().getDatabaseConnection());

            // Get the numeric collection ID from database
            int collectionDbId = getCollectionDatabaseId(collection.getId());
            if (collectionDbId <= 0) {
                logger.warning("Collection not found in database: " + collection.getId());
                return false;
            }

            // Query items in this collection (ordered by sequence_number)
            List<ItemProperties> itemProps = repository.getItemsByCollection(collectionDbId).join();

            if (itemProps.isEmpty()) {
                logger.debug("No items found for collection: " + collection.getId());
                return true;
            }

            // Convert ItemProperties to ItemStack and add to collection
            for (ItemProperties props : itemProps) {
                if (props != null && props.getMaterial() != null) {
                    ItemStack item = new ItemStack(props.getMaterial());
                    ItemMeta meta = item.getItemMeta();
                    if (meta != null && props.getDisplayName() != null) {
                        meta.setDisplayName(props.getDisplayName());
                    }
                    if (meta != null && props.getCustomModelData() > 0) {
                        meta.setCustomModelData(props.getCustomModelData());
                    }
                    if (meta != null) {
                        item.setItemMeta(meta);
                    }
                    collection.addItem(item);
                }
            }

            logger.debug("Loaded " + itemProps.size() + " items for collection: " + collection.getId());
            return true;
        } catch (Exception e) {
            logger.error("Failed to load items for collection: " + collection.getId(), e);
            return false;
        }
    }

    /**
     * Load items for a collection from the database (async interface method).
     *
     * @param collection The collection to load items into
     * @return CompletableFuture that completes with true if successful
     */
    public CompletableFuture<Boolean> loadItemsForCollection(LoreCollection collection) {
        return CompletableFuture.supplyAsync(() -> loadItemsForCollectionSync(collection));
    }

    /**
     * Get the numeric database ID for a collection by its string ID.
     * Queries collection.collection_id directly — avoids the getAllCollections()
     * mismatch where that method returns display names, not string IDs.
     */
    private int getCollectionDatabaseId(String collectionId) {
        if (!plugin.getDatabaseManager().isConnected()) return -1;
        DatabaseConnection dbConn = plugin.getDatabaseManager().getDatabaseConnection();
        String sql = "SELECT id FROM " + dbConn.table(DatabaseConnection.TABLE_COLLECTION) + " WHERE collection_id = ? LIMIT 1";
        try (Connection conn = dbConn.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, collectionId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        } catch (SQLException e) {
            logger.debug("Failed to lookup collection database ID: " + collectionId);
            return -1;
        }
    }

    /**
     * Get a player's progress for a specific collection (sync internal method)
     * 
     * @param playerId The player's UUID
     * @param collectionId The collection identifier
     * @return Progress value between 0.0 and 1.0
     */
    public double getPlayerProgressSync(UUID playerId, String collectionId) {
        if (playerId == null || collectionId == null) {
            return 0.0;
        }
        
        if (plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected()) {
            logger.warning("Database not available - cannot retrieve player progress");
            fallbackMode = true;
            return 0.0;
        }
        
        ItemRepository repository = new ItemRepository(plugin, plugin.getDatabaseManager().getDatabaseConnection());
        return repository.getPlayerCollectionProgress(playerId.toString(), collectionId).join();
    }
    
    /**
     * Get a player's progress for a specific collection (async interface method).
     * Implements ICollectionService.getPlayerProgress().
     */
    @Override
    public CompletableFuture<Double> getPlayerProgress(UUID playerId, String collectionId) {
        return CompletableFuture.supplyAsync(() -> getPlayerProgressSync(playerId, collectionId));
    }

    /**
     * Update a player's progress for a collection (sync internal method)
     * 
     * @param playerId The player's UUID
     * @param collectionId The collection identifier
     * @param progress Progress value between 0.0 and 1.0
     * @return True if successfully updated
     */
    public boolean updatePlayerProgressSync(UUID playerId, String collectionId, double progress) {
        if (playerId == null || collectionId == null || progress < 0.0 || progress > 1.0) {
            logger.warning("Invalid parameters for progress update");
            return false;
        }
        
        if (plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected()) {
            logger.warning("Database not available - cannot update player progress");
            return false;
        }
        
        ItemRepository repository = new ItemRepository(plugin, plugin.getDatabaseManager().getDatabaseConnection());
        boolean updated = repository.updatePlayerCollectionProgress(playerId.toString(), collectionId, progress).join();
        
        if (updated) {
            logger.debug("Updated progress for player " + playerId + " in collection " + collectionId + ": " + String.format("%.1f%%", progress * 100));
            
            // Check for completion and trigger rewards
            if (progress >= 1.0) {
                handleCollectionCompletion(playerId, collectionId);
            }
        }
        
        return updated;
    }
    
    /**
     * Update a player's progress for a collection (async interface method).
     * Implements ICollectionService.updatePlayerProgress().
     */
    @Override
    public CompletableFuture<Boolean> updatePlayerProgress(UUID playerId, String collectionId, double progress) {
        return CompletableFuture.supplyAsync(() -> updatePlayerProgressSync(playerId, collectionId, progress));
    }
    
    /**
     * Handle collection completion events and rewards
     * 
     * @param playerId The player who completed the collection
     * @param collectionId The completed collection
     */
    private void handleCollectionCompletion(UUID playerId, String collectionId) {
        LoreCollection collection = getCollectionSync(collectionId);
        if (collection == null) {
            logger.warning("Cannot handle completion for unknown collection: " + collectionId);
            return;
        }
        try {
            // Stamped once in SQL; only the first caller signals (#2870).
            if (progressStore.markCompletedOnce(playerId, collectionId, System.currentTimeMillis())) {
                onCollectionCompleted(playerId, collection);
            }
        } catch (SQLException e) {
            logger.warning("Could not stamp completion of " + collectionId + " for " + playerId + ": " + e.getMessage());
        }
    }

    /**
     * The once-per-player completion signal (#2870): the async CollectionChangeEvent (in-game
     * message via CollectionNotificationListener, Discord webhook) and, on the main thread, the
     * achievement hooks - "first_collection" and any COLLECTION_COMPLETE achievement for this set.
     */
    private void onCollectionCompleted(UUID playerId, LoreCollection collection) {
        logger.info("Player " + playerId + " completed collection " + collection.getId());
        fireCollectionEvent(collection, playerId, CollectionEventType.COMPLETED, 0.99, 1.0);
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player player = Bukkit.getPlayer(playerId);
                AchievementManager achievements = plugin.getAchievementManager();
                if (player != null && player.isOnline() && achievements != null) {
                    achievements.onCollectionComplete(player, collection.getId());
                }
            });
        } catch (Exception e) {
            // Plugin disabling: the completion is stamped; the achievement catches up never, so log it.
            logger.warning("Completion achievements not run for " + playerId + ": " + e.getMessage());
        }
    }

    /** The handler for a reward type, or null (#2870: used to validate rewards added by command). */
    public org.fourz.RVNKLore.lore.item.collection.reward.CollectionRewardHandler getRewardHandler(CollectionReward.RewardType type) {
        return rewardHandlers.getHandler(type);
    }

    /** Lock or open a collection, in the database and the cache (#2870). Async. */
    public CompletableFuture<Boolean> setLocked(String collectionId, boolean locked) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                boolean ok = progressStore.setLocked(collectionId, locked);
                LoreCollection cached = collections.get(collectionId);
                if (ok && cached != null) cached.setLocked(locked);
                return ok;
            } catch (SQLException e) {
                logger.warning("Could not set lock on " + collectionId + ": " + e.getMessage());
                return false;
            }
        }, progressWorker);
    }

    /** Progress, completion and claims (#2870). */
    public CollectionProgressTracker getProgressTracker() {
        return progressTracker;
    }

    /**
     * Register the achievements that collection rewards define (custom ACHIEVEMENT and TITLE
     * rewards), so their badges show after a restart. Achievements live in memory only. Async.
     */
    public void registerRewardAchievements(AchievementManager achievements) {
        if (achievements == null) return;
        progressWorker.execute(() -> {
            CollectionRewardRepository repo = getRewardRepository();
            if (repo == null) return;
            int n = 0;
            for (LoreCollection c : new ArrayList<>(collections.values())) {
                try {
                    for (CollectionReward r : repo.findByCollection(c.getId()).join()) {
                        Achievement def = CollectionAchievements.definition(r);
                        if (def != null && achievements.getAchievement(def.getId()).isEmpty()) {
                            achievements.registerAchievement(def);
                            n++;
                        }
                    }
                } catch (Exception e) {
                    logger.debug("Reward achievements for " + c.getId() + " not loaded: " + e.getMessage());
                }
            }
            if (n > 0) logger.info("Registered " + n + " achievement(s) defined by collection rewards");
        });
    }

    /**
     * Grant collection rewards to a player (sync internal method). Delegates to the progress
     * tracker's claim, which pays each reward once (#2870). Blocks on SQL: call off the main
     * thread where possible; the async {@link #grantCollectionReward} does.
     *
     * @return true when at least one reward was paid
     */
    public boolean grantCollectionRewardSync(UUID playerId, String collectionId) {
        LoreCollection collection = getCollectionSync(collectionId);
        Player player = plugin.getServer().getPlayer(playerId);
        if (collection == null || player == null) {
            logger.warning("Cannot grant rewards - unknown collection or player offline: " + collectionId + " / " + playerId);
            return false;
        }
        CollectionProgressTracker.ClaimResult result = progressTracker.claimNow(player, collection, Set.of());
        if (result.paid() > 0) {
            fireRewardGranted(collection, playerId);
        }
        return result.paid() > 0;
    }

    /**
     * Grant collection rewards to a player (async interface method).
     * Implements ICollectionService.grantCollectionReward().
     */
    @Override
    public CompletableFuture<Boolean> grantCollectionReward(UUID playerId, String collectionId) {
        return CompletableFuture.supplyAsync(() -> grantCollectionRewardSync(playerId, collectionId), progressWorker);
    }

    /**
     * Emit collection change event for external plugins to listen to.
     * Maps internal ChangeType to public CollectionEventType and fires event.
     *
     * @param collection The collection that changed
     * @param changeType The type of change
     */
    /**
     * Fire a collection event for player progress changes.
     *
     * @param collection The collection
     * @param playerUuid The player affected
     * @param eventType The type of event
     * @param previousProgress Previous progress (0-1.0)
     * @param currentProgress Current progress (0-1.0)
     */
    private void fireCollectionEvent(LoreCollection collection, UUID playerUuid, CollectionEventType eventType,
                                     double previousProgress, double currentProgress) {
        // CollectionChangeEvent is an async event, and Bukkit refuses an async event fired from the
        // main thread. The old claim path did exactly that, so "collection complete" was never
        // delivered (#2870). Fire it from the worker when called on the main thread.
        if (Bukkit.isPrimaryThread()) {
            try {
                progressWorker.execute(() -> fireCollectionEvent(collection, playerUuid, eventType, previousProgress, currentProgress));
            } catch (Exception e) {
                logger.warning("Collection event not fired (worker stopped): " + e.getMessage());
            }
            return;
        }
        try {
            CollectionChangeEvent event = new CollectionChangeEvent(collection, playerUuid, eventType,
                    previousProgress, currentProgress);
            Bukkit.getPluginManager().callEvent(event);
            logger.debug("Fired " + eventType + " event for collection " + collection.getId() +
                    " player " + playerUuid);
        } catch (Exception e) {
            logger.error("Failed to fire collection event: " + e.getMessage());
        }
    }

    /**
     * Fire a collection completion event.
     *
     * @param collection The collection
     * @param playerUuid The player who completed it
     */
    public void fireCollectionCompleted(LoreCollection collection, UUID playerUuid) {
        fireCollectionEvent(collection, playerUuid, CollectionEventType.COMPLETED, 0.99, 1.0);
    }

    /**
     * Fire a reward granted event.
     *
     * @param collection The collection
     * @param playerUuid The player receiving rewards
     */
    public void fireRewardGranted(LoreCollection collection, UUID playerUuid) {
        fireCollectionEvent(collection, playerUuid, CollectionEventType.REWARD_GRANTED, 1.0, 1.0);
    }

    /**
     * Fire a progress update event.
     *
     * @param collection The collection
     * @param playerUuid The player
     * @param previousProgress Previous progress
     * @param currentProgress Current progress
     */
    public void fireProgressUpdate(LoreCollection collection, UUID playerUuid, double previousProgress, double currentProgress) {
        fireCollectionEvent(collection, playerUuid, CollectionEventType.PROGRESS_UPDATE, previousProgress, currentProgress);
    }

    private CollectionRewardRepository getRewardRepository() {
        if (plugin.getDatabaseManager() == null) return null;
        return plugin.getDatabaseManager().getCollectionRewardRepository();
    }

    /**
     * Validate a reward's data format before execution.
     *
     * @param reward The reward to validate
     * @return true if reward data is valid for its type, false otherwise
     */
    private boolean validateReward(CollectionReward reward) {
        var handler = rewardHandlers.getHandler(reward.getRewardType());
        if (handler == null) {
            logger.warning("No handler exists for reward type: " + reward.getRewardType());
            return false;
        }
        return handler.validateRewardData(reward.getRewardData());
    }

    /**
     * Types of collection changes for event system
     */
    public enum ChangeType {
        CREATED, UPDATED, DELETED, COMPLETED
    }

    /**
     * Get all collections, optionally filtered by theme (sync internal method).
     * 
     * @param themeId The theme ID to filter by, or null for all
     * @return Map of collection IDs to LoreCollection
     */
    public Map<String, LoreCollection> getCollectionsByThemeSync(String themeId) {
        if (themeId == null) {
            return getAllCollectionsSync();
        }
        Map<String, LoreCollection> filtered = new HashMap<>();
        for (Map.Entry<String, LoreCollection> entry : collections.entrySet()) {
            if (themeId.equalsIgnoreCase(entry.getValue().getThemeId())) {
                filtered.put(entry.getKey(), entry.getValue());
            }
        }
        return filtered;
    }
    
    /**
     * Get all collections, optionally filtered by theme (async interface method).
     * Implements ICollectionService.getCollectionsByTheme().
     */
    @Override
    public CompletableFuture<Map<String, LoreCollection>> getCollectionsByTheme(String themeId) {
        return CompletableFuture.supplyAsync(() -> getCollectionsByThemeSync(themeId));
    }
    
    /**
     * Check if the service is in fallback mode due to errors.
     * Implements ICollectionService.isInFallbackMode().
     */
    @Override
    public boolean isInFallbackMode() {
        return fallbackMode;
    }

    /**
     * Reload all collections from the database.
     * This will replace the in-memory map with the latest from storage.
     */
    public void reloadCollectionsFromDatabase() {
        if (plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected()) {
            logger.warning("Database not available - cannot reload collections");
            return;
        }
        ItemRepository repository = new ItemRepository(plugin, plugin.getDatabaseManager().getDatabaseConnection());
        List<LoreCollection> loadedCollections = repository.loadAllCollections().join();
        collections.clear();
        for (LoreCollection collection : loadedCollections) {
            collections.put(collection.getId(), collection);
        }
        logger.debug("Reloaded " + loadedCollections.size() + " collections from database");
    }

    /**
     * Track individual item discovery for a player (sync internal method).
     *
     * @param playerId The player UUID
     * @param collectionId The collection ID
     * @param itemId The item ID being discovered
     * @return True if successfully recorded
     */
    public boolean trackItemDiscoverySync(UUID playerId, String collectionId, int itemId) {
        if (playerId == null || collectionId == null || itemId <= 0) {
            logger.warning("Invalid parameters for item discovery tracking");
            return false;
        }

        if (plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected()) {
            logger.warning("Database not available - cannot track item discovery");
            return false;
        }

        // Get collection database ID
        int collectionDbId = getCollectionDatabaseId(collectionId);
        if (collectionDbId <= 0) {
            logger.warning("Collection not found in database: " + collectionId);
            return false;
        }

        ItemRepository repository = new ItemRepository(plugin, plugin.getDatabaseManager().getDatabaseConnection());
        boolean tracked = repository.trackItemDiscovery(playerId.toString(), collectionDbId, itemId).join();

        if (tracked) {
            logger.debug("Tracked item discovery for player " + playerId + " in collection " + collectionId);
        }

        return tracked;
    }

    /**
     * Track individual item discovery for a player (async interface method).
     * Implements ICollectionService.trackItemDiscovery().
     */
    @Override
    public CompletableFuture<Boolean> trackItemDiscovery(UUID playerId, String collectionId, int itemId) {
        return CompletableFuture.supplyAsync(() -> trackItemDiscoverySync(playerId, collectionId, itemId));
    }

    /**
     * Get all items discovered by a player in a collection (sync internal method).
     *
     * @param playerId The player UUID
     * @param collectionId The collection ID
     * @return List of discovered items as ItemStack
     */
    public List<ItemStack> getPlayerCollectionItemsSync(UUID playerId, String collectionId) {
        if (playerId == null || collectionId == null) {
            return new ArrayList<>();
        }

        if (plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected()) {
            logger.warning("Database not available - cannot retrieve collection items");
            return new ArrayList<>();
        }

        // Get collection database ID
        int collectionDbId = getCollectionDatabaseId(collectionId);
        if (collectionDbId <= 0) {
            logger.warning("Collection not found in database: " + collectionId);
            return new ArrayList<>();
        }

        ItemRepository repository = new ItemRepository(plugin, plugin.getDatabaseManager().getDatabaseConnection());
        List<ItemProperties> items = repository.getCollectedItems(playerId.toString(), collectionDbId).join();

        List<ItemStack> result = new ArrayList<>();
        for (ItemProperties props : items) {
            ItemStack stack = new ItemStack(Material.PAPER);
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                meta.setDisplayName(props.getDisplayName());
                stack.setItemMeta(meta);
            }
            result.add(stack);
        }

        return result;
    }

    /**
     * Get all items discovered by a player in a collection (async interface method).
     * Implements ICollectionService.getPlayerCollectionItems().
     */
    @Override
    public CompletableFuture<List<ItemStack>> getPlayerCollectionItems(UUID playerId, String collectionId) {
        return CompletableFuture.supplyAsync(() -> getPlayerCollectionItemsSync(playerId, collectionId));
    }

    /**
     * Get count of items collected by a player in a collection (sync internal method).
     *
     * @param playerId The player UUID
     * @param collectionId The collection ID
     * @return Count of discovered items
     */
    public int getCollectedItemCountSync(UUID playerId, String collectionId) {
        if (playerId == null || collectionId == null) {
            return 0;
        }

        if (plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected()) {
            logger.warning("Database not available - cannot retrieve item count");
            return 0;
        }

        // Get collection database ID
        int collectionDbId = getCollectionDatabaseId(collectionId);
        if (collectionDbId <= 0) {
            logger.warning("Collection not found in database: " + collectionId);
            return 0;
        }

        ItemRepository repository = new ItemRepository(plugin, plugin.getDatabaseManager().getDatabaseConnection());
        return repository.getCollectedItemCount(playerId.toString(), collectionDbId).join();
    }

    /**
     * Get count of items collected by a player in a collection (async interface method).
     * Implements ICollectionService.getCollectedItemCount().
     */
    @Override
    public CompletableFuture<Integer> getCollectedItemCount(UUID playerId, String collectionId) {
        return CompletableFuture.supplyAsync(() -> getCollectedItemCountSync(playerId, collectionId));
    }

    /**
     * Get items NOT yet discovered by a player in a collection (sync internal method).
     *
     * @param playerId The player UUID
     * @param collectionId The collection ID
     * @return List of missing items as ItemStack
     */
    public List<ItemStack> getMissingItemsSync(UUID playerId, String collectionId) {
        if (playerId == null || collectionId == null) {
            return new ArrayList<>();
        }

        if (plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected()) {
            logger.warning("Database not available - cannot retrieve missing items");
            return new ArrayList<>();
        }

        // Get collection database ID
        int collectionDbId = getCollectionDatabaseId(collectionId);
        if (collectionDbId <= 0) {
            logger.warning("Collection not found in database: " + collectionId);
            return new ArrayList<>();
        }

        ItemRepository repository = new ItemRepository(plugin, plugin.getDatabaseManager().getDatabaseConnection());
        List<ItemProperties> items = repository.getMissingItems(playerId.toString(), collectionDbId).join();

        List<ItemStack> result = new ArrayList<>();
        for (ItemProperties props : items) {
            ItemStack stack = new ItemStack(Material.PAPER);
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                meta.setDisplayName(props.getDisplayName());
                stack.setItemMeta(meta);
            }
            result.add(stack);
        }

        return result;
    }

    /**
     * Get items NOT yet discovered by a player in a collection (async interface method).
     * Implements ICollectionService.getMissingItems().
     */
    @Override
    public CompletableFuture<List<ItemStack>> getMissingItems(UUID playerId, String collectionId) {
        return CompletableFuture.supplyAsync(() -> getMissingItemsSync(playerId, collectionId));
    }

    /**
     * Calculate progress based on individual items collected vs total (sync internal method).
     *
     * @param playerId The player UUID
     * @param collectionId The collection ID
     * @return Progress value between 0.0 and 1.0
     */
    public double calculateItemBasedProgressSync(UUID playerId, String collectionId) {
        if (playerId == null || collectionId == null) {
            return 0.0;
        }

        if (plugin.getDatabaseManager() == null || !plugin.getDatabaseManager().isConnected()) {
            logger.warning("Database not available - cannot calculate item-based progress");
            return 0.0;
        }

        // Get collection database ID
        int collectionDbId = getCollectionDatabaseId(collectionId);
        if (collectionDbId <= 0) {
            logger.warning("Collection not found in database: " + collectionId);
            return 0.0;
        }

        ItemRepository repository = new ItemRepository(plugin, plugin.getDatabaseManager().getDatabaseConnection());
        return repository.calculateItemBasedProgress(playerId.toString(), collectionDbId).join();
    }

    /**
     * Calculate progress based on individual items collected vs total (async interface method).
     * Implements ICollectionService.calculateItemBasedProgress().
     */
    @Override
    public CompletableFuture<Double> calculateItemBasedProgress(UUID playerId, String collectionId) {
        return CompletableFuture.supplyAsync(() -> calculateItemBasedProgressSync(playerId, collectionId));
    }

    public boolean addEntryToCollectionSync(String collectionId, UUID entryId) {
        if (collectionId == null || entryId == null) return false;
        if (!plugin.getDatabaseManager().isConnected()) return false;

        int collectionDbId = getCollectionDatabaseId(collectionId);
        if (collectionDbId <= 0) {
            logger.warning("Collection not found in database: " + collectionId);
            return false;
        }
        if (isEntryInCollectionSync(collectionId, entryId)) {
            logger.debug("Entry already in collection: " + collectionId + " / " + entryId);
            return true;
        }

        DatabaseConnection dbConn = plugin.getDatabaseManager().getDatabaseConnection();
        // item_id: use 0, -1, -2, ... to avoid PK collision with real lore_item rows (positive IDs).
        //
        // Derive the next id from MIN(item_id) - 1, NOT from -COUNT(*). COUNT is only collision-free
        // while nothing is ever deleted: remove one of five entries and the count drops to 4, so the
        // next insert reuses item_id -4, which the fifth entry still holds. That threw
        // "Duplicate entry '1--4' for key 'PRIMARY'" the first time an entry was removed and re-added
        // from the console (#1935). MIN - 1 is monotonic and stays correct across deletions.
        String nextIdSql = "SELECT MIN(item_id) FROM " + dbConn.table(DatabaseConnection.TABLE_COLLECTION_ITEM) +
                           " WHERE collection_id = ? AND entry_id IS NOT NULL";
        String insertSql = "INSERT INTO " + dbConn.table(DatabaseConnection.TABLE_COLLECTION_ITEM) +
                           " (collection_id, item_id, entry_id) VALUES (?, ?, ?)";
        try (Connection conn = dbConn.getConnection()) {
            int nextItemId = 0;
            try (PreparedStatement cs = conn.prepareStatement(nextIdSql)) {
                cs.setInt(1, collectionDbId);
                try (ResultSet rs = cs.executeQuery()) {
                    if (rs.next()) {
                        int min = rs.getInt(1);
                        // rs.wasNull() means no entry rows yet -> start the sequence at 0
                        if (!rs.wasNull()) nextItemId = min - 1;
                    }
                }
            }
            // Via DatabaseHelper so a fallback-era add is journalled and replayed on recovery (#1833).
            final int itemId = nextItemId; // 0, -1, -2, ...
            dbHelper.executeUpdateOn(conn, insertSql, stmt -> {
                        stmt.setInt(1, collectionDbId);
                        stmt.setInt(2, itemId);
                        stmt.setString(3, entryId.toString());
                    });
            logger.debug("Added entry " + entryId + " to collection " + collectionId);
            LoreCollection cached = collections.get(collectionId);
            if (cached != null) cached.addRequiredEntry(entryId);
            return true;
        } catch (SQLException e) {
            logger.error("Failed to add entry to collection: " + e.getMessage());
            return false;
        }
    }

    /**
     * Remove a required lore entry from a collection, in the database and in the cache.
     *
     * Counterpart to {@link #addEntryToCollectionSync(String, UUID)}. Needs no player context —
     * the entry is identified by UUID, so this is usable from the console (#1935).
     *
     * @param collectionId The string collection id
     * @param entryId      The lore entry UUID to remove
     * @return true if a row was deleted; false if absent, unknown collection, or DB error
     */
    public boolean removeEntryFromCollectionSync(String collectionId, UUID entryId) {
        if (collectionId == null || entryId == null) return false;
        if (!plugin.getDatabaseManager().isConnected()) return false;

        int collectionDbId = getCollectionDatabaseId(collectionId);
        if (collectionDbId <= 0) {
            logger.warning("Collection not found in database: " + collectionId);
            return false;
        }

        DatabaseConnection dbConn = plugin.getDatabaseManager().getDatabaseConnection();
        String deleteSql = "DELETE FROM " + dbConn.table(DatabaseConnection.TABLE_COLLECTION_ITEM) +
                           " WHERE collection_id = ? AND entry_id = ?";
        try (Connection conn = dbConn.getConnection()) {
            // Via DatabaseHelper so a fallback-era removal is journalled and replayed (#1833).
            int deleted = dbHelper.executeUpdateOn(conn, deleteSql, stmt -> {
                        stmt.setInt(1, collectionDbId);
                        stmt.setString(2, entryId.toString());
                    });
            if (deleted == 0) {
                logger.debug("Entry not in collection: " + collectionId + " / " + entryId);
                return false;
            }
            LoreCollection cached = collections.get(collectionId);
            if (cached != null) cached.removeRequiredEntry(entryId);
            logger.debug("Removed entry " + entryId + " from collection " + collectionId);
            return true;
        } catch (SQLException e) {
            logger.error("Failed to remove entry from collection: " + e.getMessage());
            return false;
        }
    }

    /**
     * Delete a collection and everything that hangs off it, then drop it from the cache.
     *
     * Children are removed explicitly rather than left to ON DELETE CASCADE. Two reasons: the
     * cascades only exist on the two tables keyed by the numeric collection.id, and they only fire
     * at all under InnoDB / with SQLite's foreign_keys pragma enabled — neither of which is worth
     * betting orphaned rows on.
     *
     * Mind which key each table uses. collection_item and player_collection_items reference the
     * numeric collection.id; collection_reward and player_collection_progress store the STRING
     * collection_id. Using the wrong one silently deletes nothing.
     *
     * @param collectionId The string collection id
     * @return true if the collection row was deleted; false if unknown or on DB error
     */
    public boolean deleteCollectionSync(String collectionId) {
        if (collectionId == null) return false;
        if (!plugin.getDatabaseManager().isConnected()) return false;

        int collectionDbId = getCollectionDatabaseId(collectionId);
        if (collectionDbId <= 0) {
            logger.warning("Collection not found in database: " + collectionId);
            return false;
        }

        DatabaseConnection dbConn = plugin.getDatabaseManager().getDatabaseConnection();
        String delClaims = "DELETE FROM " + dbConn.table(DatabaseConnection.TABLE_PLAYER_REWARD_CLAIM) +
                           " WHERE reward_id IN (SELECT id FROM " + dbConn.table(DatabaseConnection.TABLE_COLLECTION_REWARD) +
                           " WHERE collection_id = ?)";
        String delRewards = "DELETE FROM " + dbConn.table(DatabaseConnection.TABLE_COLLECTION_REWARD) +
                            " WHERE collection_id = ?";
        String delProgress = "DELETE FROM " + dbConn.table(DatabaseConnection.TABLE_PLAYER_COLLECTION_PROGRESS) +
                             " WHERE collection_id = ?";
        String delState = "DELETE FROM " + dbConn.table(DatabaseConnection.TABLE_PLAYER_COLLECTION_STATE) +
                          " WHERE collection_id = ?";
        String delPlayerItems = "DELETE FROM " + dbConn.table(DatabaseConnection.TABLE_PLAYER_COLLECTION_ITEMS) +
                                " WHERE collection_id = ?";
        String delItems = "DELETE FROM " + dbConn.table(DatabaseConnection.TABLE_COLLECTION_ITEM) +
                          " WHERE collection_id = ?";
        String delCollection = "DELETE FROM " + dbConn.table(DatabaseConnection.TABLE_COLLECTION) +
                               " WHERE collection_id = ?";

        Connection conn = null;
        try {
            conn = dbConn.getConnection();
            conn.setAutoCommit(false);
            try {
                execUpdate(conn, delClaims, collectionId);          // string id (via subquery)
                execUpdate(conn, delRewards, collectionId);         // string id
                execUpdate(conn, delProgress, collectionId);        // string id
                execUpdate(conn, delState, collectionId);           // string id (#2870)
                execUpdate(conn, delPlayerItems, collectionDbId);   // numeric id
                execUpdate(conn, delItems, collectionDbId);         // numeric id

                int deleted = dbHelper.executeUpdateOn(conn, delCollection, stmt -> stmt.setString(1, collectionId));
                if (deleted == 0) {
                    conn.rollback();
                    logger.warning("Collection row vanished mid-delete: " + collectionId);
                    return false;
                }
                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }

            collections.remove(collectionId);
            logger.info("Deleted collection " + collectionId + " and its dependent rows");
            return true;
        } catch (SQLException e) {
            logger.error("Failed to delete collection " + collectionId + ": " + e.getMessage());
            return false;
        } finally {
            if (conn != null) {
                try { conn.close(); } catch (SQLException ignored) { }
            }
        }
    }

    /**
     * Run a single-parameter update through DatabaseHelper rather than the raw connection.
     *
     * That routing is the point: DatabaseHelper.executeUpdateOn is where a write made while the
     * plugin is on the SQLite fallback gets journalled into the FallbackWriteLog and replayed to
     * the primary on recovery (#1833). A raw conn.prepareStatement bypasses the journal, so an
     * outage-era collection edit would land on SQLite and then silently vanish when MySQL came
     * back — or, for a delete, the collection would reappear. Remote disconnects are expected here,
     * so every collection write has to survive one.
     *
     * It also does not close the connection, which the transactional delete depends on.
     */
    private void execUpdate(Connection conn, String sql, String param) throws SQLException {
        dbHelper.executeUpdateOn(conn, sql, stmt -> stmt.setString(1, param));
    }

    private void execUpdate(Connection conn, String sql, int param) throws SQLException {
        dbHelper.executeUpdateOn(conn, sql, stmt -> stmt.setInt(1, param));
    }

    /**
     * Scan all items in a player's inventory for the rvnklore:lore_entry_id PDC key.
     *
     * @param player The online player to scan
     * @return Set of entry UUIDs found across all inventory slots
     */
    public Set<UUID> scanInventoryForEntryIds(Player player) {
        Set<UUID> found = new HashSet<>();
        NamespacedKey key = new NamespacedKey(plugin, "lore_entry_id");
        for (ItemStack item : player.getInventory().getContents()) {
            if (item == null || !item.hasItemMeta()) continue;
            String raw = item.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING);
            if (raw == null) continue;
            try {
                found.add(UUID.fromString(raw));
            } catch (IllegalArgumentException ignored) {}
        }
        return found;
    }

    public boolean isEntryInCollectionSync(String collectionId, UUID entryId) {
        if (collectionId == null || entryId == null) return false;
        if (!plugin.getDatabaseManager().isConnected()) return false;

        int collectionDbId = getCollectionDatabaseId(collectionId);
        if (collectionDbId <= 0) return false;

        DatabaseConnection dbConn = plugin.getDatabaseManager().getDatabaseConnection();
        String sql = "SELECT 1 FROM " + dbConn.table(DatabaseConnection.TABLE_COLLECTION_ITEM) +
                     " WHERE collection_id = ? AND entry_id = ? LIMIT 1";
        try (Connection conn = dbConn.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, collectionDbId);
            stmt.setString(2, entryId.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            logger.error("Failed to check entry in collection: " + e.getMessage());
            return false;
        }
    }

    public int getCollectedEntryCountSync(UUID playerUuid, String collectionId) {
        if (playerUuid == null || collectionId == null) return 0;
        if (!plugin.getDatabaseManager().isConnected()) return 0;

        int collectionDbId = getCollectionDatabaseId(collectionId);
        if (collectionDbId <= 0) return 0;

        DatabaseConnection dbConn = plugin.getDatabaseManager().getDatabaseConnection();
        String sql = "SELECT COUNT(*) FROM " + dbConn.table(DatabaseConnection.TABLE_PLAYER_COLLECTION_ITEMS) +
                     " WHERE player_uuid = ? AND collection_id = ? AND entry_uuid IS NOT NULL";
        try (Connection conn = dbConn.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, playerUuid.toString());
            stmt.setInt(2, collectionDbId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            logger.error("Failed to count collected entries: " + e.getMessage());
            return 0;
        }
    }

    /**
     * Record one collected entry. Blocking; prefer {@code getProgressTracker().recordInto(...)},
     * which also updates progress and completion (#2870). Kept for callers of the old API.
     */
    @Deprecated
    public boolean recordEntryCollectedSync(UUID playerUuid, String collectionId, UUID entryId) {
        if (playerUuid == null || collectionId == null || entryId == null) return false;
        if (!plugin.getDatabaseManager().isConnected()) return false;
        try {
            int collectionDbId = progressStore.collectionDbId(collectionId);
            return collectionDbId > 0 && progressStore.recordEntry(playerUuid, collectionDbId, entryId);
        } catch (SQLException e) {
            logger.error("Failed to record entry collected: " + e.getMessage());
            return false;
        }
    }
}




