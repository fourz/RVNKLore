package org.fourz.RVNKLore.command;

import me.ryanhamshire.GriefPrevention.Claim;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.RVNKLore;
import org.fourz.RVNKLore.integration.griefprevention.GriefPreventionIntegration;
import org.fourz.RVNKLore.lore.LoreEntry;
import org.fourz.RVNKLore.lore.LoreType;
import org.fourz.RVNKLore.lore.LoreTypePermission;
import org.fourz.RVNKLore.search.LoreSearchService;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Subcommand for adding new lore entries.
 *
 * <p>Player usage: /lore add &lt;type&gt; &lt;name&gt; [--desc &lt;text&gt;] [--approve]</p>
 * <p>Console usage: /lore add &lt;type&gt; &lt;name&gt; [--desc &lt;text&gt;] [--at &lt;x&gt; &lt;y&gt; &lt;z&gt;] [--world &lt;name&gt;] [--approve]</p>
 *
 * <p>--at accepts 3-arg (x y z) or 4-arg (world x y z) forms.
 * Players infer world from current location; console requires --world or 4-arg --at.</p>
 * <p>--approve auto-approves the entry (requires rvnklore.admin).</p>
 * <p>ITEM and HEAD types require a player (need item in hand).</p>
 */
public class LoreAddSubCommand implements SubCommand {
    private final RVNKLore plugin;
    private final LogManager logger;
    private final TabCompletionUtil tabCompletionUtil;

    public LoreAddSubCommand(RVNKLore plugin) {
        this.plugin = plugin;
        this.logger = LogManager.getInstance(plugin, "LoreAddSubCommand");
        this.tabCompletionUtil = new TabCompletionUtil(new LoreSearchService(plugin));
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        boolean isPlayer = sender instanceof Player;

        // Require at least type and name
        if (args.length < 2) {
            sender.sendMessage(ChatColor.RED + "\u25b6 Usage: /lore add <type> <name> [--desc <text>] [--at <x> <y> <z>] [--world <name>] [--approve]");
            sender.sendMessage(ChatColor.RED + "\u25b6 HEAD from console: /lore add HEAD <name> --mob <entity> | --texture <base64> --desc <text> [--approve]");
            return true;
        }

        String typeStr = args[0].toUpperCase();

        LoreType type;
        try {
            type = LoreType.valueOf(typeStr);
        } catch (IllegalArgumentException e) {
            sender.sendMessage(ChatColor.RED + "\u2716 Invalid lore type: " + typeStr);
            sender.sendMessage(ChatColor.RED + "\u25b6 Valid types: " +
                    Arrays.stream(LoreType.values()).map(LoreType::name).collect(Collectors.joining(", ")));
            return true;
        }

        // Type-permission matrix gate (spec \u00a71)
        if (LoreTypePermission.isAdminOnly(type) && !sender.hasPermission("rvnklore.admin")) {
            sender.sendMessage(ChatColor.RED + "\u2716 " + type.name() + " entries require admin permission.");
            return true;
        }

        // HEAD without an item in hand (#2601): --mob <entity> or --texture <base64>, so console and
        // automation can create a head entry. Pre-scan here; the main flag loop skips these tokens.
        String headMob = null;
        String headTexture = null;
        for (int i = 1; i < args.length - 1; i++) {
            if ("--mob".equalsIgnoreCase(args[i])) headMob = args[i + 1];
            if ("--texture".equalsIgnoreCase(args[i])) headTexture = args[i + 1];
        }
        boolean headFromFlags = type == LoreType.HEAD && (headMob != null || headTexture != null);
        if (headMob != null && headTexture != null) {
            sender.sendMessage(ChatColor.RED + "\u2716 Use --mob or --texture, not both.");
            return true;
        }
        if (headMob != null) {
            try {
                headMob = org.bukkit.entity.EntityType.valueOf(headMob.toUpperCase()).name();
            } catch (IllegalArgumentException e) {
                sender.sendMessage(ChatColor.RED + "\u2716 Unknown entity type for --mob: " + headMob);
                return true;
            }
        }
        if (headTexture != null && !headTexture.matches("[A-Za-z0-9+/=]{20,4096}")) {
            sender.sendMessage(ChatColor.RED + "\u2716 --texture must be a base64 skin texture value.");
            return true;
        }

        // ITEM and HEAD types require a player (need item in hand), unless HEAD names its head by flag
        if (!isPlayer && (type == LoreType.ITEM || (type == LoreType.HEAD && !headFromFlags))) {
            sender.sendMessage(ChatColor.RED + "\u2716 " + type.name() + " type requires a player (item in hand needed).");
            return true;
        }

        // Parse flags: --at, --world, --desc, --approve
        double[] coords = null;
        String atWorldName = null;    // world from 4-arg --at form
        String flagWorldName = null;  // world from --world flag
        List<String> nameArgs = new ArrayList<>();
        List<String> descArgs = new ArrayList<>();
        boolean parsingDesc = false;
        boolean autoApprove = false;

        for (int i = 1; i < args.length; i++) {
            if ("--at".equalsIgnoreCase(args[i])) {
                parsingDesc = false;
                // Detect 3-arg (x y z) vs 4-arg (world x y z) form
                // Try parsing next arg as a number to distinguish
                if (i + 3 >= args.length) {
                    sender.sendMessage(ChatColor.RED + "\u2716 --at requires at least: <x> <y> <z>");
                    return true;
                }

                boolean nextIsNumber;
                try {
                    Double.parseDouble(args[i + 1]);
                    nextIsNumber = true;
                } catch (NumberFormatException e) {
                    nextIsNumber = false;
                }

                if (nextIsNumber) {
                    // 3-arg form: --at <x> <y> <z>
                    try {
                        coords = new double[] {
                            Double.parseDouble(args[i + 1]),
                            Double.parseDouble(args[i + 2]),
                            Double.parseDouble(args[i + 3])
                        };
                    } catch (NumberFormatException e) {
                        sender.sendMessage(ChatColor.RED + "\u2716 Invalid coordinates. Expected numbers for x, y, z.");
                        return true;
                    }
                    i += 3;
                } else {
                    // 4-arg form: --at <world> <x> <y> <z>
                    if (i + 4 >= args.length) {
                        sender.sendMessage(ChatColor.RED + "\u2716 --at requires: <world> <x> <y> <z> or <x> <y> <z>");
                        return true;
                    }
                    atWorldName = args[i + 1];
                    try {
                        coords = new double[] {
                            Double.parseDouble(args[i + 2]),
                            Double.parseDouble(args[i + 3]),
                            Double.parseDouble(args[i + 4])
                        };
                    } catch (NumberFormatException e) {
                        sender.sendMessage(ChatColor.RED + "\u2716 Invalid coordinates. Expected numbers for x, y, z.");
                        return true;
                    }
                    i += 4;
                }
                continue;
            }
            if ("--world".equalsIgnoreCase(args[i])) {
                parsingDesc = false;
                if (i + 1 >= args.length) {
                    sender.sendMessage(ChatColor.RED + "\u2716 --world requires a world name.");
                    return true;
                }
                flagWorldName = args[i + 1];
                i += 1;
                continue;
            }
            if ("--desc".equalsIgnoreCase(args[i])) {
                parsingDesc = true;
                continue;
            }
            if ("--approve".equalsIgnoreCase(args[i])) {
                parsingDesc = false;
                autoApprove = true;
                continue;
            }
            if ("--mob".equalsIgnoreCase(args[i]) || "--texture".equalsIgnoreCase(args[i])) {
                parsingDesc = false;
                i += 1; // value read in the pre-scan above
                continue;
            }
            if (parsingDesc) {
                descArgs.add(args[i]);
            } else {
                nameArgs.add(args[i]);
            }
        }

        if (nameArgs.isEmpty()) {
            sender.sendMessage(ChatColor.RED + "\u2716 Name is required.");
            return true;
        }

        // Check --approve permission (admin-only flag)
        if (autoApprove && !sender.hasPermission("rvnklore.admin")) {
            sender.sendMessage(ChatColor.RED + "\u2716 --approve requires rvnklore.admin.");
            autoApprove = false;
        }

        // Resolve world for --at coordinates.
        //
        // An unloaded world is no longer refused (#1366). koz, zeal, zothique and alphac are real,
        // visitable worlds that are simply not up on whichever server takes the command, and
        // "Unknown world" turned every one of those into a rejected entry. The name is stored
        // verbatim and the coordinates are kept; getLocation() resolves them once the world loads.
        //
        // parsedLocation stays null in that case ON PURPOSE - it feeds the GriefPrevention claim
        // check below, which cannot run against a world that is not loaded.
        Location parsedLocation = null;
        String locWorldName = null;
        boolean worldDeferred = false;
        if (coords != null) {
            // --world flag overrides 4-arg --at world name
            locWorldName = flagWorldName != null ? flagWorldName : atWorldName;

            if (locWorldName == null) {
                // No explicit world — infer from player or error for console
                if (isPlayer) {
                    locWorldName = ((Player) sender).getWorld().getName();
                } else {
                    sender.sendMessage(ChatColor.RED + "\u2716 Console requires --world <name> or 4-arg --at <world> <x> <y> <z>");
                    return true;
                }
            }

            World world = Bukkit.getWorld(locWorldName);
            if (world != null) {
                parsedLocation = new Location(world, coords[0], coords[1], coords[2]);
            } else {
                worldDeferred = true;
            }
        }

        String name = String.join(" ", nameArgs).replaceAll("^\"|\"$", "").trim();
        String description = descArgs.isEmpty() ? null : String.join(" ", descArgs);
        Player player = isPlayer ? (Player) sender : null;

        // FACTION: require GP claim ownership at the effective location (non-admin players only)
        if (type == LoreType.FACTION && !sender.hasPermission("rvnklore.admin")) {
            if (!isPlayer) {
                sender.sendMessage(ChatColor.RED + "✖ FACTION entries require a player (GP claim check needed).");
                return true;
            }
            GriefPreventionIntegration gp = plugin.getGriefPreventionIntegration();
            if (gp == null || !gp.isEnabled()) {
                sender.sendMessage(ChatColor.RED + "✖ FACTION entries require GriefPrevention to be installed.");
                return true;
            }
            // A deferred world cannot be claim-checked, and falling through to the player's own
            // position would check the wrong place entirely: the entry would be stored at the
            // named coordinates while the permission was granted for wherever the player happens
            // to stand. Refuse instead. Storing an unresolved location is fine (#1366); granting
            // FACTION ownership off the back of an unverifiable one is not.
            if (worldDeferred) {
                sender.sendMessage(ChatColor.RED + "\u2716 World '" + locWorldName + "' is not loaded, so its "
                        + "GriefPrevention claim cannot be checked. Load the world, or ask an admin.");
                return true;
            }
            Location checkLocation = parsedLocation != null ? parsedLocation : player.getLocation();
            java.util.Optional<Claim> claimOpt = gp.getClaimAt(checkLocation);
            if (!claimOpt.isPresent()) {
                sender.sendMessage(ChatColor.RED + "✖ You must be standing in your GriefPrevention claim to create a FACTION entry.");
                return true;
            }
            if (!gp.ownsOrManagesClaim(player, claimOpt.get())) {
                sender.sendMessage(ChatColor.RED + "✖ You must own or manage the GriefPrevention claim at this location to create a FACTION entry.");
                return true;
            }
        }

        // For ITEM type, require material in hand (player-only, checked above)
        if (type == LoreType.ITEM && player != null) {
            if (player.getInventory().getItemInMainHand().getType() == org.bukkit.Material.AIR) {
                player.sendMessage(ChatColor.RED + "\u2716 You must be holding the item you want to register as lore in your main hand.");
                player.sendMessage(ChatColor.RED + "\u25b6 Hold the item and run the command again.");
                return true;
            }
        }

        // Create lore entry
        LoreEntry entry;
        if (player != null) {
            entry = new LoreEntry(name, description, type, player);
        } else {
            entry = new LoreEntry(name, description, type, (String) null);
        }

        // For ITEM type, set material from hand
        if (type == LoreType.ITEM && player != null) {
            org.bukkit.Material mat = player.getInventory().getItemInMainHand().getType();
            entry.addMetadata("material", mat.name());
        }

        // Set location: --at flag takes priority, then player location for spatial types
        if (locWorldName != null && coords != null) {
            // By NAME, so an unloaded world keeps its coordinates instead of losing them (#1366).
            // Also stamps world_status metadata.
            entry.applyLocationByWorldName(locWorldName, coords[0], coords[1], coords[2]);
        } else if (player != null && type.isLocationCapable()) {
            entry.setLocation(player.getLocation());
        }

        // HEAD named by flag (#2601): the head handler builds the item from this metadata.
        if (headFromFlags) {
            entry.setNbtData("{}");
            if (headMob != null) {
                entry.addMetadata(org.fourz.RVNKLore.handler.CommonHeadHandler.META_HEAD_TYPE,
                        org.fourz.RVNKLore.handler.CommonHeadHandler.TYPE_MOB);
                entry.addMetadata(org.fourz.RVNKLore.handler.CommonHeadHandler.META_MOB_TYPE, headMob);
            } else {
                entry.addMetadata(org.fourz.RVNKLore.handler.CommonHeadHandler.META_HEAD_TYPE,
                        org.fourz.RVNKLore.handler.CommonHeadHandler.TYPE_CUSTOM);
                entry.addMetadata(org.fourz.RVNKLore.handler.CommonHeadHandler.META_TEXTURE_DATA, headTexture);
            }
        } else if (type == LoreType.HEAD && player != null &&
            player.getInventory().getItemInMainHand() != null) {
            // If player has item in hand and type is HEAD, get NBT data
            entry.setNbtData("{}");
        }

        final boolean finalAutoApprove = autoApprove;
        plugin.getLoreManager().addLoreEntry(entry).thenAccept(success ->
            Bukkit.getScheduler().runTask(plugin,
                () -> sendAddFeedback(sender, entry, type, name, isPlayer, finalAutoApprove, success)));
        return true;
    }

    private void sendAddFeedback(CommandSender sender, LoreEntry entry, LoreType type,
                                 String name, boolean isPlayer, boolean autoApprove, boolean success) {
        if (success) {
            sender.sendMessage(ChatColor.GREEN + "✓ Lore entry added: " + entry.getName() + " (" + entry.getType() + ")");
            // Say it out loud. The coordinates ARE stored, but the world is not up, so nothing
            // that needs a live World (dynmap markers, proximity discovery) will act on them yet.
            // Reporting it here is also what makes a mistyped world name visible immediately,
            // since the name is deliberately not validated against the server (#1366).
            if (entry.hasUnresolvedLocation()) {
                sender.sendMessage(ChatColor.YELLOW + "⚠ World '" + entry.getDeferredWorldName() + "' is not loaded. "
                        + "Coordinates stored (world_status=unloaded); they resolve when the world loads.");
            }
            if (autoApprove) {
                boolean approved = plugin.getLoreManager().approveLoreEntrySync(entry.getUUID());
                if (approved) {
                    sender.sendMessage(ChatColor.GREEN + "   Auto-approved and published.");
                    logger.info("Lore entry '" + name + "' (" + type + ") added and auto-approved by " + sender.getName());
                } else {
                    sender.sendMessage(ChatColor.YELLOW + "   ⚠ Entry added but auto-approve failed. Use /lore approve " + name);
                }
            } else if (LoreTypePermission.isPlayerWritable(type) && sender.hasPermission("rvnklore.approve.own")) {
                boolean approved = plugin.getLoreManager().approveLoreEntrySync(entry.getUUID());
                if (approved) {
                    sender.sendMessage(ChatColor.GREEN + "   Published immediately.");
                    logger.info("Lore entry '" + name + "' (" + type + ") auto-approved via approve.own for " + sender.getName());
                } else {
                    sender.sendMessage(ChatColor.YELLOW + "   ⚠ Entry added but auto-approve failed. Use /lore approve " + name);
                }
            } else if (isPlayer) {
                sender.sendMessage(ChatColor.YELLOW + "   Your submission will be reviewed by a staff member.");
            }
        } else {
            sender.sendMessage(ChatColor.RED + "✖ Failed to add lore entry.");
            String validationErrors = entry.getMetadata("validation_errors");
            if (validationErrors != null && !validationErrors.isEmpty()) {
                for (String error : validationErrors.split(";")) {
                    sender.sendMessage(ChatColor.RED + "   - " + error.trim());
                }
            }
        }
    }

    @Override
    public String getDescription() {
        return "Adds a new lore entry";
    }

    @Override
    public boolean hasPermission(CommandSender sender) {
        return sender.hasPermission("rvnklore.add") || sender.hasPermission("rvnklore.admin");
    }

    @Override
    public List<String> getTabCompletions(CommandSender sender, String[] args) {
        if (args.length == 1) {
            // Admins see all types; players see only types they can create
            if (sender.hasPermission("rvnklore.admin")) {
                return tabCompletionUtil.completeEnum(LoreType.class, args[0]);
            }
            String prefix = args[0].toLowerCase();
            return LoreTypePermission.PLAYER_WRITABLE_TAB.stream()
                    .map(LoreType::name)
                    .filter(n -> n.toLowerCase().startsWith(prefix))
                    .collect(Collectors.toList());
        }
        if (args.length >= 3) {
            String lastArg = args[args.length - 1].toLowerCase();
            // Suggest flags after name
            if (lastArg.startsWith("-")) {
                List<String> flags = new ArrayList<>();
                if ("--at".startsWith(lastArg)) flags.add("--at");
                if ("--desc".startsWith(lastArg)) flags.add("--desc");
                if ("--world".startsWith(lastArg)) flags.add("--world");
                if ("--approve".startsWith(lastArg)) flags.add("--approve");
                return flags;
            }
            // After --at or --world, suggest world names
            for (int i = 0; i < args.length; i++) {
                if ("--at".equalsIgnoreCase(args[i])) {
                    int posAfterAt = args.length - i - 1;
                    if (posAfterAt == 1) {
                        // Could be world name (4-arg) or x coord (3-arg) — suggest worlds
                        return Bukkit.getWorlds().stream()
                                .map(World::getName)
                                .filter(w -> w.toLowerCase().startsWith(lastArg))
                                .collect(Collectors.toList());
                    }
                    break;
                }
                if ("--world".equalsIgnoreCase(args[i])) {
                    int posAfterWorld = args.length - i - 1;
                    if (posAfterWorld == 1) {
                        return Bukkit.getWorlds().stream()
                                .map(World::getName)
                                .filter(w -> w.toLowerCase().startsWith(lastArg))
                                .collect(Collectors.toList());
                    }
                    break;
                }
            }
        }
        return new ArrayList<>();
    }

    /** Grammar and worked examples served by {@code /lore help <verb>} (#1981). */
    @Override
    public String getUsage() {
        return "/lore add <type> <name> [--desc <text>] [--at <x> <y> <z>] [--world <name>] [--approve]";
    }

    @Override
    public java.util.List<String> getExamples() {
        return java.util.List.of(
                "/lore add LANDMARK Sol Sanctum --desc An old-world shrine",
                "/lore add LANDMARK Sol Sanctum --at -316 118 447 --world alphac --approve",
                "  --approve skips the submission queue",
                "Types: GENERIC PLAYER CITY LANDMARK FACTION PATH ITEM EVENT QUEST",
                "ENCHANTMENT MONUMENT HEAD TAVERN GUILD SHRINE",
                "An entry with location data becomes proximity-discoverable immediately -",
                "the location cache refreshes on add, no restart needed.");
    }
}
