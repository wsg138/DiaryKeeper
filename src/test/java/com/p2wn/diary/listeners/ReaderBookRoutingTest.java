package com.p2wn.diary.listeners;

import io.papermc.paper.datacomponent.item.WrittenBookContent;
import io.papermc.paper.text.Filtered;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event.Result;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReaderBookRoutingTest {
    @Test void deniedUsesWritableBooksAndBlockInteractionsRemainVanilla() {
        var listener = new ReaderBookListener();
        var event = mock(PlayerInteractEvent.class);
        var player = mock(Player.class);
        var block = mock(Block.class);
        var item = mock(ItemStack.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getItem()).thenReturn(item);
        when(event.getAction()).thenReturn(Action.RIGHT_CLICK_AIR);
        when(event.getMaterial()).thenReturn(Material.WRITABLE_BOOK);
        listener.onUse(event);
        when(event.getMaterial()).thenReturn(Material.WRITTEN_BOOK);
        when(event.useItemInHand()).thenReturn(Result.DENY);
        listener.onUse(event);
        when(event.useItemInHand()).thenReturn(Result.DEFAULT);
        when(event.getAction()).thenReturn(Action.LEFT_CLICK_AIR);
        listener.onUse(event);
        when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(event.getClickedBlock()).thenReturn(block);
        when(block.getType()).thenReturn(Material.LECTERN);
        listener.onUse(event);
        verifyNoInteractions(item);
        verify(event, never()).setUseItemInHand(any());
    }

    @Test void noTokenKeepsOriginalContent() {
        var book = mock(WrittenBookContent.class);
        var page = page(Component.text("Plain page"), null);
        when(book.pages()).thenReturn(List.of(page));
        assertSame(book, ReaderBookListener.renderBook(book, "Alex"));
    }

    @SuppressWarnings("unchecked")
    private static Filtered<Component> page(Component raw, Component filtered) {
        Filtered<Component> result = mock(Filtered.class);
        when(result.raw()).thenReturn(raw);
        when(result.filtered()).thenReturn(filtered);
        return result;
    }
}
