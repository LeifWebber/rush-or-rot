package dev.rushorrot.book;

import net.minecraft.network.protocol.game.ClientboundOpenBookPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

/** Opens an existing generated book even when lobby inventory clicks are sealed, or shows one that is nowhere. */
public final class BookReader {
    private BookReader() {}

    /**
     * Opens {@code book} as a lectern would, without it ever entering the inventory: the client is shown it in the
     * selected slot just long enough to open it (vanilla {@code ClientPacketListener.handleOpenBook} copies the held
     * book's pages when the packet arrives), then the real item is restored on the client.
     */
    public static void show(ServerPlayer player, ItemStack book) {
        if (player.connection == null) return;
        int slot = player.getInventory().getSelectedSlot();
        player.closeContainer();
        player.connection.send(new ClientboundSetPlayerInventoryPacket(slot, book));
        player.connection.send(new ClientboundOpenBookPacket(InteractionHand.MAIN_HAND));
        player.connection.send(new ClientboundSetPlayerInventoryPacket(slot, player.getInventory().getItem(slot).copy()));
    }
    public static boolean open(ServerPlayer player, int slot) {
        if (!player.level().getServer().isSameThread()) throw new IllegalStateException("Book reading requires the server thread");
        var inventory = player.getInventory();
        if (slot == -1) {
            // Without a slot, the history book in the highest main slot.
            for (int candidate = 35; candidate >= 0; candidate--) {
                if (WrittenBookPort.isHistoryBook(inventory.getItem(candidate))) { slot = candidate; break; }
            }
        }
        if (slot < 0 || slot >= 36 || !WrittenBookPort.isHistoryBook(inventory.getItem(slot))) return false;
        int selected = inventory.getSelectedSlot();
        if (slot != selected) {
            var book = inventory.getItem(slot);
            var held = inventory.getItem(selected);
            inventory.setItem(slot, held);
            inventory.setItem(selected, book);
        }
        player.inventoryMenu.sendAllDataToRemote();
        player.openItemGui(inventory.getItem(selected), InteractionHand.MAIN_HAND);
        return true;
    }
}
