package org.fourz.RVNKLore.integration.dynmap;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.dynmap.DynmapCommonAPI;
import org.dynmap.markers.MarkerAPI;
import org.dynmap.markers.MarkerSet;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.config.ConfigManager;
import org.fourz.RVNKLore.lore.LoreType;
import org.fourz.rvnkcore.util.log.LogManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Manages Dynmap API lifecycle using the DynmapCommonAPIListener pattern.
 * Listens for Dynmap enable/disable events to safely initialize/cleanup markers.
 */
public class DynmapIntegration implements Listener {

    private final RVNKLore plugin;
    private final LogManager logger;
    private DynmapCommonAPI dynmapApi;
    private MarkerAPI markerApi;
    private Map<LoreType, MarkerSet> loreMarkerSets;
    private MarkerSet collectionMarkerSet;
    private LoreMarkerManager markerManager;
    private CollectionMarkerManager collectionMarkerManager;
    private DynmapMarkerReader markerReader;
    private SettlementMarkerWriter settlementWriter;
    private Object mapManager;
    private Method mapManagerGetWorld;
    private boolean worldLookupFailed = false;
    private boolean enabled = false;

    public DynmapIntegration(RVNKLore plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "DynmapIntegration");
    }

    /**
     * Attempt to activate Dynmap integration.
     * Called during plugin enable or when Dynmap is detected.
     *
     * @return true if integration was activated successfully
     */
    public boolean activate() {
        ConfigManager config = plugin.getConfigManager();
        if (!config.isDynmapEnabled()) {
            logger.info("Dynmap integration disabled in config");
            return false;
        }

        org.bukkit.plugin.Plugin dynmapPlugin = plugin.getServer().getPluginManager().getPlugin("dynmap");
        if (dynmapPlugin == null || !dynmapPlugin.isEnabled()) {
            logger.info("Dynmap not found - map marker support disabled");
            return false;
        }

        try {
            dynmapApi = (DynmapCommonAPI) dynmapPlugin;
            markerApi = dynmapApi.getMarkerAPI();
            if (markerApi == null) {
                logger.warning("Dynmap MarkerAPI not available");
                return false;
            }

            initMarkerSets();
            markerManager = new LoreMarkerManager(plugin, markerApi, loreMarkerSets);
            markerManager.populateAllMarkers();

            // Initialize collection marker manager with its own dedicated set
            initCollectionMarkerSet();
            collectionMarkerManager = new CollectionMarkerManager(plugin, markerApi, collectionMarkerSet);
            collectionMarkerManager.populateAllCollectionMarkers();
            plugin.getServer().getPluginManager().registerEvents(collectionMarkerManager, plugin);

            markerReader = new DynmapMarkerReader(markerApi, logger);
            settlementWriter = new SettlementMarkerWriter(markerApi);
            enabled = true;
            logger.debug("Dynmap integration activated - " + loreMarkerSets.size() + " per-type marker layers created");
            requestSettlementRedraw();
            return true;
        } catch (Exception e) {
            logger.warning("Failed to initialize Dynmap integration: " + e.getMessage());
            cleanup();
            return false;
        }
    }

    private void initMarkerSets() {
        ConfigManager config = plugin.getConfigManager();
        loreMarkerSets = new EnumMap<>(LoreType.class);

        for (LoreType type : LoreType.values()) {
            if (!type.isLocationCapable()) {
                continue;
            }

            String setId = "rvnklore_" + type.name().toLowerCase();
            String setLabel = config.getDynmapLayerLabel(type);

            MarkerSet set = markerApi.getMarkerSet(setId);
            if (set == null) {
                set = markerApi.createMarkerSet(setId, setLabel, null, false);
            }

            if (set != null) {
                set.setMarkerSetLabel(setLabel);
                set.setHideByDefault(config.isDynmapLayerHidden(type));
                set.setLayerPriority(config.getDynmapLayerPriority(type));
                loreMarkerSets.put(type, set);
                logger.debug("Created marker layer: " + setLabel + " (" + setId + ")");
            }
        }

        logger.info("Initialized " + loreMarkerSets.size() + " per-type Dynmap layers");
    }

    private void initCollectionMarkerSet() {
        ConfigManager config = plugin.getConfigManager();
        String setId = config.getDynmapMarkerSetId() + "_collections";
        String setLabel = "Collections";

        collectionMarkerSet = markerApi.getMarkerSet(setId);
        if (collectionMarkerSet == null) {
            collectionMarkerSet = markerApi.createMarkerSet(setId, setLabel, null, false);
        }
        if (collectionMarkerSet != null) {
            collectionMarkerSet.setMarkerSetLabel(setLabel);
            collectionMarkerSet.setHideByDefault(true);
            collectionMarkerSet.setLayerPriority(20);
        }
    }

    @EventHandler
    public void onPluginEnable(PluginEnableEvent event) {
        if ("dynmap".equalsIgnoreCase(event.getPlugin().getName()) && !enabled) {
            logger.info("Dynmap loaded - attempting late integration");
            activate();
        }
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent event) {
        if ("dynmap".equalsIgnoreCase(event.getPlugin().getName()) && enabled) {
            logger.info("Dynmap unloaded - cleaning up integration");
            cleanup();
        }
    }

    /** Dynmap came up after settlements started: draw the settlement layer now (#2723). */
    private void requestSettlementRedraw() {
        try {
            org.fourz.RVNKLore.settlement.SettlementModule m = plugin.getSettlementModule();
            if (m != null) m.requestMapRedraw();
        } catch (Throwable t) {
            // settlements off, or an RVNKCore without the settlement classes
        }
    }

    /**
     * Draws the settlement layer (#2723). Main thread only.
     *
     * @return markers in the layer after the write, or -1 when Dynmap is not active
     */
    public int drawSettlements(List<org.fourz.RVNKLore.settlement.SettlementMapModel.Drawing> drawings) {
        if (!enabled || settlementWriter == null) return -1;
        return settlementWriter.apply(drawings);
    }

    /** Removes the settlement layer (map layer turned off). Main thread only. */
    public void clearSettlements() {
        if (settlementWriter != null) settlementWriter.clear();
    }

    /**
     * True when Dynmap has a map for this world. Reads Dynmap's MapManager by reflection (it is not in
     * the API jar); when that is not possible every world counts as known.
     */
    public boolean isWorldKnown(String world) {
        if (!enabled) return false;
        if (worldLookupFailed) return true;
        try {
            if (mapManagerGetWorld == null) {
                org.bukkit.plugin.Plugin dp = plugin.getServer().getPluginManager().getPlugin("dynmap");
                if (dp == null) return false;
                Class<?> mm = Class.forName("org.dynmap.MapManager", false, dp.getClass().getClassLoader());
                Field f = mm.getField("mapman");
                mapManager = f.get(null);
                if (mapManager == null) return true;
                mapManagerGetWorld = mm.getMethod("getWorld", String.class);
            }
            return mapManagerGetWorld.invoke(mapManager, world) != null;
        } catch (Throwable t) {
            worldLookupFailed = true;
            logger.debug("Dynmap world lookup not available (" + t.getClass().getSimpleName()
                    + "); settlement claims are drawn on every loaded world");
            return true;
        }
    }

    public void cleanup() {
        if (settlementWriter != null) {
            try {
                settlementWriter.clear();
            } catch (Exception e) {
                // Dynmap may be shutting down
            }
            settlementWriter = null;
        }
        mapManager = null;
        mapManagerGetWorld = null;
        worldLookupFailed = false;
        if (markerManager != null) {
            markerManager.cleanup();
            markerManager = null;
        }
        if (collectionMarkerManager != null) {
            collectionMarkerManager.cleanup();
            collectionMarkerManager = null;
        }
        loreMarkerSets = null;
        collectionMarkerSet = null;
        markerApi = null;
        dynmapApi = null;
        enabled = false;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public LoreMarkerManager getMarkerManager() {
        return markerManager;
    }

    public CollectionMarkerManager getCollectionMarkerManager() {
        return collectionMarkerManager;
    }

    public DynmapMarkerReader getMarkerReader() {
        return markerReader;
    }
}
