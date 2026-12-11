package dev.rushorrot.dialog;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.CustomAll;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.server.level.ServerPlayer;

/**
 * One answer per shown dialog, for dialogs that stay open after a click ({@code DialogAction.NONE}). Such a dialog has
 * no waiting screen to stop a second click, so a quick double click on "give a totem" would otherwise give two.
 *
 * <p>{@link #stamp} gives the dialog about to be shown a fresh number and writes it into every button of the prefix
 * ({@code prefix/rest} becomes {@code prefix/<n>/rest}). {@link #accept} takes only the first click carrying the number
 * of the dialog this player was shown last; any later click of that dialog, and every click of an older one, is dropped.
 * Builders stay pure: they write plain paths, and stamping happens as the dialog is sent. Server thread only.
 */
public final class DialogStamps {
    /** The path every stamped dialog answers whatever its number, so a dialog whose answer never came still closes. */
    public static final String CLOSE = "close";
    private final String prefix;
    private final Map<UUID, Shown> shown = new HashMap<>();
    private long next;

    private record Shown(Object connection, long number, boolean answered) {}

    public DialogStamps(String prefix) { this.prefix = prefix; }

    /** {@code dialog} with this player's next number in its buttons; the dialogs shown before it stop answering. */
    public MultiActionDialog stamp(ServerPlayer player, MultiActionDialog dialog) {
        return stamp(player.getUUID(), player.connection, dialog);
    }

    /** {@link #stamp(ServerPlayer, MultiActionDialog)} for a viewer and the connection the dialog goes to. */
    MultiActionDialog stamp(UUID viewer, Object connection, MultiActionDialog dialog) {
        long number = ++next;
        shown.put(viewer, new Shown(connection, number, false));
        return new MultiActionDialog(dialog.common(), dialog.actions().stream().map(b -> stamp(b, number)).toList(),
                dialog.exitAction().map(b -> stamp(b, number)), dialog.columns());
    }

    /**
     * The unstamped rest of a click's path when it is the first answer to the dialog this player was shown last;
     * empty when it must be dropped. {@link #CLOSE} always passes.
     */
    public Optional<String> accept(ServerPlayer player, String path) {
        return accept(player.getUUID(), player.connection, path);
    }

    /** {@link #accept(ServerPlayer, String)} for a viewer and the connection the click came from. */
    Optional<String> accept(UUID viewer, Object connection, String path) {
        int slash = path.indexOf('/');
        String head = slash < 0 ? path : path.substring(0, slash);
        String rest = slash < 0 ? "" : path.substring(slash + 1);
        if (head.equals(CLOSE) || rest.equals(CLOSE)) return Optional.of(CLOSE);
        long number;
        try { number = Long.parseLong(head); } catch (NumberFormatException forged) { return Optional.empty(); }
        var current = shown.get(viewer);
        if (current == null || current.answered() || current.number() != number || current.connection() != connection) {
            return Optional.empty();
        }
        shown.put(viewer, new Shown(current.connection(), number, true));
        return Optional.of(rest);
    }

    /** Forgets this player's dialog: nothing it shows answers any more. */
    public void forget(ServerPlayer player) { shown.remove(player.getUUID()); }

    private ActionButton stamp(ActionButton button, long number) {
        var action = button.action().map(a -> switch (a) {
            case CustomAll custom when owned(custom.id().getNamespace(), custom.id().getPath()) ->
                    new CustomAll(DialogClicks.id(prefix, number + "/" + custom.id().getPath().substring(prefix.length() + 1)), custom.additions());
            case StaticAction(ClickEvent.Custom custom) when owned(custom.id().getNamespace(), custom.id().getPath()) ->
                    new StaticAction(new ClickEvent.Custom(DialogClicks.id(prefix, number + "/" + custom.id().getPath().substring(prefix.length() + 1)), custom.payload()));
            default -> a;
        });
        return new ActionButton(button.button(), action);
    }

    private boolean owned(String namespace, String path) {
        return DialogClicks.NAMESPACE.equals(namespace) && path.startsWith(prefix + "/");
    }
}
