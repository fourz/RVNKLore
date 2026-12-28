package org.fourz.RVNKLore;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fourz.RVNKLore.handler.HandlerFactory;
import org.fourz.rvnkcore.RVNKCore;
import org.fourz.rvnkcore.api.model.NotificationTypeDefinition;
import org.fourz.rvnkcore.api.service.PlayerPreferencesService;
import org.fourz.RVNKLore.lore.LoreManager;
import org.fourz.RVNKLore.config.ConfigManager;
import org.fourz.RVNKLore.data.DatabaseManager;
import org.fourz.rvnkcore.util.log.LogManager;
import org.fourz.RVNKLore.command.CommandManager;
import org.fourz.RVNKLore.service.ILoreService;
import org.fourz.RVNKLore.service.IItemService;
import org.fourz.RVNKLore.service.ICollectionService;
import org.fourz.RVNKLore.service.ISubmissionService;
import org.fourz.RVNKLore.service.IPlayerLoreService;
import org.fourz.RVNKLore.service.ILoreBookService;
import org.fourz.RVNKLore.service.ILoreItemResolver;
import org.fourz.RVNKLore.lore.item.book.LoreBookManager;
import org.fourz.RVNKLore.lore.map.LoreMapManager;
import org.fourz.rvnkcore.util.PlayerLookup;
import org.fourz.RVNKLore.util.UtilityManager;
import org.fourz.RVNKLore.lore.item.ItemManager;
import org.fourz.RVNKLore.lore.item.collection.CollectionManager;
import org.fourz.RVNKLore.lore.submission.SubmissionManager;
import org.fourz.RVNKLore.lore.player.PlayerManager;
import org.fourz.RVNKLore.api.LoreApiEndpointImpl;
import org.fourz.RVNKLore.discovery.DiscoveryManager;
import org.fourz.RVNKLore.achievement.AchievementManager;
import org.fourz.RVNKLore.gui.GuiListener;
import org.fourz.RVNKLore.integration.placeholder.RVNKLorePlaceholderExpansion;
import org.fourz.RVNKLore.integration.dynmap.DynmapIntegration;
import org.fourz.RVNKLore.integration.vote.VoteRewardListener;
import org.fourz.RVNKLore.integration.griefprevention.GriefPreventionIntegration;
import org.fourz.RVNKLore.integration.rvnkworlds.WorldLifecycleListener;
import org.fourz.RVNKLore.integration.discord.DiscordWebhookManager;
import org.fourz.RVNKLore.integration.discord.CollectionWebhookListener;

public class RVNKLore extends JavaPlugin {
    private LoreManager loreManager;
    private LogManager logger;
    private ConfigManager configManager;
    private CommandManager commandManager;
    private DatabaseManager databaseManager;
    private HandlerFactory handlerFactory;
    private UtilityManager utilityManager;
    private ItemManager itemManager;
    private org.fourz.RVNKLore.lore.item.RngItemServiceImpl rngItemService;
    private PlayerManager playerManager;
    private PlayerLookup playerLookup;
    private SubmissionManager submissionManager;
    // REST API — ILoreApiService registered with RVNKCore ServiceRegistry (replaces LoreApiInitializer)
    private DiscoveryManager discoveryManager;
    private AchievementManager achievementManager;
    private org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressListener collectionProgressListener;
    private LoreBookManager loreBookManager;
    private LoreMapManager loreMapManager;
    private int healthCheckTaskId = -1;
    private final AtomicBoolean isReconnecting = new AtomicBoolean(false);
    private final AtomicBoolean isProbing = new AtomicBoolean(false);
    private Thread shutdownHook;
    private boolean shuttingDown = false;
    private final Object shutdownLock = new Object();

    // RVNKCore integration
    private boolean rvnkCoreAvailable = false;
    private Object rvnkCoreInstance = null;

    // PlaceholderAPI integration
    private RVNKLorePlaceholderExpansion placeholderExpansion = null;

    // Dynmap integration
    private DynmapIntegration dynmapIntegration = null;

    // Vote rewards on RVNKCore's IVoteService (#2601)
    private VoteRewardListener voteRewardListener = null;

    // GriefPrevention integration
    private GriefPreventionIntegration gpIntegration = null;
    private org.fourz.RVNKLore.settlement.SettlementModule settlementModule = null;
    // Ravenkraft Wrapped (#2871)
    private org.fourz.RVNKLore.wrapped.WrappedModule wrappedModule = null;

    // RVNKWorlds integration
    private WorldLifecycleListener worldLifecycleListener = null;

    // Discord webhook integration
    private DiscordWebhookManager discordWebhookManager = null;
    private CollectionWebhookListener collectionWebhookListener = null;

    @Override
    public void onEnable() {
        // Initialize logger first
        logger = LogManager.getInstance(this, "RVNKLore");

        // Initialize ConfigManager first to get the log level
        configManager = new ConfigManager(this);

        // Initialize debug in ConfigManager
        configManager.initDebugLogging();

        registerShutdownHook();

        // #1826: off mode — loaded but INERT. Register no managers/services/REST/listeners/commands.
        // registerShutdownHook already ran, so onDisable's removeShutdownHook + null-guarded
        // cleanupManagers stay safe with nothing initialized. Flip general.mode + restart to enable.
        if (configManager.getMode().isInert()) {
            logger.warning("RVNKLore mode=off - plugin is INERT (no features registered). "
                    + "Set general.mode to 'full' or 'quiet' and restart to enable.");
            return;
        }

        logger.info("Initializing RVNKLore...");

        try {
            initializeCoreManagers();
            registerWithRVNKCore();
            registerNotificationTypes();
            initializeRestApi();
            registerIntegrations();
            startBackgroundTasks();

            logger.info("RVNKLore has been enabled! (mode: " + configManager.getMode().name().toLowerCase() + ")");
            if (configManager.getMode().suppressesNotifications()) {
                logger.info("mode=quiet - player-facing lore notifications are suppressed (data still recorded).");
            }
        } catch (Exception e) {
            logger.error("Failed to initialize plugin", e);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    /**
     * Initializes database, core managers, and the command system.
     * Called once during onEnable before RVNKCore registration.
     */
    private void initializeCoreManagers() throws Exception {
        // First try to initialize the database
        databaseManager = new DatabaseManager(this);

        // Check database connection - allow fallback mode to continue
        if (!databaseManager.isConnected()) {
            // Check if fallback is disabled - only then is this fatal
            if (!databaseManager.isFallbackEnabled()) {
                throw new Exception("Database connection failed and fallback is disabled. Plugin cannot function without storage.");
            }
            throw new Exception("Database connection failed and fallback also failed. Plugin cannot function without storage.");
        }

        // Log if running in fallback mode
        if (databaseManager.isInFallbackMode()) {
            logger.warning("=== PLUGIN RUNNING IN FALLBACK MODE ===");
            logger.warning("MySQL unavailable - using SQLite fallback storage");
            logger.warning("Some features may have limited functionality");
        }

        // Create handler factory but don't initialize it yet
        handlerFactory = new HandlerFactory(this);

        // Initialize utility manager for diagnostics
        utilityManager = UtilityManager.getInstance(this);
        // First initialize the handler factory completely before LoreManager needs it
        handlerFactory.initialize();
        // Now initialize LoreManager after HandlerFactory is fully initialized
        loreManager = LoreManager.getInstance(this);
        loreManager.initializeLore();

        // Initialize LoreBookManager as plugin-level singleton
        loreBookManager = new LoreBookManager(this);

        // Initialize LoreMapManager for cross-server map storage
        loreMapManager = new LoreMapManager(this);

        // Initialize PlayerLookup for RVNKCore name resolution
        this.playerLookup = new PlayerLookup(this);

        // Initialize PlayerManager for player-related lore operations
        this.playerManager = new PlayerManager(this);
        this.playerManager.setPlayerLookup(playerLookup);
        this.playerManager.initialize();

        // Initialize ItemManager through LoreManager
        this.itemManager = loreManager.getItemManager();

        // Initialize RNG item service (requires itemManager + active DB connection)
        this.rngItemService = new org.fourz.RVNKLore.lore.item.RngItemServiceImpl(
            this, databaseManager.getDatabaseConnection(), itemManager);

        // Initialize SubmissionManager for lore submission workflow
        this.submissionManager = new SubmissionManager(this);

        // Initialize DiscoveryManager for lore discovery events
        if (configManager.isDiscoveryEnabled()) {
            this.discoveryManager = new DiscoveryManager(this);
            this.discoveryManager.initialize();
        } else {
            logger.info("Feature disabled: discovery");
        }

        // Initialize AchievementManager for collection achievements
        if (configManager.isAchievementsEnabled()) {
            this.achievementManager = new AchievementManager(this);
            this.achievementManager.initialize();
        } else {
            logger.info("Feature disabled: achievements");
        }

        // Register GUI listener for browse menus
        getServer().getPluginManager().registerEvents(new GuiListener(), this);

        // Collection completion in-game notification (preference-gated via collection_completion type)
        getServer().getPluginManager().registerEvents(
                new org.fourz.RVNKLore.lore.item.collection.CollectionNotificationListener(this), this);

        // Collection progress (#2870): lore items given, picked up, or found in the inventory count
        // toward the collections that require them. Custom/title achievements from rewards are
        // registered so their badges survive a restart.
        org.fourz.RVNKLore.lore.item.collection.CollectionManager collections =
                itemManager != null ? itemManager.getCollectionManager() : null;
        if (collections != null) {
            collectionProgressListener = new org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressListener(
                    this, collections.getProgressTracker());
            getServer().getPluginManager().registerEvents(collectionProgressListener, this);
            org.fourz.RVNKLore.util.InventoryGive.setObserver(collectionProgressListener::onGiven);
            collections.registerRewardAchievements(achievementManager);
        }

        // Remove direct CosmeticManager initialization (now handled by ItemManager)
        // cosmeticManager = new CosmeticManager(this);
        // cosmeticManager.initialize();

        // Finally initialize command system
        commandManager = new CommandManager(this);
    }

    /**
     * Registers all optional third-party integrations.
     * Each integration is soft-optional; failures are logged but not fatal.
     */
    private void registerIntegrations() {
        // Register PlaceholderAPI expansion if available
        registerPlaceholderAPI();

        // Register Dynmap integration if available
        registerDynmap();

        // Vote rewards: listens for RVNKCore's RvnkVoteEvent (#2601)
        registerVoteRewards();
        registerWings();

        // Register GriefPrevention integration if available
        registerGriefPrevention();
        registerSettlements();

        // Ravenkraft Wrapped: end-of-year stats book (#2871); off unless wrapped.enabled
        registerWrapped();

        // Register RVNKWorlds integration if available
        registerRVNKWorlds();

        // Register Discord webhook integration if configured
        registerDiscordWebhooks();
    }

    /**
     * Starts periodic background tasks (health check, reconnect watchdog).
     */
    private void startBackgroundTasks() {
        startHealthCheck();
    }

    private void registerShutdownHook() {
        shutdownHook = new Thread(() -> {            synchronized(shutdownLock) {
                if (!shuttingDown) {
                    shuttingDown = true;
                    logger.info("Server shutdown detected - cleaning up resources");
                    cleanupManagers();
                }
            }
        });
        Runtime.getRuntime().addShutdownHook(shutdownHook);
    }

    /**
     * Periodic database health check (#1856).
     *
     * <p>Runs <b>asynchronously</b>. {@link org.fourz.RVNKLore.data.DatabaseManager#isConnected()}
     * borrows from a cross-host HikariCP pool; on the server thread, a degraded pool parks the borrow
     * in {@code ConcurrentBag.borrow} and stalls the server into the Paper watchdog.</p>
     *
     * <p>The <i>reconnect</i> was already dispatched async (#858) — this closes the other half. The
     * body touches no Bukkit API: it reads the database manager and logs, both safe off-thread. The
     * reconnect keeps its own async dispatch so the guarded {@code isReconnecting} handoff is
     * unchanged.</p>
     *
     * <p>A health check is diagnostic by nature; nothing about it needs to be synchronous with a
     * tick. That is the whole argument for this change.</p>
     *
     * <p><b>Probes cannot stack.</b> Bukkit re-queues an async repeating task on its tick period
     * whether or not the previous run has returned, so a probe slower than the period would overlap
     * itself, and every overlapping run holds a pool slot in {@code ConcurrentBag.borrow} —
     * starving the pool is precisely the condition being probed for. Today the borrow is bounded by
     * {@code connectionTimeout} (30s) and the period is 60s, so they do not overlap, but that is an
     * arithmetic accident of two independently-editable config values rather than a guarantee.
     * {@link #isProbing} makes it structural: a probe still running when the timer fires is skipped,
     * not queued behind.</p>
     */
    private void startHealthCheck() {
        healthCheckTaskId = getServer().getScheduler().runTaskTimerAsynchronously(this, () -> {
            if (databaseManager == null) {
                return;
            }

            // A probe already in flight means the pool is slow or wedged — exactly when piling on a
            // second borrow does the most harm. Skip this tick; the next one is 60s away.
            if (!isProbing.compareAndSet(false, true)) {
                logger.warning("Database health probe still running from a previous tick, skipping "
                        + "this one (the connection pool is slow or exhausted)");
                return;
            }

            try {
                boolean needsReconnect = !databaseManager.isConnected();
                boolean needsPrimaryRecovery = !needsReconnect
                        && databaseManager.isInFallbackMode()
                        && databaseManager.getFallbackTracker() != null
                        && !databaseManager.getFallbackTracker().isInFallbackMode();

                if (needsReconnect || needsPrimaryRecovery) {
                    if (needsReconnect) {
                        logger.warning("Database connection lost, attempting reconnect");
                    } else {
                        logger.info("Recovery period elapsed, attempting primary database reconnection");
                    }
                    if (isReconnecting.compareAndSet(false, true)) {
                        getServer().getScheduler().runTaskAsynchronously(this, () -> {
                            try {
                                databaseManager.reconnect();
                            } finally {
                                isReconnecting.set(false);
                            }
                        });
                    } else {
                        logger.warning("Reconnect already in progress, skipping");
                    }
                }
            } finally {
                isProbing.set(false);
            }
        }, 1200L, 1200L).getTaskId(); // Check every minute (20 ticks/sec * 60 sec)
    }

    @Override
    public void onDisable() {
        synchronized(shutdownLock) {
            if (shuttingDown) {
                return; // Already shutting down from shutdown hook
            }
            shuttingDown = true;
        }
          if (logger == null) {
            getLogger().warning("Logger was null during shutdown");
            return;
        }

        logger.info("RVNKLore is shutting down...");

        try {
            // Cancel health check task if running
            if (healthCheckTaskId != -1) {
                getServer().getScheduler().cancelTask(healthCheckTaskId);
                healthCheckTaskId = -1;
            }

            // Remove shutdown hook to prevent duplicate cleanup
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException e) {
                // JVM is already shutting down, ignore
            }

            cleanupManagers();
        } catch (Exception e) {
            logger.error("Failed to cleanup managers", e);
        } finally {
            logger.info("RVNKLore has been disabled!");
            logger = null;
        }
    }

    /**
     * Initializes the REST API layer by registering ILoreApiService with RVNKCore ServiceRegistry.
     * The LoreController in RVNKCore routes HTTP requests to this service.
     */
    private void initializeRestApi() {
        if (!configManager.isRestApiEnabled()) {
            logger.info("Feature disabled: rest-api — /api/lore/* endpoints not registered");
            return;
        }
        if (!rvnkCoreAvailable || rvnkCoreInstance == null) {
            logger.debug("Skipping REST API initialization - RVNKCore not available");
            return;
        }

        try {
            Class<?> rvnkCoreClass = rvnkCoreInstance.getClass();
            Object serviceRegistry = rvnkCoreClass.getMethod("getServiceRegistry").invoke(rvnkCoreInstance);
            if (serviceRegistry == null) return;

            Class<?> registryClass = serviceRegistry.getClass();
            java.lang.reflect.Method registerMethod = registryClass.getMethod("registerService", Class.class, Object.class);

            LoreApiEndpointImpl apiEndpoint = new LoreApiEndpointImpl(this);
            Class<?> serviceInterface = Class.forName("org.fourz.rvnkcore.api.service.ILoreApiService");
            registerMethod.invoke(serviceRegistry, serviceInterface, apiEndpoint);
            logger.info("Registered ILoreApiService with RVNKCore — REST API routing handled by LoreController");
        } catch (Exception e) {
            logger.warning("Failed to register ILoreApiService: " + e.getMessage());
        }
    }

    /**
     * Registers PlaceholderAPI expansion if PlaceholderAPI is available.
     * Uses reflection to avoid hard dependency on PlaceholderAPI.
     */
    private void registerPlaceholderAPI() {
        Plugin placeholderAPI = getServer().getPluginManager().getPlugin("PlaceholderAPI");
        if (placeholderAPI == null || !placeholderAPI.isEnabled()) {
            logger.debug("PlaceholderAPI not found - placeholder support disabled");
            return;
        }

        try {
            placeholderExpansion = new RVNKLorePlaceholderExpansion(this);
            if (placeholderExpansion.register()) {
                logger.info("PlaceholderAPI integration enabled - placeholders registered");
            } else {
                logger.warning("Failed to register PlaceholderAPI expansion");
                placeholderExpansion = null;
            }
        } catch (Exception e) {
            logger.warning("Failed to register PlaceholderAPI expansion: " + e.getMessage());
            placeholderExpansion = null;
        }
    }

    /**
     * Unregisters PlaceholderAPI expansion if it was registered.
     */
    private void unregisterPlaceholderAPI() {
        if (placeholderExpansion != null) {
            try {
                placeholderExpansion.unregister();
                logger.debug("PlaceholderAPI expansion unregistered");
            } catch (Exception e) {
                logger.warning("Failed to unregister PlaceholderAPI expansion: " + e.getMessage());
            }
            placeholderExpansion = null;
        }
    }

    /**
     * Registers Dynmap integration if Dynmap is available.
     * Also registers as event listener for late Dynmap loading.
     */
    private void registerDynmap() {
        dynmapIntegration = new DynmapIntegration(this);
        // Register listener for late Dynmap enable/disable events
        getServer().getPluginManager().registerEvents(dynmapIntegration, this);
        // Try immediate activation if Dynmap is already loaded
        if (dynmapIntegration.activate()) {
            logger.info("Dynmap integration enabled - markers active");
        } else {
            logger.debug("Dynmap not available - map marker support disabled");
        }
    }

    /**
     * Cleans up Dynmap integration.
     */
    private void unregisterDynmap() {
        if (dynmapIntegration != null) {
            dynmapIntegration.cleanup();
            dynmapIntegration = null;
        }
    }

    /**
     * Get the Dynmap integration instance.
     *
     * @return The Dynmap integration, or null if not registered
     */
    public DynmapIntegration getDynmapIntegration() {
        return dynmapIntegration;
    }

    /**
     * Checks if Dynmap integration is active and available.
     *
     * @return true if Dynmap is loaded and markers are being managed
     */
    public boolean isDynmapAvailable() {
        return dynmapIntegration != null && dynmapIntegration.isEnabled();
    }

    /**
     * Registers vote rewards on RVNKCore's RvnkVoteEvent (#2601). RVNKLore no longer references
     * VotingPlugin; with no VotingPlugin the event simply never fires.
     */
    private void registerVoteRewards() {
        voteRewardListener = new VoteRewardListener(this);
        getServer().getPluginManager().registerEvents(voteRewardListener, this);
        logger.info("Vote rewards registered (RvnkVoteEvent): heads="
                + getConfig().getBoolean("voting.headsEnabled", true)
                + ", milestones=" + voteRewardListener.getMilestones().all().size());
    }

    /**
     * Elytra wings tiers (#2730): listener + /wings. Both no-op unless {@code wings.enabled} is true,
     * read live so a config reload turns it on or off. Existing servers keep their config.yml, so the
     * key is added by hand where it is wanted (production).
     */
    private void registerWings() {
        try {
            org.fourz.RVNKLore.wings.WingsItem wingsItem = new org.fourz.RVNKLore.wings.WingsItem(this);
            java.util.function.BooleanSupplier on = () -> getConfig().getBoolean("wings.enabled", false);
            getServer().getPluginManager().registerEvents(new org.fourz.RVNKLore.wings.WingsListener(wingsItem, on), this);
            org.fourz.RVNKLore.wings.WingsCommand cmd = new org.fourz.RVNKLore.wings.WingsCommand(this, wingsItem, on,
                    LogManager.getInstance(this, org.fourz.RVNKLore.wings.WingsCommand.class));
            getCommand("wings").setExecutor(cmd);
            getCommand("wings").setTabCompleter(cmd);
            logger.info("Wings registered (/wings): enabled=" + on.getAsBoolean());
        } catch (Throwable e) {
            logger.warning("Wings failed to register: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** The vote reward listener, or null before enable. */
    public VoteRewardListener getVoteRewardListener() {
        return voteRewardListener;
    }

    /**
     * Registers GriefPrevention integration if GriefPrevention is available.
     * Also registers as event listener for late GriefPrevention loading.
     *
     * <p>{@link GriefPreventionIntegration} directly references GriefPrevention
     * types ({@code Claim}, {@code DataStore}, {@code GriefPrevention}) in its
     * field/method signatures. Bukkit's {@code registerEvents} reflectively
     * scans the listener class, which requires the JVM to load and verify it —
     * on servers without GriefPrevention installed, those types don't exist on
     * any classpath, so verification throws {@link NoClassDefFoundError}
     * (a hard {@link Error}, not caught by the {@code activate()} method's own
     * defensive checks, since those never get a chance to run). Skip
     * construction and registration entirely when the plugin isn't present, so
     * the class is never referenced and never needs to be loaded (#1444).</p>
     */
    private void registerGriefPrevention() {
        if (getServer().getPluginManager().getPlugin("GriefPrevention") == null) {
            logger.debug("GriefPrevention not installed - claim support disabled");
            return;
        }
        try {
            gpIntegration = new GriefPreventionIntegration(this);
            getServer().getPluginManager().registerEvents(gpIntegration, this);
            if (gpIntegration.activate()) {
                logger.info("GriefPrevention integration enabled - claim API active");
            } else {
                logger.debug("GriefPrevention not available - claim support disabled");
            }
        } catch (Throwable t) {
            logger.warning("GriefPrevention integration failed to load: " + t.getMessage());
            gpIntegration = null;
        }
    }

    /**
     * Settlements (#2722): needs GriefPrevention and RVNKCore 1.5.174+. Every failure, including a
     * missing class on an older RVNKCore, leaves the rest of RVNKLore running.
     */
    private void registerSettlements() {
        if (gpIntegration == null || !gpIntegration.isEnabled()) {
            logger.debug("Settlements off: GriefPrevention integration not active");
            return;
        }
        try {
            settlementModule = org.fourz.RVNKLore.settlement.SettlementModule.start(this, gpIntegration);
        } catch (Throwable t) {
            logger.warning("Settlements failed to start: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            settlementModule = null;
        }
    }

    /**
     * Ravenkraft Wrapped (#2871). Always registered (status and preview work with
     * {@code wrapped.enabled: false}); the snapshot and the book run only when enabled.
     */
    private void registerWrapped() {
        try {
            wrappedModule = org.fourz.RVNKLore.wrapped.WrappedModule.start(this);
        } catch (Throwable t) {
            logger.warning("Wrapped failed to start: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            wrappedModule = null;
        }
    }

    /** The Wrapped module, or null when it failed to start. */
    public org.fourz.RVNKLore.wrapped.WrappedModule getWrappedModule() {
        return wrappedModule;
    }

    /** The settlement module, or null when settlements are off on this server. */
    public org.fourz.RVNKLore.settlement.SettlementModule getSettlementModule() {
        return settlementModule;
    }

    /**
     * Cleans up GriefPrevention integration.
     */
    private void unregisterGriefPrevention() {
        if (settlementModule != null) {
            try {
                settlementModule.stop();
            } catch (Throwable ignored) {
                // shutting down
            }
            settlementModule = null;
        }
        if (gpIntegration != null) {
            gpIntegration.cleanup();
            gpIntegration = null;
        }
    }

    /**
     * Get the GriefPrevention integration instance.
     *
     * @return The GriefPrevention integration, or null if not registered
     */
    public GriefPreventionIntegration getGriefPreventionIntegration() {
        return gpIntegration;
    }

    /**
     * Checks if GriefPrevention integration is active and available.
     *
     * @return true if GriefPrevention is loaded and claim API is accessible
     */
    public boolean isGriefPreventionAvailable() {
        return gpIntegration != null && gpIntegration.isEnabled();
    }

    /**
     * Registers RVNKWorlds world lifecycle event integration if available.
     * Soft dependency -- uses reflection, no compile-time dependency on RVNKWorlds.
     */
    private void registerRVNKWorlds() {
        worldLifecycleListener = new WorldLifecycleListener(this);
        getServer().getPluginManager().registerEvents(worldLifecycleListener, this);
        if (worldLifecycleListener.activate()) {
            logger.info("RVNKWorlds integration enabled - world lifecycle events active");
        } else {
            logger.debug("RVNKWorlds not available - world lifecycle integration disabled");
        }
    }

    /**
     * Cleans up RVNKWorlds integration.
     */
    private void unregisterRVNKWorlds() {
        if (worldLifecycleListener != null) {
            worldLifecycleListener.cleanup();
            worldLifecycleListener = null;
        }
    }

    /**
     * Checks if RVNKWorlds integration is active and available.
     *
     * @return true if RVNKWorlds is loaded and event listeners are registered
     */
    public boolean isRVNKWorldsAvailable() {
        return worldLifecycleListener != null && worldLifecycleListener.isEnabled();
    }

    /**
     * Registers Discord webhook integration if configured.
     * Loads webhook URLs from config and registers event listener.
     */
    private void registerDiscordWebhooks() {
        try {
            boolean discordEnabled = configManager.getConfig().getBoolean("discord.enabled", false);

            if (!discordEnabled) {
                logger.debug("Discord webhook integration disabled in config");
                return;
            }

            // Load webhook URLs from config
            java.util.Map<String, String> webhookUrls = new java.util.HashMap<>();
            String collectionWebhook = configManager.getConfig().getString("discord.webhooks.collection-complete", "");
            if (collectionWebhook != null && !collectionWebhook.isEmpty()) {
                webhookUrls.put("collection-complete", collectionWebhook);
            }

            // Create webhook manager
            discordWebhookManager = new DiscordWebhookManager(this, webhookUrls, discordEnabled);

            // Register event listener
            collectionWebhookListener = new CollectionWebhookListener(this, discordWebhookManager);
            getServer().getPluginManager().registerEvents(collectionWebhookListener, this);

            logger.info("Discord webhook integration enabled - collection completion events active");
        } catch (Exception e) {
            logger.warning("Failed to register Discord webhook integration: " + e.getMessage());
            discordWebhookManager = null;
            collectionWebhookListener = null;
        }
    }

    /**
     * Cleans up Discord webhook integration.
     */
    private void unregisterDiscordWebhooks() {
        if (collectionWebhookListener != null) {
            collectionWebhookListener = null;
        }
        if (discordWebhookManager != null) {
            discordWebhookManager = null;
        }
    }

    /**
     * Get the Discord webhook manager instance.
     *
     * @return The Discord webhook manager, or null if not initialized
     */
    public DiscordWebhookManager getDiscordWebhookManager() {
        return discordWebhookManager;
    }

    private void cleanupManagers() {
        // ILoreApiService cleanup handled by unregisterFromRVNKCore()

        // Unregister PlaceholderAPI expansion
        unregisterPlaceholderAPI();

        // Cleanup Dynmap integration
        unregisterDynmap();

        voteRewardListener = null;

        if (wrappedModule != null) {
            try {
                wrappedModule.stop();
            } catch (Throwable ignored) {
                // shutting down
            }
            wrappedModule = null;
        }

        // Cleanup GriefPrevention integration
        unregisterGriefPrevention();

        // Cleanup RVNKWorlds integration
        unregisterRVNKWorlds();

        // Cleanup Discord webhook integration
        unregisterDiscordWebhooks();

        // Unregister from RVNKCore first
        unregisterFromRVNKCore();

        org.fourz.RVNKLore.util.InventoryGive.setObserver(null);
        collectionProgressListener = null;

        // Clear LogManager instances to prevent memory leaks
        LogManager.clearLoggers(this);

        if (utilityManager != null) {
            utilityManager.cleanup();
            utilityManager = null;
        }

        if (handlerFactory != null) {
            handlerFactory.unregisterAllHandlers();
            handlerFactory = null;
        }
          if (loreManager != null) {
            loreManager.cleanup();
            loreManager = null;
        }
        // Remove direct CosmeticManager shutdown (now handled by ItemManager)
        // if (cosmeticManager != null) {
        //     cosmeticManager.shutdown();
        //     cosmeticManager = null;
        // }
        if (discoveryManager != null) {
            discoveryManager.shutdown();
            discoveryManager = null;
        }

        if (achievementManager != null) {
            achievementManager.shutdown();
            achievementManager = null;
        }

        if (itemManager != null) {
            itemManager.shutdown();
            itemManager = null;
        }

        if (commandManager != null) {
            commandManager = null;
        }

        if (configManager != null) {
            configManager = null;
        }

        if (databaseManager != null) {
            databaseManager.close();
            databaseManager = null;
        }
    }

    public LoreManager getLoreManager() {
        return loreManager;
    }

    /** RNG item service (weighted pool rolls); may be null if not yet initialized. */
    public org.fourz.RVNKLore.service.IRngItemService getRngItemService() {
        return rngItemService;
    }

    public LoreBookManager getLoreBookManager() {
        return loreBookManager;
    }

    public LoreMapManager getLoreMapManager() {
        return loreMapManager;
    }

    public LogManager getLogManager() {
        return logger;
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public CommandManager getCommandManager() {
        return commandManager;
    }

    public DatabaseManager getDatabaseManager() {
        return databaseManager;
    }

    /**
     * Get the handler factory for this plugin.
     *
     * @return The handler factory
     * @throws IllegalStateException if the handler factory has not been initialized (reload bug)
     */
    public HandlerFactory getHandlerFactory() {
        if (handlerFactory == null) {
            throw new IllegalStateException("Manager not initialized: HandlerFactory");
        }
        return handlerFactory;
    }

    /**
     * Get the utility manager
     */
    public UtilityManager getUtilityManager() {
        return utilityManager;
    }

    /**
     * Get the player manager for player lore operations.
     *
     * @return The player manager
     * @throws IllegalStateException if the player manager has not been initialized (reload bug)
     */
    public PlayerManager getPlayerManager() {
        if (playerManager == null) {
            throw new IllegalStateException("Manager not initialized: PlayerManager");
        }
        return playerManager;
    }

    /**
     * Get the discovery manager for lore discovery events.
     * Returns {@code null} when the discovery feature is disabled in config;
     * callers must null-check before use.
     *
     * @return The discovery manager, or {@code null} if the feature is disabled
     * @throws IllegalStateException if discovery is enabled but the manager was not initialized
     */
    public DiscoveryManager getDiscoveryManager() {
        if (discoveryManager == null && configManager != null && configManager.isDiscoveryEnabled()) {
            throw new IllegalStateException("Manager not initialized: DiscoveryManager");
        }
        return discoveryManager;
    }

    /**
     * Get the achievement manager for collection achievements.
     * Returns {@code null} when the achievements feature is disabled in config;
     * callers must null-check before use.
     *
     * @return The achievement manager, or {@code null} if the feature is disabled
     * @throws IllegalStateException if achievements are enabled but the manager was not initialized
     */
    /** Collection progress listener (#2870); null until enable finished. */
    public org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressListener getCollectionProgressListener() {
        return collectionProgressListener;
    }

    public AchievementManager getAchievementManager() {
        if (achievementManager == null && configManager != null && configManager.isAchievementsEnabled()) {
            throw new IllegalStateException("Manager not initialized: AchievementManager");
        }
        return achievementManager;
    }

    /**
     * Get the PlaceholderAPI expansion instance.
     *
     * @return The expansion instance, or null if not registered
     */
    public RVNKLorePlaceholderExpansion getPlaceholderExpansion() {
        return placeholderExpansion;
    }

    /**
     * Checks if PlaceholderAPI integration is available.
     *
     * @return true if PlaceholderAPI is loaded and expansion is registered
     */
    public boolean isPlaceholderAPIAvailable() {
        return placeholderExpansion != null;
    }

    /**
     * Checks if RVNKCore integration is available.
     * @return true if RVNKCore is loaded and services are registered
     */
    public boolean isRVNKCoreAvailable() {
        return rvnkCoreAvailable;
    }

    /**
     * Registers services with RVNKCore ServiceRegistry if available.
     * Uses reflection to avoid hard dependency on RVNKCore classes.
     */
    private void registerWithRVNKCore() {
        Plugin rvnkCorePlugin = getServer().getPluginManager().getPlugin("RVNKCore");
        if (rvnkCorePlugin == null || !rvnkCorePlugin.isEnabled()) {
            logger.info("RVNKCore not found - running in standalone mode");
            return;
        }

        try {
            // Get RVNKCore instance via static getInstance() method
            Class<?> rvnkCoreClass = Class.forName("org.fourz.rvnkcore.RVNKCore");
            Object coreInstance = rvnkCoreClass.getMethod("getInstance").invoke(null);
            if (coreInstance == null) {
                logger.warning("RVNKCore instance is null - services not registered");
                return;
            }

            // Get the ServiceRegistry from RVNKCore
            Object serviceRegistry = rvnkCoreClass.getMethod("getServiceRegistry").invoke(coreInstance);
            if (serviceRegistry == null) {
                logger.warning("RVNKCore ServiceRegistry is null - services not registered");
                return;
            }

            // Get the registerService method
            Class<?> registryClass = serviceRegistry.getClass();
            java.lang.reflect.Method registerMethod = registryClass.getMethod("registerService", Class.class, Object.class);

            // Register all services with RVNKCore ServiceRegistry
            int serviceCount = 0;
            registerMethod.invoke(serviceRegistry, ILoreService.class, loreManager);
            serviceCount++;
            registerMethod.invoke(serviceRegistry, IItemService.class, itemManager);
            serviceCount++;

            CollectionManager collectionManager = itemManager.getCollectionManager();
            if (collectionManager != null) {
                registerMethod.invoke(serviceRegistry, ICollectionService.class, collectionManager);
                serviceCount++;
            }
            if (submissionManager != null) {
                registerMethod.invoke(serviceRegistry, ISubmissionService.class, submissionManager);
                serviceCount++;
            }
            if (playerManager != null) {
                registerMethod.invoke(serviceRegistry, IPlayerLoreService.class, playerManager);
                serviceCount++;
            }
            if (loreBookManager != null) {
                registerMethod.invoke(serviceRegistry, ILoreBookService.class, loreBookManager);
                serviceCount++;
            }
            if (rngItemService != null) {
                registerMethod.invoke(serviceRegistry,
                    org.fourz.RVNKLore.service.IRngItemService.class, rngItemService);
                serviceCount++;
            }
            registerMethod.invoke(serviceRegistry, ILoreItemResolver.class, itemManager);
            serviceCount++;
            // #1650: discovery persistence has existed since #1832 but was unreachable from other
            // plugins, so RVNKQuests' LORE reward was a stub that reported success and wrote
            // nothing. Registering it is what makes that reward real.
            if (discoveryManager != null) {
                registerMethod.invoke(serviceRegistry,
                    org.fourz.RVNKLore.service.IDiscoveryService.class, discoveryManager);
                serviceCount++;
            }

            rvnkCoreAvailable = true;
            rvnkCoreInstance = coreInstance;
            logger.info("RVNKCore integration enabled - " + serviceCount + " services registered");

        } catch (ClassNotFoundException e) {
            logger.info("RVNKCore classes not found - running in standalone mode");
        } catch (Exception e) {
            logger.warning("Failed to register with RVNKCore: " + e.getMessage());
            logger.warning("Running in standalone mode");
        }
    }

    /**
     * Registers notification types with PlayerPreferencesService.
     * Allows players to control discovery and achievement notifications via /pref and /lore prefs.
     *
     * Phase 5: Dynamic type self-registration
     */
    private void registerNotificationTypes() {
        if (!rvnkCoreAvailable) {
            return;
        }

        try {
            PlayerPreferencesService prefsService = RVNKCore.getServiceSafe(PlayerPreferencesService.class);
            if (prefsService == null) {
                logger.debug("PlayerPreferencesService not available - notification types not registered");
                return;
            }

            java.util.List<NotificationTypeDefinition> types = java.util.Arrays.asList(
                    new NotificationTypeDefinition("rvnklore", "discovery",
                            "Lore item discovery notifications", true),
                    new NotificationTypeDefinition("rvnklore", "achievement",
                            "Achievement unlocked notifications", true),
                    new NotificationTypeDefinition("rvnklore", "collection_completion",
                            "Collection completion announcements", true),
                    new NotificationTypeDefinition("rvnklore", "settlement_enter",
                            "Entering a settlement (action bar)", true)
            );

            prefsService.registerNotificationTypes("rvnklore", types);
            logger.debug("Registered " + types.size() + " notification types with PlayerPreferencesService");

        } catch (Exception e) {
            logger.debug("Failed to register notification types: " + e.getMessage());
        }
    }

    /**
     * Unregisters services from RVNKCore ServiceRegistry.
     */
    private void unregisterFromRVNKCore() {
        if (!rvnkCoreAvailable || rvnkCoreInstance == null) {
            return;
        }

        try {
            Class<?> rvnkCoreClass = rvnkCoreInstance.getClass();
            Object serviceRegistry = rvnkCoreClass.getMethod("getServiceRegistry").invoke(rvnkCoreInstance);
            if (serviceRegistry == null) {
                return;
            }

            Class<?> registryClass = serviceRegistry.getClass();
            java.lang.reflect.Method unregisterMethod = registryClass.getMethod("unregisterService", Class.class);

            // Unregister services in reverse order
            try {
                Class<?> loreApiServiceClass = Class.forName("org.fourz.rvnkcore.api.service.ILoreApiService");
                unregisterMethod.invoke(serviceRegistry, loreApiServiceClass);
            } catch (ClassNotFoundException ignored) {}
            unregisterMethod.invoke(serviceRegistry, org.fourz.RVNKLore.service.IDiscoveryService.class);
            unregisterMethod.invoke(serviceRegistry, ILoreItemResolver.class);
            unregisterMethod.invoke(serviceRegistry, ILoreBookService.class);
            unregisterMethod.invoke(serviceRegistry, IPlayerLoreService.class);
            unregisterMethod.invoke(serviceRegistry, ISubmissionService.class);
            unregisterMethod.invoke(serviceRegistry, ICollectionService.class);
            unregisterMethod.invoke(serviceRegistry, IItemService.class);
            unregisterMethod.invoke(serviceRegistry, ILoreService.class);

            logger.debug("Services unregistered from RVNKCore");

        } catch (Exception e) {
            logger.warning("Failed to unregister from RVNKCore: " + e.getMessage());
        }

        rvnkCoreAvailable = false;
        rvnkCoreInstance = null;
    }
}
