package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.CreditStands;
import dev.rushorrot.core.lobby.plan.PageButton;
import dev.rushorrot.core.lobby.plan.PersonPage;
import dev.rushorrot.lobby.pack.LobbyInstallation;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.NoticeDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.PlainMessage;

/**
 * What right-clicking a person stand opens (design 自定义假人 2.6, 4, 5): one vanilla dialog, its text and then its
 * person's buttons, each opening a web address or copying a text on the client, and a closing button last. Nothing
 * comes back to the server: a button acts on the client alone, through vanilla's own link confirmation.
 */
final class PersonPages {
    private PersonPages() {}

    /** The mod's name on the mod author's book and introduction. */
    static final String MOD_NAME = "怪猎速通";
    private static final int WIDTH = 250, BUTTON = 150, COLUMNS = 2;

    /**
     * A page titled {@code title} saying {@code body}, then {@code page}'s own text a blank line further down, then its
     * buttons; null when there is nothing to say at all.
     */
    static Dialog page(Component title, Component body, PersonPage page) {
        var text = Component.empty();
        boolean said = body != null && !body.getString().isEmpty();
        if (said) text.append(body);
        if (!page.text().isBlank()) {
            if (said) text.append("\n\n");
            text.append(Component.literal(page.text()));
            said = true;
        }
        var buttons = page.buttons().stream().map(PersonPages::button).filter(java.util.Objects::nonNull).toList();
        if (!said && buttons.isEmpty()) return null;
        var common = new CommonDialogData(title, Optional.of(title), true, false, DialogAction.CLOSE,
                said ? List.of(new PlainMessage(text, WIDTH)) : List.of(), List.of());
        var close = new ActionButton(new CommonButtonData(Component.literal("关闭"), BUTTON), Optional.empty());
        if (buttons.isEmpty()) return new NoticeDialog(common, close);
        return new MultiActionDialog(common, buttons, Optional.of(close), COLUMNS);
    }

    /**
     * One of a page's buttons: a web address opens in the browser once the player confirms it (vanilla's
     * {@code Screen.clickUrlAction}), the tooltip naming its site; a text is copied, the tooltip saying what. Null for
     * one no pack check would have let through, which a page read from a pack never holds.
     */
    static ActionButton button(PageButton button) {
        if (!button.valid()) return null;
        ClickEvent action;
        try {
            action = switch (button.kind()) {
                case URL -> new ClickEvent.OpenUrl(URI.create(button.value()));
                case COPY -> new ClickEvent.CopyToClipboard(button.value());
            };
        } catch (IllegalArgumentException unparsable) {
            return null;
        }
        var tooltip = switch (button.kind()) {
            case URL -> button.host();
            case COPY -> "复制：" + button.value();
        };
        return new ActionButton(new CommonButtonData(Component.literal(button.label()), Optional.of(Component.literal(tooltip)), BUTTON),
                Optional.of(new StaticAction(action)));
    }

    /**
     * The lobby's introduction (design 作者展位 3.6) with {@code who}'s own page after it: the name as its title, then
     * the version, the authors, the co-authors when there are any and the description when there is one.
     */
    static Dialog introduction(LobbyInstallation.Pack pack, Credit who) {
        var body = Component.empty().append(Component.literal("版本 v" + pack.version()).withStyle(ChatFormatting.GRAY));
        var credits = pack.credits();
        if (!credits.authors().isEmpty()) body.append("\n").append(Component.literal("作者：" + names(credits.authors())));
        if (!credits.coauthors().isEmpty()) body.append("\n").append(Component.literal("共同作者：" + names(credits.coauthors())));
        var description = pack.look().description();
        if (description != null) body.append("\n\n").append(Component.literal(description));
        return page(Component.literal(pack.name()), body, who.page());
    }

    /** The mod's introduction: its name as the title, its version and author, then the mod author's page (design 5). */
    static Dialog modIntroduction(String version) {
        MutableComponent body = Component.empty().append(Component.literal("版本 v" + version).withStyle(ChatFormatting.GRAY))
                .append("\n").append(Component.literal("模组作者：" + CreditStands.MOD_AUTHOR.name()));
        return page(Component.literal(MOD_NAME), body, CreditStands.MOD_AUTHOR.page());
    }

    private static String names(List<Credit> credits) { return String.join("、", credits.stream().map(Credit::name).toList()); }
}
