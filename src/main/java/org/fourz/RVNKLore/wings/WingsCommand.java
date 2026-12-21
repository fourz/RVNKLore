package org.fourz.RVNKLore.wings;

import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.chat.hover.content.Text;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.fourz.rvnkcore.util.log.LogManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * {@code /wings} (#2730): the tier, durability and prices of the elytra you hold (or wear), and
 * upgrades and repairs for wizbucks or vote points.
 *
 * <ul>
 *   <li>{@code /wings} - info with click buttons</li>
 *   <li>{@code /wings upgrade [wizbucks|points]} - next tier</li>
 *   <li>{@code /wings repair [wizbucks|points]} - back to 100%</li>
 *   <li>{@code /wings settier <player> <1-5>} - admin, for tests and fixes</li>
 * </ul>
 *
 * <p>Points are spent asynchronously; the pair is found again on the main thread afterwards, and the
 * charge is refunded when it is gone or changed.</p>
 */
public final class WingsCommand implements TabExecutor {

    public static final String PERM_USE = "rvnklore.wings";
    public static final String PERM_ADMIN = "rvnklore.wings.admin";
    private static final String P = ChatColor.DARK_AQUA + "[Wings] " + ChatColor.WHITE;

    private final Plugin plugin;
    private final WingsItem wings;
    private final BooleanSupplier enabled;
    private final LogManager logger;

    public WingsCommand(Plugin plugin, WingsItem wings, BooleanSupplier enabled, LogManager logger) {
        this.plugin = plugin;
        this.wings = wings;
        this.enabled = enabled;
        this.logger = logger;
    }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!enabled.getAsBoolean()) { s.sendMessage(P + "Wings tiers are not enabled on this server."); return true; }
        if (a.length >= 1 && a[0].equalsIgnoreCase("settier")) { setTier(s, a); return true; }
        if (!(s instanceof Player p)) { s.sendMessage(P + "Hold or wear an elytra and run this in game."); return true; }
        if (!p.hasPermission(PERM_USE)) { p.sendMessage(P + ChatColor.RED + "You cannot use /wings."); return true; }
        Held held = held(p);
        if (held == null) { p.sendMessage(P + "Hold an elytra in your main hand, or wear one."); return true; }
        if (wings.tier(held.item()) == 0) {
            wings.apply(held.item(), WingsTiers.MIN, p.getUniqueId(), false);
            held.put(p);
        }
        String sub = a.length == 0 ? "info" : a[0].toLowerCase(Locale.ROOT);
        WingsPayment.Currency cur = WingsPayment.parse(a.length > 1 ? a[1] : null);
        switch (sub) {
            case "upgrade" -> upgrade(p, held, cur);
            case "repair" -> repair(p, held, cur);
            default -> info(p, held);
        }
        return true;
    }

    // ── info ─────────────────────────────────────────────────────────────────

    private void info(Player p, Held held) {
        ItemStack it = held.item();
        int tier = wings.tier(it);
        int[] dur = wings.durability(it);
        int left = dur[1] - dur[0];
        p.sendMessage(P + "Elytra " + ChatColor.AQUA + "tier " + WingsTiers.roman(tier) + ChatColor.WHITE
                + ": " + left + "/" + dur[1] + " durability" + ChatColor.GRAY + " (1 wizbuck = 1 vote point)");
        int up = WingsTiers.upgradeCost(tier);
        if (up > 0) {
            p.spigot().sendMessage(buttons("Upgrade to " + WingsTiers.roman(tier + 1) + " ("
                    + WingsTiers.maxDurability(tier + 1) + "): " + up, "upgrade"));
        } else {
            p.sendMessage(ChatColor.GRAY + " Top tier reached.");
        }
        int fix = WingsTiers.repairCost(dur[0]);
        if (fix > 0) p.spigot().sendMessage(buttons("Repair to 100%: " + fix, "repair"));
        else p.sendMessage(ChatColor.GRAY + " Fully repaired.");
    }

    private TextComponent buttons(String text, String action) {
        TextComponent line = new TextComponent(ChatColor.GRAY + " " + text + " ");
        line.addExtra(button("[wizbucks]", "/wings " + action + " wizbucks", ChatColor.GOLD));
        line.addExtra(new TextComponent(" "));
        line.addExtra(button("[vote points]", "/wings " + action + " points", ChatColor.GREEN));
        return line;
    }

    private TextComponent button(String label, String command, ChatColor color) {
        TextComponent b = new TextComponent(color + label);
        b.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command));
        b.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new Text(command)));
        return b;
    }

    // ── buying ───────────────────────────────────────────────────────────────

    private void upgrade(Player p, Held held, WingsPayment.Currency cur) {
        int tier = wings.tier(held.item());
        int cost = WingsTiers.upgradeCost(tier);
        if (cost < 0) { p.sendMessage(P + "These wings are already tier V."); return; }
        buy(p, held, cur, cost, tier, tier + 1, false, "wings:upgrade:" + WingsTiers.roman(tier + 1));
    }

    private void repair(Player p, Held held, WingsPayment.Currency cur) {
        int tier = wings.tier(held.item());
        int damage = wings.durability(held.item())[0];
        int cost = WingsTiers.repairCost(damage);
        if (cost == 0) { p.sendMessage(P + "These wings are already at 100%."); return; }
        buy(p, held, cur, cost, tier, tier, true, "wings:repair");
    }

    /** Charges, then applies to the same pair if it is still in the same slot at the same tier; else refunds. */
    private void buy(Player p, Held held, WingsPayment.Currency cur, int cost, int fromTier, int toTier,
                     boolean repair, String reason) {
        UUID id = p.getUniqueId();
        String unit = cur == WingsPayment.Currency.POINTS ? "vote points" : "wizbucks";
        WingsPayment.charge(id, cur, cost, reason).whenComplete((charge, err) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (err != null || charge == null || !charge.ok()) {
                p.sendMessage(P + ChatColor.RED + (charge != null && charge.error() != null ? charge.error() : "Payment failed."));
                return;
            }
            Held now = p.isOnline() ? heldIn(p, held.slot()) : null;
            if (now == null || wings.tier(now.item()) != fromTier) {
                WingsPayment.refund(id, cur, cost, reason + ":refund");
                if (p.isOnline()) p.sendMessage(P + ChatColor.RED + "The wings moved before the payment finished; refunded " + cost + " " + unit + ".");
                logger.warning("Wings: refunded " + cost + " " + unit + " to " + p.getName() + " (" + reason + "), pair moved");
                return;
            }
            wings.apply(now.item(), toTier, id, repair);
            now.put(p);
            int[] dur = wings.durability(now.item());
            p.sendMessage(P + ChatColor.GREEN + (repair ? "Repaired" : "Upgraded to tier " + WingsTiers.roman(toTier))
                    + ChatColor.WHITE + ": " + (dur[1] - dur[0]) + "/" + dur[1] + " durability, " + cost + " " + unit + " spent.");
            logger.info("Wings: " + p.getName() + " " + reason + " for " + cost + " " + unit);
        }));
    }

    // ── admin ────────────────────────────────────────────────────────────────

    private void setTier(CommandSender s, String[] a) {
        if (!s.hasPermission(PERM_ADMIN)) { s.sendMessage(P + ChatColor.RED + "Admins only."); return; }
        if (a.length < 3) { s.sendMessage(P + "Usage: /wings settier <player> <1-5>"); return; }
        Player target = Bukkit.getPlayerExact(a[1]);
        if (target == null) { s.sendMessage(P + "Player " + a[1] + " is not online."); return; }
        int tier;
        try { tier = WingsTiers.clamp(Integer.parseInt(a[2])); } catch (NumberFormatException e) { s.sendMessage(P + "Tier is 1-5."); return; }
        Held held = held(target);
        if (held == null) { s.sendMessage(P + target.getName() + " holds or wears no elytra."); return; }
        wings.apply(held.item(), tier, target.getUniqueId(), false);
        held.put(target);
        s.sendMessage(P + target.getName() + "'s elytra is now tier " + WingsTiers.roman(tier) + ".");
    }

    // ── finding the pair ─────────────────────────────────────────────────────

    /** An elytra in a slot: main hand first, then the chest slot. */
    private record Held(EquipmentSlot slot, ItemStack item) {
        void put(Player p) {
            if (slot == EquipmentSlot.HAND) p.getInventory().setItemInMainHand(item);
            else p.getInventory().setChestplate(item);
        }
    }

    private Held held(Player p) {
        Held h = heldIn(p, EquipmentSlot.HAND);
        return h != null ? h : heldIn(p, EquipmentSlot.CHEST);
    }

    private Held heldIn(Player p, EquipmentSlot slot) {
        ItemStack it = slot == EquipmentSlot.HAND ? p.getInventory().getItemInMainHand() : p.getInventory().getChestplate();
        return WingsItem.isElytra(it) ? new Held(slot, it) : null;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            for (String o : new String[]{"upgrade", "repair", "settier"}) {
                if (o.equals("settier") && !s.hasPermission(PERM_ADMIN)) continue;
                if (o.startsWith(a[0].toLowerCase(Locale.ROOT))) out.add(o);
            }
        } else if (a.length == 2 && (a[0].equalsIgnoreCase("upgrade") || a[0].equalsIgnoreCase("repair"))) {
            for (String o : new String[]{"wizbucks", "points"}) if (o.startsWith(a[1].toLowerCase(Locale.ROOT))) out.add(o);
        }
        return out;
    }
}
