package org.fourz.RVNKLore.command;

import me.ryanhamshire.GriefPrevention.Claim;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.integration.griefprevention.ClaimIds;
import org.fourz.RVNKLore.integration.griefprevention.GriefPreventionIntegration;
import org.fourz.RVNKLore.lore.LoreEntry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * {@code /lore here}: the GriefPrevention claim you stand in, who owns it, and the lore tied to it
 * (#2719, epic #2717 phase 1). Read-only.
 *
 * <ul>
 *   <li>{@code /lore here} - the claim at your feet, its size, the lore that lists it in
 *       {@code claim_ids}, and location lore nearby.</li>
 *   <li>{@code /lore here near [radius]} - claims within the radius (default 64, max 256).</li>
 *   <li>Console or staff: {@code /lore here <player> [near [radius]]}.</li>
 * </ul>
 *
 * <p>Trust lists (managers, builders, containers, access) are shown only to the claim's owner,
 * its managers and staff (Derek, 2026-12-20).</p>
 */
public class LoreHereSubCommand implements SubCommand {

    static final int DEFAULT_NEAR_RADIUS = 64;
    static final int MAX_NEAR_RADIUS = 256;
    static final int NEARBY_LORE_RADIUS = 48;
    private static final int LIST_LIMIT = 10;

    private final RVNKLore plugin;

    public LoreHereSubCommand(RVNKLore plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        int i = 0;
        Player target;
        if (args.length > 0 && !args[0].equalsIgnoreCase("near")) {
            if (sender instanceof Player && !LoreCommandUtil.isAdmin(sender)) {
                sender.sendMessage(ChatColor.RED + "✖ Only staff can look at another player's spot.");
                return true;
            }
            target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                sender.sendMessage(ChatColor.RED + "✖ Player not online: " + args[0]);
                return true;
            }
            i = 1;
        } else if (sender instanceof Player p) {
            target = p;
        } else {
            sender.sendMessage(ChatColor.RED + "▶ Usage from console: /lore here <player> [near [radius]]");
            return true;
        }

        GriefPreventionIntegration gp = plugin.getGriefPreventionIntegration();
        if (gp == null || !gp.isEnabled()) {
            sender.sendMessage(ChatColor.RED + "✖ GriefPrevention is not running on this server.");
            return true;
        }

        Location loc = target.getLocation();
        if (args.length > i && args[i].equalsIgnoreCase("near")) {
            int radius = DEFAULT_NEAR_RADIUS;
            if (args.length > i + 1) {
                try {
                    radius = Math.max(1, Math.min(MAX_NEAR_RADIUS, Integer.parseInt(args[i + 1])));
                } catch (NumberFormatException e) {
                    sender.sendMessage(ChatColor.RED + "✖ Radius must be a number.");
                    return true;
                }
            }
            showNear(sender, gp, loc, radius);
        } else {
            showHere(sender, gp, loc);
        }
        return true;
    }

    private void showHere(CommandSender sender, GriefPreventionIntegration gp, Location loc) {
        sender.sendMessage(ChatColor.GOLD + "=== Here: " + loc.getWorld().getName() + " "
            + loc.getBlockX() + " " + loc.getBlockY() + " " + loc.getBlockZ() + " ===");
        Optional<Claim> at = gp.getClaimAt(loc);
        Claim top = null;
        if (at.isEmpty()) {
            sender.sendMessage(ChatColor.GRAY + "Not in a claim.");
        } else {
            Claim claim = at.get();
            top = claim.parent != null ? claim.parent : claim;
            sender.sendMessage(ChatColor.YELLOW + "Claim #" + top.getID() + ChatColor.GRAY + " - owner "
                + ChatColor.WHITE + ownerName(top));
            Location a = top.getLesserBoundaryCorner();
            Location b = top.getGreaterBoundaryCorner();
            sender.sendMessage(ChatColor.GRAY + "Size: " + top.getWidth() + " x " + top.getHeight()
                + " (" + top.getArea() + " blocks), corners " + a.getBlockX() + "," + a.getBlockZ()
                + " to " + b.getBlockX() + "," + b.getBlockZ());
            if (plugin.getSettlementModule() != null) {
                final long topId = top.getID();
                plugin.getSettlementModule().cache().forClaim(topId).ifPresent(st ->
                        sender.sendMessage(ChatColor.YELLOW + "Settlement: " + ChatColor.WHITE + st.name()
                                + ChatColor.GRAY + " (" + st.kind().toLowerCase() + ") - /settlement info"));
            }
            if (claim != top) {
                sender.sendMessage(ChatColor.GRAY + "You are in subdivision #" + claim.getID() + ".");
            }
            if (canSeeTrust(sender, gp, top)) {
                showTrust(sender, top);
            } else {
                sender.sendMessage(ChatColor.DARK_GRAY + "Trust lists: shown to the owner and staff.");
            }
        }

        List<LoreEntry> entries = plugin.getLoreManager() == null ? List.of()
            : plugin.getLoreManager().getAllLoreEntriesSync();
        if (top != null) {
            long id = top.getID();
            List<LoreEntry> tied = entries.stream()
                .filter(e -> ClaimIds.of(e).contains(id))
                .collect(Collectors.toList());
            if (tied.isEmpty()) {
                sender.sendMessage(ChatColor.GRAY + "No lore is tied to this claim.");
            } else {
                for (LoreEntry e : tied) {
                    sender.sendMessage(ChatColor.AQUA + "Lore: " + ChatColor.WHITE + e.getName()
                        + ChatColor.GRAY + " (" + e.getType() + ")");
                }
            }
        }
        List<String> nearby = nearbyLore(entries, loc);
        if (!nearby.isEmpty()) {
            sender.sendMessage(ChatColor.AQUA + "Lore nearby (" + NEARBY_LORE_RADIUS + " blocks):");
            nearby.forEach(line -> sender.sendMessage(ChatColor.GRAY + "  " + line));
        }
    }

    private List<String> nearbyLore(List<LoreEntry> entries, Location loc) {
        record Hit(LoreEntry entry, double dist) { }
        List<Hit> hits = new ArrayList<>();
        for (LoreEntry e : entries) {
            if (!e.isApproved()) continue;
            Location l;
            try {
                l = e.getLocation();
            } catch (Exception ex) {
                continue;
            }
            if (l == null || l.getWorld() == null || !l.getWorld().equals(loc.getWorld())) continue;
            double d = l.distance(loc);
            if (d <= NEARBY_LORE_RADIUS) hits.add(new Hit(e, d));
        }
        return hits.stream()
            .sorted(Comparator.comparingDouble(Hit::dist))
            .limit(5)
            .map(h -> h.entry().getName() + " (" + h.entry().getType() + ") - " + Math.round(h.dist()) + " m")
            .collect(Collectors.toList());
    }

    private void showNear(CommandSender sender, GriefPreventionIntegration gp, Location loc, int radius) {
        record Near(Claim claim, double dist) { }
        List<Near> found = new ArrayList<>();
        for (Claim c : gp.getDataStore().getClaims()) {
            if (c.parent != null) continue;
            Location a = c.getLesserBoundaryCorner();
            if (a.getWorld() == null || !a.getWorld().equals(loc.getWorld())) continue;
            double d = distanceToClaim(a.getBlockX(), a.getBlockZ(),
                c.getGreaterBoundaryCorner().getBlockX(), c.getGreaterBoundaryCorner().getBlockZ(),
                loc.getBlockX(), loc.getBlockZ());
            if (d <= radius) found.add(new Near(c, d));
        }
        found.sort(Comparator.comparingDouble(Near::dist));
        sender.sendMessage(ChatColor.GOLD + "=== Claims within " + radius + " blocks: " + found.size() + " ===");
        for (Near n : found.subList(0, Math.min(LIST_LIMIT, found.size()))) {
            Claim c = n.claim();
            sender.sendMessage(ChatColor.YELLOW + "#" + c.getID() + ChatColor.GRAY + " " + ownerName(c)
                + " - " + (n.dist() == 0 ? "here" : Math.round(n.dist()) + " m")
                + ", " + c.getWidth() + " x " + c.getHeight());
        }
        if (found.size() > LIST_LIMIT) {
            sender.sendMessage(ChatColor.DARK_GRAY + "... " + (found.size() - LIST_LIMIT) + " more");
        }
    }

    /** Horizontal distance from (x, z) to the nearest point of a claim box; 0 inside. */
    static double distanceToClaim(int minX, int minZ, int maxX, int maxZ, int x, int z) {
        int dx = Math.max(0, Math.max(minX - x, x - maxX));
        int dz = Math.max(0, Math.max(minZ - z, z - maxZ));
        return Math.sqrt((double) dx * dx + (double) dz * dz);
    }

    private boolean canSeeTrust(CommandSender sender, GriefPreventionIntegration gp, Claim claim) {
        if (!(sender instanceof Player p)) return true; // console is staff
        return LoreCommandUtil.isAdmin(sender) || gp.ownsOrManagesClaim(p, claim);
    }

    private void showTrust(CommandSender sender, Claim claim) {
        ArrayList<String> builders = new ArrayList<>();
        ArrayList<String> containers = new ArrayList<>();
        ArrayList<String> accessors = new ArrayList<>();
        ArrayList<String> managers = new ArrayList<>();
        claim.getPermissions(builders, containers, accessors, managers);
        sender.sendMessage(ChatColor.GRAY + "Managers: " + ChatColor.WHITE + names(managers));
        sender.sendMessage(ChatColor.GRAY + "Builders: " + ChatColor.WHITE + names(builders));
        sender.sendMessage(ChatColor.GRAY + "Containers: " + ChatColor.WHITE + names(containers));
        sender.sendMessage(ChatColor.GRAY + "Access: " + ChatColor.WHITE + names(accessors));
    }

    static String trustName(String raw, java.util.function.Function<UUID, String> nameOf) {
        if (raw == null || raw.isBlank()) return "?";
        if (raw.equalsIgnoreCase("public")) return "everyone";
        if (raw.startsWith("[") && raw.endsWith("]")) return "permission " + raw.substring(1, raw.length() - 1);
        try {
            String n = nameOf.apply(UUID.fromString(raw));
            return n != null ? n : raw;
        } catch (IllegalArgumentException e) {
            return raw;
        }
    }

    private static String names(List<String> raw) {
        if (raw.isEmpty()) return "-";
        return raw.stream()
            .map(r -> trustName(r, u -> { OfflinePlayer op = Bukkit.getOfflinePlayer(u); return op.getName(); }))
            .collect(Collectors.joining(", "));
    }

    private static String ownerName(Claim c) {
        if (c.isAdminClaim()) return "an administrator";
        String n = c.getOwnerName();
        return n != null ? n : String.valueOf(c.getOwnerID());
    }

    @Override
    public String getDescription() {
        return "Show the claim you stand in, its owner and the lore tied to it";
    }

    @Override
    public String getUsage() {
        return "/lore here [near [radius]]";
    }

    @Override
    public boolean hasPermission(CommandSender sender) {
        return sender.hasPermission("rvnklore.use") || LoreCommandUtil.isAdmin(sender);
    }

    @Override
    public List<String> getTabCompletions(CommandSender sender, String[] args) {
        if (args.length == 1) {
            List<String> out = new ArrayList<>(List.of("near"));
            if (LoreCommandUtil.isAdmin(sender)) {
                Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
            }
            String prefix = args[0].toLowerCase();
            return out.stream().filter(s -> s.toLowerCase().startsWith(prefix)).collect(Collectors.toList());
        }
        return List.of();
    }
}
