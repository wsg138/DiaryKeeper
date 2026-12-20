package com.p2wn.diary.listeners;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.WrittenBookContent;
import io.papermc.paper.text.Filtered;
import java.util.ArrayList;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Event.Result;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.LecternInventory;

/** Render a private view only. Never edit the book in the inventory or lectern. */
public final class ReaderBookListener implements Listener {
    // Air clicks can have block use denied even when item use is allowed.
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onUse(PlayerInteractEvent event) {
        if (event.getMaterial() != Material.WRITTEN_BOOK || event.useItemInHand() == Result.DENY) return;
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK) {
            // Preserve block interactions, especially placing a book on a lectern.
            if (event.getClickedBlock() == null || event.getClickedBlock().getType() == Material.LECTERN) return;
            if (event.useInteractedBlock() != Result.DENY && !event.getPlayer().isSneaking()
                    && event.getClickedBlock().getType().isInteractable()) return;
        } else if (event.getAction() != Action.RIGHT_CLICK_AIR) return;
        if (open(event.getPlayer(), event.getItem())) event.setUseItemInHand(Result.DENY);
    }

    // Keep normal lectern controls (take book, shared page and redstone) on a regular click.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onLectern(InventoryOpenEvent event) {
        if (event.getInventory() instanceof LecternInventory lectern
                && event.getPlayer() instanceof Player reader && reader.isSneaking()
                && open(reader, lectern.getBook())) {
            event.setCancelled(true);
        }
    }

    private static boolean open(Player reader, ItemStack book) {
        if (book == null || book.getType() != Material.WRITTEN_BOOK) return false;
        var content = book.getData(DataComponentTypes.WRITTEN_BOOK_CONTENT);
        if (content == null) return false;
        var rendered = renderBook(content, reader.getName());
        if (rendered == content) return false;
        ItemStack view = book.clone();
        view.setData(DataComponentTypes.WRITTEN_BOOK_CONTENT, rendered);
        reader.openBook(view);
        return true;
    }

    static WrittenBookContent renderBook(WrittenBookContent content, String name) {
        var pages = content.pages();
        ArrayList<Filtered<? extends ComponentLike>> changed = null;
        for (int i = 0; i < pages.size(); i++) {
            var page = pages.get(i);
            var raw = render(page.raw(), name);
            var filtered = page.filtered() == null ? null : render(page.filtered(), name);
            if (raw.equals(page.raw()) && java.util.Objects.equals(filtered, page.filtered())) continue;
            if (changed == null) changed = new ArrayList<>(pages);
            changed.set(i, Filtered.of(raw, filtered));
        }
        if (changed == null) return content;
        return WrittenBookContent.writtenBookContent(content.title(), content.author())
                .generation(content.generation()).resolved(content.resolved())
                .addFilteredPages(changed).build();
    }

    static Component render(Component page, String name) {
        return page.replaceText(builder -> builder.matchLiteral("{reader}").replacement(Component.text(name)));
    }
}
