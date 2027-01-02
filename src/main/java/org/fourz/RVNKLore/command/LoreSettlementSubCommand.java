package org.fourz.RVNKLore.command;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.settlement.BukkitSettlementHooks;
import org.fourz.RVNKLore.settlement.SettlementModule;
import org.fourz.RVNKLore.settlement.SettlementServiceImpl;
import org.fourz.rvnkcore.api.settlement.SettlementDTO;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Lore pages of settlements (#2893), staff only, console-compatible.
 *
 * <pre>
 * /lore settlement link &lt;entry&gt; &lt;settlement&gt;   - the entry becomes the settlement's lore page
 * /lore settlement merge &lt;from&gt; &lt;into&gt;         - texts joined, discoveries moved, links moved, source archived
 * </pre>
 *
 * A settlement's lore page has no city icon of its own: the settlement marker carries its name and text.
 */
public class LoreSettlementSubCommand implements SubCommand {

    private final RVNKLore plugin;
    private final LogManager logger;

    public LoreSettlementSubCommand(RVNKLore plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "LoreSettlement");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!hasPermission(sender)) {
            sender.sendMessage(ChatColor.RED + "✖ Staff only.");
            return true;
        }
        String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "link" -> {
                if (args.length < 3) sender.sendMessage(ChatColor.RED + "▶ Usage: /lore settlement link <entry> <settlement>");
                else link(sender, args[1], join(args, 2));
            }
            case "merge" -> {
                if (args.length < 3) sender.sendMessage(ChatColor.RED + "▶ Usage: /lore settlement merge <from entry> <into entry>");
                else merge(sender, args[1], args[2]);
            }
            default -> sender.sendMessage(ChatColor.RED + "▶ Usage: /lore settlement <link <entry> <settlement> | merge <from> <into>>"
                    + ChatColor.GRAY + " (entries by id, or by name in quotes-free form)");
        }
        return true;
    }

    private LoreEntry entry(String input) {
        LoreEntry e = plugin.getLoreManager().getLoreEntryByNameSync(input);
        if (e == null) {
            try {
                e = plugin.getLoreManager().getLoreEntrySync(UUID.fromString(input));
            } catch (IllegalArgumentException ignored) { }
        }
        return e;
    }

    private SettlementServiceImpl service(CommandSender sender) {
        SettlementModule m = plugin.getSettlementModule();
        if (m == null || m.service() == null) {
            sender.sendMessage(ChatColor.RED + "✖ Settlements are not running on this server.");
            return null;
        }
        return m.service();
    }

    private void link(CommandSender sender, String entryInput, String settlementName) {
        SettlementServiceImpl service = service(sender);
        if (service == null) return;
        LoreEntry e = entry(entryInput);
        if (e == null) {
            sender.sendMessage(ChatColor.RED + "✖ No lore entry found: " + entryInput);
            return;
        }
        SettlementDTO s = service.findByName(settlementName).orElse(null);
        if (s == null) {
            sender.sendMessage(ChatColor.RED + "✖ No settlement called " + settlementName + ".");
            return;
        }
        String previous = s.loreEntryId();
        UUID actor = sender instanceof Player p ? p.getUniqueId() : null;
        service.linkLore(actor, s.name(), e.getId()).whenComplete((r, err) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (err != null || r == null || !r.ok()) {
                sender.sendMessage(ChatColor.RED + "✖ Not linked: " + (err != null ? err.getMessage() : r == null ? "no answer" : r.message()));
                return;
            }
            e.addMetadata(BukkitSettlementHooks.META_SETTLEMENT_ID, String.valueOf(s.id()));
            e.addMetadata(BukkitSettlementHooks.META_SERVER, service.serverId());
            if (!plugin.getLoreManager().updateLoreEntryInPlace(e)) {
                sender.sendMessage(ChatColor.RED + "✖ The settlement now points at " + e.getName()
                        + ", but the entry's settlement tag was not saved. Check the console.");
            }
            dropCityIcon(e);
            plugin.getSettlementModule().requestMapRedraw();
            sender.sendMessage(ChatColor.GREEN + "✓ " + e.getName() + " is now the lore page of " + s.name()
                    + ". Its city icon is gone; the settlement marker carries it"
                    + (e.isApproved() ? "." : " once the entry is approved."));
            if (previous != null && !previous.equals(e.getId())) {
                LoreEntry old = plugin.getLoreManager().getLoreEntryByIdSync(previous).orElse(null);
                sender.sendMessage(ChatColor.GRAY + "   The previous page " + (old != null ? old.getName() : previous)
                        + " is no longer used. Fold it in with: /lore settlement merge " + previous + " " + e.getId());
            }
            logger.info("Settlement " + s.name() + " (#" + s.id() + ") lore page -> " + e.getName() + " [" + e.getId()
                    + "] by " + sender.getName() + (previous != null ? " (was " + previous + ")" : ""));
        }));
    }

    private void merge(CommandSender sender, String fromInput, String intoInput) {
        LoreEntry from = entry(fromInput);
        LoreEntry into = entry(intoInput);
        if (from == null || into == null) {
            sender.sendMessage(ChatColor.RED + "✖ No lore entry found: " + (from == null ? fromInput : intoInput));
            return;
        }
        if (from.getId().equals(into.getId())) {
            sender.sendMessage(ChatColor.RED + "✖ Both names point at the same entry.");
            return;
        }
        // 1. The text: the source's description first (usually the older page), then the target's.
        String joined = joinDescriptions(from.getDescription(), into.getDescription());
        if (!joined.equals(into.getDescription())) {
            into.setDescription(joined);
            if (!plugin.getLoreManager().updateLoreEntryInPlace(into)) {
                sender.sendMessage(ChatColor.RED + "✖ " + into.getName() + " was not updated. Nothing else was changed.");
                return;
            }
        }
        sender.sendMessage(ChatColor.GRAY + "⚙ Merging " + from.getName() + " into " + into.getName() + "...");
        String fromId = from.getId();
        String intoId = into.getId();
        SettlementServiceImpl service = plugin.getSettlementModule() != null ? plugin.getSettlementModule().service() : null;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            int moved;
            List<String> relinked;
            try {
                moved = plugin.getDatabaseManager().getDiscoveryRepository().moveDiscoveriesSync(fromId, intoId);
                relinked = service != null ? service.relinkLore(fromId, intoId) : List.of();
            } catch (Exception ex) {
                Bukkit.getScheduler().runTask(plugin, () -> sender.sendMessage(ChatColor.RED
                        + "✖ Discoveries not moved (" + ex.getMessage() + "). The text was joined; "
                        + from.getName() + " was NOT archived."));
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                boolean archived = plugin.getDatabaseManager().softDeleteLoreEntry(from.getUUID());
                if (archived) {
                    plugin.getLoreManager().removeLoreEntry(from);
                    if (plugin.isDynmapAvailable()) {
                        plugin.getDynmapIntegration().getMarkerManager().deleteMarker(fromId);
                        plugin.getDynmapIntegration().getMarkerManager().createOrUpdateMarker(into);
                    }
                }
                if (plugin.getSettlementModule() != null) plugin.getSettlementModule().requestMapRedraw();
                sender.sendMessage(ChatColor.GREEN + "✓ Merged " + from.getName() + " into " + into.getName() + ": "
                        + moved + " discover" + (moved == 1 ? "y" : "ies") + " moved"
                        + (relinked.isEmpty() ? "" : ", lore page of " + String.join(", ", relinked) + " moved")
                        + (archived ? ", " + from.getName() + " archived (/lore list --archived)." : "."));
                if (!archived) sender.sendMessage(ChatColor.RED + "✖ " + from.getName() + " was not archived. Check the console.");
                logger.info("Merged lore " + from.getName() + " [" + fromId + "] into " + into.getName() + " [" + intoId
                        + "] by " + sender.getName() + ": discoveries moved " + moved + ", settlements relinked " + relinked
                        + ", archived " + archived);
            });
        });
    }

    private void dropCityIcon(LoreEntry e) {
        if (plugin.isDynmapAvailable()) plugin.getDynmapIntegration().getMarkerManager().deleteMarker(e.getId());
    }

    /** The source text, then the target text; the target alone when it already holds the source text. */
    static String joinDescriptions(String from, String into) {
        String f = from == null ? "" : from.strip();
        String i = into == null ? "" : into.strip();
        if (f.isEmpty() || i.contains(f)) return into == null ? "" : into;
        if (i.isEmpty()) return f;
        return f + " " + i;
    }

    private static String join(String[] a, int from) {
        return String.join(" ", java.util.Arrays.copyOfRange(a, from, a.length));
    }

    @Override
    public String getDescription() {
        return "Link a lore entry to a settlement, or merge two entries (staff)";
    }

    @Override
    public boolean hasPermission(CommandSender sender) {
        return LoreCommandUtil.isAdmin(sender);
    }

    @Override
    public List<String> getTabCompletions(CommandSender sender, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) for (String s : List.of("link", "merge")) if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(s);
        return out;
    }

    @Override
    public String getUsage() {
        return "/lore settlement <link <entry> <settlement> | merge <from> <into>>";
    }
}
