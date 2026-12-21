package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.RuleBookText;
import dev.rushorrot.dialog.DialogClicks;
import dev.rushorrot.dialog.RichDialogText;
import dev.rushorrot.notice.Notices;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.level.ServerPlayer;

/**
 * The rule lectern's hunter's journal (docs/plan/规则书改版.md) as native dialogs: a contents page whose buttons open the
 * chapters, and a chapter page with its epigraph, its entries each beside its item, and buttons to the chapters either
 * side and back to the contents. The server answers every button, so the book needs no state: a click names the page.
 */
public final class RuleBook {
    public static final String ACTIONS = "rule_book";
    static final String CONTENTS = "contents", CHAPTER = "chapter/";
    private static final int WIDTH = 320, CHAPTER_BUTTON = 140, TURN_BUTTON = 90;
    private static final Style EPIGRAPH = Style.EMPTY.applyFormats(ChatFormatting.GRAY, ChatFormatting.ITALIC);

    private RuleBook() {}

    // Clicks only ever answer a book this class has shown, so registering on first use is early enough.
    static { DialogClicks.register(ACTIONS, RuleBook::clicked); }

    /** Opens the contents page, as a lectern opens its book. */
    public static void open(ServerPlayer player) { show(player, contents()); }

    private static void clicked(ServerPlayer player, String action) {
        if (action.equals(CONTENTS)) { show(player, contents()); return; }
        if (!action.startsWith(CHAPTER)) return;
        int index;
        try { index = Integer.parseInt(action.substring(CHAPTER.length())); } catch (NumberFormatException ignored) { return; }
        if (index < 0 || index >= RuleBookText.CHAPTERS.size()) return;
        show(player, chapter(index, player.registryAccess()));
    }

    private static void show(ServerPlayer player, MultiActionDialog dialog) {
        if (player.connection == null) return;
        player.connection.send(new ClientboundShowDialogPacket(Holder.direct(dialog)));
    }

    /** The title, the preface, and a button for each chapter in two columns. */
    static MultiActionDialog contents() {
        var buttons = new ArrayList<ActionButton>();
        for (int i = 0; i < RuleBookText.CHAPTERS.size(); i++) {
            buttons.add(button(heading(RuleBookText.CHAPTERS.get(i)), CHAPTER + i, CHAPTER_BUTTON));
        }
        var title = Component.literal(RuleBookText.TITLE).withStyle(ChatFormatting.BOLD);
        return dialog(title, Component.literal(RuleBookText.TITLE),
                List.of(new PlainMessage(Notices.styled(RuleBookText.PREFACE, EPIGRAPH), WIDTH)), buttons, 2);
    }

    /** Chapter {@code index}: its epigraph, then its entries with a rule between each two, then the way on. */
    static MultiActionDialog chapter(int index, HolderLookup.Provider registries) {
        var chapter = RuleBookText.CHAPTERS.get(index);
        var body = new ArrayList<DialogBody>();
        body.add(new PlainMessage(Notices.styled(chapter.epigraph(), EPIGRAPH), WIDTH));
        for (int i = 0; i < chapter.entries().size(); i++) {
            if (i > 0) body.add(RichDialogText.rule(WIDTH));
            body.add(RichDialogText.element(chapter.entries().get(i), WIDTH, registries));
        }
        var buttons = new ArrayList<ActionButton>();
        if (index > 0) buttons.add(button(Component.literal("‹ 上一章"), CHAPTER + (index - 1), TURN_BUTTON));
        buttons.add(button(Component.literal("目录"), CONTENTS, TURN_BUTTON));
        if (index < RuleBookText.CHAPTERS.size() - 1) buttons.add(button(Component.literal("下一章 ›"), CHAPTER + (index + 1), TURN_BUTTON));
        return dialog(heading(chapter).withStyle(ChatFormatting.BOLD), Component.literal(chapter.title()), body, buttons, buttons.size());
    }

    /** A chapter's title with its item before it. */
    private static MutableComponent heading(RuleBookText.Chapter chapter) {
        return Component.empty().append(RichDialogText.sprite(chapter.icon())).append(" " + chapter.title());
    }

    private static MultiActionDialog dialog(Component title, Component external, List<DialogBody> body, List<ActionButton> buttons, int columns) {
        // Every button is answered by the server with the next page, so the page stays until then (as a merchant's talk).
        var common = new CommonDialogData(title, Optional.of(external), true, false, DialogAction.NONE, body, List.of());
        return new MultiActionDialog(common, buttons, Optional.empty(), columns);
    }

    private static ActionButton button(Component label, String action, int width) {
        return new ActionButton(new CommonButtonData(label, width), Optional.of(new StaticAction(DialogClicks.click(ACTIONS, action))));
    }
}
