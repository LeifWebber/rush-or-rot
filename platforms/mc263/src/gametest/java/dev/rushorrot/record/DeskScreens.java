package dev.rushorrot.record;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.level.ServerPlayer;

/** Reads record desk dialogs the way a player does, and clicks them the way a vanilla client sends the click. */
public final class DeskScreens {
    private DeskScreens() {}

    /** The newest dialog packet a client received: a page shown, a clear, or null before any. */
    public static Packet<?> latest(List<Packet<?>> packets) {
        for (int i = packets.size() - 1; i >= 0; i--) {
            if (packets.get(i) instanceof ClientboundShowDialogPacket || packets.get(i) instanceof ClientboundClearDialogPacket) return packets.get(i);
        }
        return null;
    }

    /** How many dialog packets (pages and clears) a client has received; the clear packet is one shared instance. */
    public static long answers(List<Packet<?>> packets) {
        return packets.stream().filter(p -> p instanceof ClientboundShowDialogPacket || p instanceof ClientboundClearDialogPacket).count();
    }

    /** The dialog on screen, if the newest dialog packet shows one. */
    public static Optional<MultiActionDialog> showing(List<Packet<?>> packets) {
        return latest(packets) instanceof ClientboundShowDialogPacket shown && shown.dialog().value() instanceof MultiActionDialog dialog
                ? Optional.of(dialog) : Optional.empty();
    }

    /** The page on screen as words: title, body and button labels; empty when none is. */
    public static String page(List<Packet<?>> packets) { return showing(packets).map(DeskScreens::text).orElse(""); }

    /** A page's title, body and button labels, one per line; a head reads as nothing. */
    public static String text(MultiActionDialog dialog) {
        var out = new StringBuilder(dialog.common().title().getString()).append('\n');
        for (var body : dialog.common().body()) if (body instanceof PlainMessage message) out.append(message.contents().getString()).append('\n');
        for (var button : dialog.actions()) out.append(button.button().label().getString()).append('\n');
        // A head reads as "[name head]" in plain text.
        return out.toString().replaceAll("\\[[^\\]\n]* head]", "");
    }

    /** The desk path (after {@code records/}) of the button labelled {@code label}, the exit button included. */
    public static String path(MultiActionDialog dialog, String label) {
        var click = (ClickEvent.Custom) ((StaticAction) button(dialog, label).action().orElseThrow()).value();
        return click.id().getPath().substring(RecordDesk.ACTIONS.length() + 1);
    }

    /** Clicks the on-screen button labelled {@code label}. */
    public static void press(ServerPlayer player, List<Packet<?>> packets, String label) {
        var dialog = showing(packets).orElseThrow(() -> new AssertionError("No dialog on screen to press " + label));
        send(player, path(dialog, label));
    }

    /** Sends a desk click with any path, as a modified client could; runs on the server thread like the packet. */
    public static void send(ServerPlayer player, String path) {
        var click = (ClickEvent.Custom) dev.rushorrot.dialog.DialogClicks.click(RecordDesk.ACTIONS, path);
        player.connection.handleCustomClickAction(new ServerboundCustomClickActionPacket(click.id(), click.payload()));
    }

    private static ActionButton button(MultiActionDialog dialog, String label) {
        return Stream.concat(dialog.actions().stream(), dialog.exitAction().stream())
                .filter(b -> b.button().label().getString().equals(label)).findFirst()
                .orElseThrow(() -> new AssertionError("Expected dialog button: " + label + " in " + text(dialog)));
    }
}
