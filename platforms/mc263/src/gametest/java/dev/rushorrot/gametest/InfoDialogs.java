package dev.rushorrot.gametest;

import dev.rushorrot.lobby.workshop.Toolkit;
import dev.rushorrot.record.DeskScreens;
import io.netty.buffer.Unpooled;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.CustomAll;
import net.minecraft.server.dialog.input.BooleanInput;
import net.minecraft.server.dialog.input.SingleOptionInput;
import net.minecraft.server.dialog.input.TextInput;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;

/**
 * The lobby info dialog as a vanilla client drives it: a page is read from the packets the client received, and a
 * button is pressed by sending its action with every input of the page, each holding what it showed unless the test
 * typed something else into it.
 */
final class InfoDialogs {
    private InfoDialogs() {}

    /** Right-clicks the air with the tool in hotbar {@code slot}. */
    static void use(ServerPlayer player, int slot) {
        player.getInventory().setSelectedSlot(slot);
        Toolkit.useItem(player, InteractionHand.MAIN_HAND);
    }

    static Optional<MultiActionDialog> showing(HumanEntryGameTest.Fixture.Peer peer) { return DeskScreens.showing(peer.client.packets()); }

    /** The page on screen as words (title, body, button labels); empty when no dialog is. */
    static String page(HumanEntryGameTest.Fixture.Peer peer) { return DeskScreens.page(peer.client.packets()); }

    /** What the box {@code key} of the page on screen holds. */
    static String box(HumanEntryGameTest.Fixture.Peer peer, String key) {
        return showing(peer).orElseThrow().common().inputs().stream().filter(i -> i.key().equals(key)).findFirst()
                .map(i -> ((TextInput) i.control()).initial()).orElseThrow(() -> new AssertionError("No box " + key + " on " + page(peer)));
    }

    /** The item the page on screen shows as the pack's icon. */
    static net.minecraft.world.item.ItemStack icon(HumanEntryGameTest.Fixture.Peer peer) {
        return showing(peer).orElseThrow().common().body().stream().filter(net.minecraft.server.dialog.body.ItemBody.class::isInstance)
                .map(body -> ((net.minecraft.server.dialog.body.ItemBody) body).item().create()).findFirst().orElseThrow(() -> new AssertionError("No icon on " + page(peer)));
    }

    /** Presses the button labelled {@code label} (the exit button included) with {@code typed} in the boxes it names. */
    static void press(GameTestHelper test, HumanEntryGameTest.Fixture.Peer peer, String label, Map<String, Object> typed) {
        var dialog = showing(peer).orElseThrow(() -> new AssertionError("No dialog on screen to press " + label));
        // A page the codec refuses (a value longer than its box) never reaches a real client.
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), test.getLevel().registryAccess());
        try {
            ClientboundShowDialogPacket.STREAM_CODEC.encode(bytes, new ClientboundShowDialogPacket(Holder.direct(dialog)));
            test.assertValueEqual(ClientboundShowDialogPacket.STREAM_CODEC.decode(bytes).dialog().value(), dialog, "The page decodes as sent");
        } finally { bytes.release(); }
        var button = Stream.concat(dialog.actions().stream(), dialog.exitAction().stream())
                .filter(b -> b.button().label().getString().equals(label)).findFirst()
                .orElseThrow(() -> new AssertionError("Expected dialog button: " + label + " in " + DeskScreens.text(dialog)));
        var values = new CompoundTag();
        for (var input : dialog.common().inputs()) {
            var value = typed.get(input.key());
            switch (input.control()) {
                case TextInput text -> values.putString(input.key(), value != null ? (String) value : text.initial());
                case BooleanInput flag -> values.putBoolean(input.key(), value != null ? (Boolean) value : flag.initial());
                case SingleOptionInput option -> values.putString(input.key(), value != null ? (String) value
                        : option.initial().map(SingleOptionInput.Entry::id).orElse(option.entries().getFirst().id()));
                default -> { }
            }
        }
        for (var key : typed.keySet())
            test.assertTrue(values.contains(key), "The page has a box " + key + ": " + DeskScreens.text(dialog));
        var action = (CustomAll) button.action().orElseThrow();
        peer.player.connection.handleCustomClickAction(new ServerboundCustomClickActionPacket(action.id(), Optional.of(values)));
    }
}
