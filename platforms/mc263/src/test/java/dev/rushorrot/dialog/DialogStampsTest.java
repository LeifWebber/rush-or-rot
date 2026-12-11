package dev.rushorrot.dialog;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.CustomAll;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A dialog that stays open after a click answers each shown copy once, so a double click acts once. */
class DialogStampsTest {
    private static final UUID VIEWER = UUID.randomUUID();
    private final Object connection = new Object();
    private final DialogStamps stamps = new DialogStamps("admin");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void onlyTheFirstClickOfTheLatestDialogPasses() {
        var first = stamps.stamp(VIEWER, connection, dialog());
        String give = path(first, 0);
        assertEquals(Optional.of("do/totem-give/x"), stamps.accept(VIEWER, connection, give));
        assertEquals(Optional.empty(), stamps.accept(VIEWER, connection, give), "A double click acts once");
        var second = stamps.stamp(VIEWER, connection, dialog());
        assertEquals(Optional.empty(), stamps.accept(VIEWER, connection, give), "A replaced dialog no longer answers");
        assertEquals(Optional.of("main"), stamps.accept(VIEWER, connection, path(second, 1)));
    }

    @Test
    void closeAlwaysPassesSoAStrandedDialogStillCloses() {
        var shown = stamps.stamp(VIEWER, connection, dialog());
        stamps.accept(VIEWER, connection, path(shown, 0));
        String close = ((CustomAll) shown.exitAction().orElseThrow().action().orElseThrow()).id().getPath().substring("admin/".length());
        assertEquals(Optional.of(DialogStamps.CLOSE), stamps.accept(VIEWER, connection, close));
    }

    @Test
    void anotherConnectionOrAForgedNumberIsDropped() {
        var shown = stamps.stamp(VIEWER, connection, dialog());
        assertEquals(Optional.empty(), stamps.accept(VIEWER, new Object(), path(shown, 0)), "A reconnected client starts afresh");
        assertEquals(Optional.empty(), stamps.accept(VIEWER, connection, "999/main"));
        assertEquals(Optional.empty(), stamps.accept(VIEWER, connection, "main"));
        assertEquals(Optional.empty(), stamps.accept(UUID.randomUUID(), connection, path(shown, 0)));
    }

    @Test
    void stampingKeepsEverythingButThePath() {
        var plain = dialog();
        var shown = stamps.stamp(VIEWER, connection, plain);
        assertEquals(plain.common(), shown.common());
        assertEquals(plain.columns(), shown.columns());
        assertEquals(plain.actions().get(0).button(), shown.actions().get(0).button());
        assertTrue(path(shown, 0).matches("[0-9]+/do/totem-give/x"), path(shown, 0));
    }

    private static String path(MultiActionDialog dialog, int index) {
        var id = ((CustomAll) dialog.actions().get(index).action().orElseThrow()).id();
        return id.getPath().substring("admin/".length());
    }

    private static MultiActionDialog dialog() {
        var common = new CommonDialogData(Component.literal("t"), Optional.empty(), true, false, DialogAction.NONE, List.of(), List.of());
        return new MultiActionDialog(common, List.of(button("give", "do/totem-give/x"), button("refresh", "main")),
                Optional.of(button("close", DialogStamps.CLOSE)), 2);
    }

    private static ActionButton button(String label, String action) {
        return new ActionButton(new CommonButtonData(Component.literal(label), 100),
                Optional.of(new CustomAll(DialogClicks.id("admin", action), Optional.empty())));
    }
}
