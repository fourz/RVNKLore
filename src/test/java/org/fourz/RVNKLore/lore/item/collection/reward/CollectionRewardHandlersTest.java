package org.fourz.RVNKLore.lore.item.collection.reward;

import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.fourz.RVNKLore.achievement.Achievement;
import org.fourz.RVNKLore.achievement.AchievementManager;
import org.fourz.RVNKLore.achievement.AchievementProgress;
import org.fourz.RVNKLore.achievement.AchievementType;
import org.fourz.RVNKLore.data.model.CollectionReward;
import org.fourz.RVNKLore.data.model.CollectionReward.RewardType;
import org.fourz.rvnkcore.util.log.LogManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** #2870: the money, title, custom achievement and permission reward handlers. */
class CollectionRewardHandlersTest {

    private static final UUID P = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");

    /** Stands in for Vault's Economy; public so reflection can call it. */
    public static final class FakeEconomy {
        public final List<Double> deposits = new ArrayList<>();
        public boolean ok = true;

        public Response depositPlayer(OfflinePlayer player, double amount) {
            deposits.add(amount);
            return new Response(ok);
        }
    }

    public static final class Response {
        private final boolean ok;
        Response(boolean ok) { this.ok = ok; }
        public boolean transactionSuccess() { return ok; }   // the real Vault EconomyResponse method name
    }

    private LogManager log;
    private Player player;

    @BeforeEach
    void setUp() {
        log = mock(LogManager.class);
        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(P);
        when(player.getName()).thenReturn("wizardofire");
        when(player.isOnline()).thenReturn(true);
    }

    private static CollectionReward reward(RewardType type, String json) {
        return new CollectionReward(1, "relics", type, json);
    }

    // ---- money ----

    @Test
    void moneyDepositsThroughVault() {
        FakeEconomy eco = new FakeEconomy();
        CurrencyHandler h = new CurrencyHandler(log, () -> eco);
        assertTrue(h.validateRewardData("{\"amount\":250}"));
        assertTrue(h.executeReward(player, reward(RewardType.CURRENCY, "{\"amount\":250}")));
        assertEquals(List.of(250.0), eco.deposits);
    }

    @Test
    void moneyFailsWithoutAnEconomyOrWhenVaultRefuses() {
        assertFalse(new CurrencyHandler(log, () -> null).executeReward(player, reward(RewardType.CURRENCY, "{\"amount\":5}")));
        FakeEconomy eco = new FakeEconomy();
        eco.ok = false;
        assertFalse(new CurrencyHandler(log, () -> eco).executeReward(player, reward(RewardType.CURRENCY, "{\"amount\":5}")));
        assertFalse(new CurrencyHandler(log, () -> eco).validateRewardData("{\"amount\":0}"));
    }

    @Test
    void moneyIsAnAliasOfCurrency() {
        assertEquals(RewardType.CURRENCY, RewardType.fromString("money"));
        assertEquals(RewardType.TITLE, RewardType.fromString("title"));
        assertEquals(RewardType.COLLECTION_UNLOCK, RewardType.fromString("collection_unlock"));
    }

    // ---- achievements ----

    private AchievementManager manager(boolean alreadyHas) {
        AchievementManager am = mock(AchievementManager.class);
        List<Achievement> registered = new ArrayList<>();
        when(am.getAchievement(anyString())).thenAnswer(inv -> registered.stream()
                .filter(a -> a.getId().equals(inv.getArgument(0))).findFirst());
        doAnswer(inv -> registered.add(inv.getArgument(0))).when(am).registerAchievement(any());
        when(am.getProgress(eq(P), anyString())).thenAnswer(inv -> {
            AchievementProgress p = new AchievementProgress(P, inv.getArgument(1), 1);
            if (alreadyHas) p.setProgress(1);
            return p;
        });
        when(am.grantAchievement(eq(player), anyString())).thenReturn(true);
        return am;
    }

    @Test
    void customAchievementIsRegisteredFromTheRewardAndGranted() {
        AchievementManager am = manager(false);
        AchievementRewardHandler h = new AchievementRewardHandler(() -> am, log);
        CollectionReward r = reward(RewardType.ACHIEVEMENT, "{\"achievementId\":\"relic_hunter\",\"name\":\"Relic Hunter\",\"points\":25}");
        assertTrue(h.executeReward(player, r));
        ArgumentCaptor<Achievement> cap = ArgumentCaptor.forClass(Achievement.class);
        verify(am).registerAchievement(cap.capture());
        assertEquals("relic_hunter", cap.getValue().getId());
        assertEquals("Relic Hunter", cap.getValue().getName());
        assertEquals(25, cap.getValue().getPoints());
        assertEquals(AchievementType.CUSTOM, cap.getValue().getType());
        verify(am).grantAchievement(player, "relic_hunter");
    }

    @Test
    void anUnknownAchievementWithoutADefinitionFails() {
        AchievementManager am = manager(false);
        assertFalse(new AchievementRewardHandler(() -> am, log)
                .executeReward(player, reward(RewardType.ACHIEVEMENT, "{\"achievementId\":\"nope\"}")));
        verify(am, never()).grantAchievement(any(), anyString());
    }

    @Test
    void anAchievementThePlayerHasCountsAsPaid() {
        AchievementManager am = manager(true);
        when(am.getAchievement("first_collection")).thenReturn(Optional.of(
                new Achievement.Builder("first_collection", "Collector", AchievementType.COLLECTION_COMPLETE).build()));
        assertTrue(new AchievementRewardHandler(() -> am, log)
                .executeReward(player, reward(RewardType.ACHIEVEMENT, "{\"achievementId\":\"first_collection\"}")));
        verify(am, never()).grantAchievement(any(), anyString());
    }

    @Test
    void achievementsDisabledMeansNoPayout() {
        assertFalse(new AchievementRewardHandler(() -> null, log)
                .executeReward(player, reward(RewardType.ACHIEVEMENT, "{\"achievementId\":\"x\",\"name\":\"X\"}")));
    }

    // ---- title ----

    @Test
    void titleBecomesABadgeAndGrantsItsPermission() {
        AchievementManager am = manager(false);
        List<String> nodes = new ArrayList<>();
        TitleRewardHandler h = new TitleRewardHandler(() -> am, (p, node) -> nodes.add(node), log);
        CollectionReward r = reward(RewardType.TITLE, "{\"title\":\"The Archivist\",\"permission\":\"rvnklore.title.archivist\"}");
        assertTrue(h.validateRewardData(r.getRewardData()));
        assertTrue(h.executeReward(player, r));
        verify(am).grantAchievement(player, "title_the_archivist");
        assertEquals(List.of("rvnklore.title.archivist"), nodes);
        assertEquals("The Archivist", CollectionAchievements.definition(r).getCriterion("title"));
    }

    @Test
    void titleWithoutPermissionGrantsOnlyTheBadge() {
        AchievementManager am = manager(false);
        List<String> nodes = new ArrayList<>();
        assertTrue(new TitleRewardHandler(() -> am, (p, n) -> nodes.add(n), log)
                .executeReward(player, reward(RewardType.TITLE, "{\"title\":\"Relic Keeper\"}")));
        assertTrue(nodes.isEmpty());
        assertFalse(new TitleRewardHandler(() -> am, (p, n) -> true, log).validateRewardData("{\"title\":\" \"}"));
        assertFalse(new TitleRewardHandler(() -> am, (p, n) -> true, log)
                .validateRewardData("{\"title\":\"X\",\"permission\":\"bad node; op me\"}"));
    }

    @Test
    void titleIdsAreSlugsWithinTheColumnWidth() {
        assertEquals("title_the_archivist", CollectionAchievements.titleId("The Archivist!"));
        assertTrue(CollectionAchievements.titleId("x".repeat(200)).length() <= 50);
    }

    // ---- permission ----

    @Test
    void permissionUsesTheLuckPermsCommand() {
        PluginManager pm = mock(PluginManager.class);
        when(pm.getPlugin("LuckPerms")).thenReturn(mock(Plugin.class));
        List<String> cmds = new ArrayList<>();
        PermissionHandler h = new PermissionHandler(log, pm, cmd -> cmds.add(cmd));
        assertTrue(h.executeReward(player, reward(RewardType.PERMISSION, "{\"permission\":\"rvnk.vip\"}")));
        assertTrue(h.executeReward(player, reward(RewardType.PERMISSION, "{\"permission\":\"rvnk.vip\",\"duration_days\":7}")));
        assertEquals(List.of("lp user " + P + " permission set rvnk.vip true",
                "lp user " + P + " permission settemp rvnk.vip true 7d"), cmds);
    }

    @Test
    void permissionRefusesANodeThatCouldInjectACommand() {
        PluginManager pm = mock(PluginManager.class);
        when(pm.getPlugin("LuckPerms")).thenReturn(mock(Plugin.class));
        List<String> cmds = new ArrayList<>();
        PermissionHandler h = new PermissionHandler(log, pm, cmd -> cmds.add(cmd));
        assertFalse(h.validateRewardData("{\"permission\":\"a b\"}"));
        assertFalse(h.executeReward(player, reward(RewardType.PERMISSION, "{\"permission\":\"x true\\nop me\"}")));
        assertTrue(cmds.isEmpty());
    }
}
