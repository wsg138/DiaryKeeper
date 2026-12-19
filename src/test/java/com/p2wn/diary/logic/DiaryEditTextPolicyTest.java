package com.p2wn.diary.logic;

import com.p2wn.diary.config.ConfigManager;
import com.p2wn.diary.events.DiaryFilledEvent;
import com.p2wn.diary.item.DiaryItem;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.*;

final class DiaryEditTextPolicyTest {
    private static final String SMART = "I\u2019m home\u2026 caf\u00E9 \u65E5\u672C\u8A9E \uD83D\uDCD6";

    private final ConfigManager config = mock(ConfigManager.class);
    private final DiaryItem diaryItem = mock(DiaryItem.class);
    private final DiaryService service = new DiaryService(mock(Plugin.class), config, null, diaryItem, null, null);
    private final PlayerEditBookEvent event = mock(PlayerEditBookEvent.class);
    private final Player player = mock(Player.class);
    private final ItemStack item = mock(ItemStack.class);
    private final BookMeta meta = mock(BookMeta.class);
    private final YamlConfiguration settings = new YamlConfiguration();

    DiaryEditTextPolicyTest() {
        UUID owner = UUID.randomUUID();
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(config.cfg()).thenReturn(settings);
        when(config.msg(anyString())).thenAnswer(call -> call.getArgument(0));
        when(event.getPlayer()).thenReturn(player);
        when(event.getNewBookMeta()).thenReturn(meta);
        when(player.getInventory()).thenReturn(inventory);
        when(player.getUniqueId()).thenReturn(owner);
        when(inventory.getItem(0)).thenReturn(item);
        when(diaryItem.isDiary(item)).thenReturn(true);
        when(diaryItem.getOwner(item)).thenReturn(owner);
        when(item.clone()).thenReturn(item);
        when(meta.clone()).thenReturn(meta);
        when(meta.getPages()).thenReturn(List.of("Plain period.", SMART));
    }

    @Test
    void missingSwitchAcceptsUnicodeAndDoesNotRewritePages() {
        acceptAndCheckPages();
    }

    @Test
    void explicitOffAcceptsUnicodeWithoutChangingItsCharacters() {
        settings.set("ascii-only-editing", false);
        acceptAndCheckPages();
    }

    @Test
    void strictModeRejectsUnicodeOnLaterPage() {
        settings.set("ascii-only-editing", true);
        assertRejected("ascii-only");
    }

    @Test
    void strictModeStillAcceptsAnOrdinaryPeriod() {
        settings.set("ascii-only-editing", true);
        when(meta.getPages()).thenReturn(List.of("I'm home."));
        acceptAndCheckPages();
    }

    @Test
    void offStillRejectsInvalidText() {
        when(meta.getPages()).thenReturn(List.of("Not\u001Fvalid"));
        assertRejected("invalid-book-text");
    }

    @Test
    void nonOwnerCannotEditAndSigningRemainsBlocked() {
        when(diaryItem.getOwner(item)).thenReturn(UUID.randomUUID());
        assertRejected("non-owner-edit");
        when(event.isSigning()).thenReturn(true);
        assertTrue(service.handleEdit(event));
        verify(player).sendMessage("signing-disabled");
    }

    private void acceptAndCheckPages() {
        PluginManager manager = mock(PluginManager.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            assertTrue(service.handleEdit(event));
        }
        verify(event, never()).setCancelled(true);
        verify(event, never()).setNewBookMeta(isA(BookMeta.class));
        ArgumentCaptor<DiaryFilledEvent> fired = ArgumentCaptor.forClass(DiaryFilledEvent.class);
        verify(manager).callEvent(fired.capture());
        assertEquals(meta.getPages(), fired.getValue().getNewMeta().getPages());
    }

    private void assertRejected(String message) {
        assertTrue(service.handleEdit(event));
        verify(event).setCancelled(true);
        verify(player).sendMessage(message);
    }
}
