package dev.hardrush.lobby.workshop;

import dev.hardrush.book.BookReader;
import dev.hardrush.core.lobby.workshop.WorkshopManualText;
import java.util.ArrayList;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;

/**
 * The workshop manual (design 工坊标记说明 3), titles in bold: a builder carries it in hotbar slot 1
 * ({@link Toolkit#manual}), and the toolbox opens it like the rule lectern's book, without it entering the inventory.
 */
final class WorkshopManual {
    static final String TITLE = WorkshopManualText.TITLE;
    private WorkshopManual() {}

    static void open(ServerPlayer player) { BookReader.show(player, book()); }

    /** The manual as a plain written book. */
    static ItemStack book() {
        var pages = new ArrayList<Filterable<Component>>();
        for (var page : WorkshopManualText.pages())
            pages.add(Filterable.passThrough(Component.literal(page.title()).withStyle(ChatFormatting.BOLD)
                    .append(Component.literal("\n\n" + page.body()).withStyle(style -> style.withBold(false)))));
        var book = new ItemStack(Items.WRITTEN_BOOK);
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(TITLE), "HardRush", 0, pages, true));
        return book;
    }
}
