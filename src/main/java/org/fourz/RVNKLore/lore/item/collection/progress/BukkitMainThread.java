package org.fourz.RVNKLore.lore.item.collection.progress;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

/** Runs reward payouts on the main thread for the collection worker (#2870). */
public final class BukkitMainThread implements CollectionProgressTracker.MainThread {

    private final Plugin plugin;

    public BukkitMainThread(Plugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public <T> T call(Callable<T> task) throws Exception {
        // Already on the main thread (a legacy sync caller): waiting on the scheduler would deadlock.
        if (Bukkit.isPrimaryThread()) {
            return task.call();
        }
        return Bukkit.getScheduler().callSyncMethod(plugin, task).get(30, TimeUnit.SECONDS);
    }
}
