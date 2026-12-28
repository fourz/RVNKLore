package org.fourz.RVNKLore.command;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.fourz.RVNKLore.data.model.CollectionReward.RewardType;
import org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressTracker;
import org.fourz.RVNKLore.lore.item.collection.progress.CollectionProgressTracker.ProgressView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** #2870: /lore collection progress, the command the player guide promised. */
class LoreCollectionProgressSubCommandTest {

    private static final UUID P = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID HELD = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private CollectionProgressTracker tracker;
    private Player wizard;
    private LoreCollectionProgressSubCommand cmd;

    @BeforeEach
    void setUp() {
        tracker = mock(CollectionProgressTracker.class);
        wizard = mock(Player.class);
        when(wizard.getUniqueId()).thenReturn(P);
        when(wizard.getName()).thenReturn("wizardofire");
        when(tracker.view(eq(P), any())).thenReturn(CompletableFuture.completedFuture(List.of(
                new ProgressView("relics", "Relics", 3, 3, true, false, true),
                new ProgressView("maps", "Maps", 1, 4, false, false, false),
                new ProgressView("secret", "Secret", 0, 2, false, true, false))));
        cmd = new LoreCollectionProgressSubCommand(() -> tracker,
                name -> name.equalsIgnoreCase("wizardofire") ? wizard : null,
                p -> Set.of(HELD), Runnable::run);
    }

    private static List<String> plain(CommandSender sender, int times) {
        ArgumentCaptor<String> cap = ArgumentCaptor.forClass(String.class);
        verify(sender, times(times)).sendMessage(cap.capture());
        return cap.getAllValues().stream().map(ChatColor::stripColor).toList();
    }

    @Test
    void consoleNamesAnOnlinePlayerAndTheirHeldItemsAreRecorded() {
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        assertTrue(cmd.execute(console, new String[] {"wizardofire"}));
        verify(tracker).view(P, Set.of(HELD));
        List<String> lines = plain(console, 5);
        assertEquals("===== Collections: wizardofire =====", lines.get(0));
        assertTrue(lines.get(1).contains("Relics [relics] 3/3 complete - rewards waiting: /lore collection claim relics"), lines.get(1));
        assertTrue(lines.get(2).contains("Maps [maps] 1/4 (25%)"), lines.get(2));
        assertTrue(lines.get(3).contains("Secret [secret] locked"), lines.get(3));
        assertEquals("Complete: 1/3. Details: /lore collection view <id>", lines.get(4));
    }

    @Test
    void aPlayerSeesTheirOwnProgress() {
        assertTrue(cmd.execute(wizard, new String[0]));
        verify(tracker).view(P, Set.of(HELD));
    }

    @Test
    void consoleWithoutAPlayerGetsUsage() {
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        cmd.execute(console, new String[0]);
        assertTrue(plain(console, 1).get(0).startsWith("Usage: /lore collection progress"));
        verifyNoInteractions(tracker);
    }

    @Test
    void aPlayerCannotViewSomeoneElseWithoutPermission() {
        Player other = mock(Player.class);
        when(other.getName()).thenReturn("Shad0melt");
        cmd.execute(other, new String[] {"wizardofire"});
        assertTrue(plain(other, 1).get(0).contains("only view your own"));
        verifyNoInteractions(tracker);
    }

    @Test
    void anOfflinePlayerByUuidIsReadWithoutAScan() {
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        cmd.execute(console, new String[] {P.toString()});
        verify(tracker).view(P, Set.of());
    }

    @Test
    void anUnknownNameIsReported() {
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        cmd.execute(console, new String[] {"nobody"});
        assertTrue(plain(console, 1).get(0).contains("Player not online: nobody"));
    }

    @Test
    void noCollectionsSaysSo() {
        when(tracker.view(eq(P), any())).thenReturn(CompletableFuture.completedFuture(List.of()));
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        cmd.execute(console, new String[] {"wizardofire"});
        assertEquals("No collections with lore items yet.", plain(console, 2).get(1));
    }

    // ---- reward add short values ----

    @Test
    void rewardShortValuesBecomeJson() {
        assertEquals("{\"amount\":250.0}", LoreCollectionRewardSubCommand.toJson(RewardType.CURRENCY, "250", s -> null));
        assertEquals("{\"material\":\"DIAMOND\",\"quantity\":3}", LoreCollectionRewardSubCommand.toJson(RewardType.ITEM, "diamond 3", s -> null));
        assertEquals("{\"title\":\"The Archivist\"}", LoreCollectionRewardSubCommand.toJson(RewardType.TITLE, "The Archivist", s -> null));
        assertEquals("{\"achievementId\":\"relic_hunter\",\"name\":\"Relic Hunter\"}",
                LoreCollectionRewardSubCommand.toJson(RewardType.ACHIEVEMENT, "relic_hunter Relic Hunter", s -> null));
        assertEquals("{\"collectionId\":\"part_two\"}", LoreCollectionRewardSubCommand.toJson(RewardType.COLLECTION_UNLOCK, "Part_Two", s -> null));
        assertEquals("{\"command\":\"say {player} did it\"}", LoreCollectionRewardSubCommand.toJson(RewardType.COMMAND, "/say {player} did it", s -> null));
        assertEquals("{\"entryId\":\"abc\"}", LoreCollectionRewardSubCommand.toJson(RewardType.LORE_ITEM, "Old Map", s -> "abc"));
        assertNull(LoreCollectionRewardSubCommand.toJson(RewardType.LORE_ITEM, "Missing", s -> null));
        assertNull(LoreCollectionRewardSubCommand.toJson(RewardType.CURRENCY, "lots", s -> null));
        assertEquals("{\"amount\":5}", LoreCollectionRewardSubCommand.toJson(RewardType.CURRENCY, "{\"amount\":5}", s -> null));
        assertEquals(RewardType.CURRENCY, LoreCollectionRewardSubCommand.parseType("money"));
        assertNull(LoreCollectionRewardSubCommand.parseType("gold"));
    }
}
