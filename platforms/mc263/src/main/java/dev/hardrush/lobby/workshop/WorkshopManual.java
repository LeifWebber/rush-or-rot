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

/** The workshop manual (design 工坊标记说明 3), opened from the toolbox like the rule lectern's book: read, never carried; titles in bold. */
final class WorkshopManual {
    private WorkshopManual() {}

    static void open(ServerPlayer player) {
        var pages = new ArrayList<Filterable<Component>>();
        for (var page : WorkshopManualText.pages())
            pages.add(Filterable.passThrough(Component.literal(page.title()).withStyle(ChatFormatting.BOLD)
                    .append(Component.literal("\n\n" + page.body()).withStyle(style -> style.withBold(false)))));
        var book = new ItemStack(Items.WRITTEN_BOOK);
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(WorkshopManualText.TITLE), "HardRush", 0, pages, true));
        BookReader.show(player, book);
    }
}
