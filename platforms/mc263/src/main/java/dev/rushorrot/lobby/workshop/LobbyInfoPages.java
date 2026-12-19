package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.PackLook;
import dev.rushorrot.core.lobby.plan.PackManifest;
import dev.rushorrot.core.lobby.plan.PersonPage;
import dev.rushorrot.dialog.DialogClicks;
import dev.rushorrot.dialog.DialogText;
import dev.rushorrot.lobby.pack.PackIcons;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.Input;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.CustomAll;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.ItemBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.dialog.input.BooleanInput;
import net.minecraft.server.dialog.input.SingleOptionInput;
import net.minecraft.server.dialog.input.TextInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;

/**
 * The lobby info dialog's pages: how a draft presents itself once published (name, icon, credits, description), and
 * the confirmation that publishes it. Pure functions of what they show, so a test encodes each page as a client
 * receives it; {@link LobbyInfoDialog} reads the state, routes the clicks and decides which page answers.
 *
 * <p>What the server says is body text in its own colours (grey notes, yellow reminders, red refusals) and labels
 * outside the boxes; only a box's content is the player's to change. Every button sends the page's inputs along.
 */
final class LobbyInfoPages {
    static final String ACTIONS = "lobby_info";
    /** The inputs' keys in the compound a click carries. */
    static final String NAME = "name", GLINT = "glint", DESCRIPTION = "description", NICKNAME = "nickname", ACCOUNT = "account", ROLE = "role";
    static final String ROLE_AUTHOR = "author", ROLE_COAUTHOR = "coauthor";
    static final int WIDTH = 300, BUTTON = 148;
    /**
     * The boxes' limits. The client counts UTF-16 units and the rules count code points, so a box takes twice the
     * rule's length and the server refuses what is really too long, saying so. The player name's box leaves room
     * for a typed {@code @}.
     */
    static final int NAME_LENGTH = PackManifest.MAX_NAME * 2, DESCRIPTION_LENGTH = PackLook.MAX_DESCRIPTION * 2,
            NICKNAME_LENGTH = PackManifest.MAX_AUTHOR_LENGTH * 2, ACCOUNT_LENGTH = Credit.MAX_ACCOUNT_LENGTH + 1;
    private static final int DESCRIPTION_HEIGHT = 96;
    /** How much of a name a button or a summary line shows. */
    private static final int SHOWN_NAME = 24, SHOWN_DESCRIPTION = 120;

    private LobbyInfoPages() {}

    /**
     * What the info page shows.
     *
     * @param name        in the name box: the draft's, or what was typed when the page comes back refused
     * @param look        the icon as saved; the shimmer and the description as in their boxes
     * @param admin       the viewer may change the credits
     * @param publishAs   the file a publish would write, as told to people; null when the viewer cannot publish now
     * @param note        why there is no publish button, or what else the viewer should know; null for nothing
     * @param warnings    checklist reminders that do not block publishing
     * @param lastFailed  the draft's last publish failed
     * @param error       why the last click was refused; null when it was not
     */
    record Info(String name, PackLook look, PackCredits credits, boolean admin, String publishAs, String note, long warnings,
                boolean lastFailed, String error) {}

    static MultiActionDialog info(Info state) {
        var lines = new ArrayList<Component>();
        if (state.error() != null) lines.add(refusal(state.error()));
        if (state.publishAs() != null) lines.add(note("发布为 ").append(value(state.publishAs())));
        if (state.note() != null) lines.add(note(state.note()));
        if (state.warnings() > 0) lines.add(reminder("另有 " + state.warnings() + " 条提醒，不影响发布，详见工具箱的验收清单"));
        if (state.lastFailed()) lines.add(refusal("上次发布失败，原因见聊天栏"));
        lines.addAll(creditLines(state.credits()));
        if (!state.admin()) lines.add(note("署名只有工坊管理员能改"));
        var inputs = List.of(
                new Input(NAME, new TextInput(WIDTH, Component.literal("大厅名"), true, clamp(state.name(), NAME_LENGTH), NAME_LENGTH, Optional.empty())),
                new Input(GLINT, new BooleanInput(Component.literal("图标带附魔光泽"), state.look().glint(), "true", "false")),
                new Input(DESCRIPTION, new TextInput(WIDTH, Component.literal("简介（写给装这个大厅的人看，最多 " + PackLook.MAX_DESCRIPTION + " 字）"), true,
                        clamp(state.look().description() == null ? "" : state.look().description(), DESCRIPTION_LENGTH), DESCRIPTION_LENGTH,
                        Optional.of(new TextInput.MultilineOptions(Optional.empty(), Optional.of(DESCRIPTION_HEIGHT))))));
        var buttons = new ArrayList<ActionButton>();
        if (state.publishAs() != null) buttons.add(button("发布…", "publish"));
        if (state.admin()) buttons.add(button("修改署名", "credits"));
        buttons.add(button("换图标", "icon"));
        buttons.add(button("不保存，关闭", "close"));
        return dialog("大厅信息", List.of(icon(state.look(), "图标：" + iconName(state.look())), text(lines)), inputs, buttons, button("保存并关闭", "save"), 2);
    }

    /** The credits, one button a person; {@code error} as on {@link Info}. */
    static MultiActionDialog credits(PackCredits credits, String error) {
        var lines = new ArrayList<Component>();
        if (error != null) lines.add(refusal(error));
        lines.add(note("点一位修改。排在前面的先展示，作者排在共同作者前面。"));
        lines.add(note("进过这份草稿的建设者会自动加进来。"));
        if (credits.isEmpty()) lines.add(reminder("现在没有署名，发布后显示为佚名"));
        var buttons = new ArrayList<ActionButton>();
        var all = credits.all();
        for (int i = 0; i < all.size(); i++)
            buttons.add(wide((i < credits.authors().size() ? "作者 · " : "共同作者 · ") + shown(all.get(i)), "person/" + i));
        if (all.size() < PackManifest.MAX_AUTHORS) buttons.add(wide("＋ 添加一位", "person/new"));
        return dialog("署名名单", List.of(text(lines)), List.of(), buttons, button("返回", "info"), 1);
    }

    /**
     * One person of the credits, or a new one.
     *
     * @param adding   a new person: no buttons to move or remove them
     * @param nickname in the nickname box
     * @param account  in the player name box
     * @param author   the role selected
     * @param page     what right-clicking their stand adds (design 自定义假人 4); null while adding
     */
    record Person(boolean adding, String nickname, String account, boolean author, PersonPage page, String error) {}

    static MultiActionDialog person(Person state) {
        var lines = new ArrayList<Component>();
        if (state.error() != null) lines.add(refusal(state.error()));
        lines.add(note("示例：昵称填 ").append(value("三葉Leaves")).append(note("，游戏 ID 填 ")).append(value("3Leaves")));
        lines.add(note("游戏 ID 留空就用默认皮肤；昵称留空就显示游戏 ID。"));
        if (state.page() != null) lines.add(note("说明页面（右键这位的展位时接在大厅介绍后面）：").append(value(StandPages.pageLine(state.page()))));
        var inputs = List.of(
                new Input(NICKNAME, new TextInput(WIDTH, Component.literal("昵称（显示给玩家看的）"), true, clamp(state.nickname(), NICKNAME_LENGTH), NICKNAME_LENGTH, Optional.empty())),
                new Input(ACCOUNT, new TextInput(WIDTH, Component.literal("游戏 ID，用于对应皮肤"), true, clamp(state.account(), ACCOUNT_LENGTH), ACCOUNT_LENGTH, Optional.empty())),
                new Input(ROLE, new SingleOptionInput(WIDTH, List.of(
                        new SingleOptionInput.Entry(ROLE_AUTHOR, Optional.of(Component.literal("作者")), state.author()),
                        new SingleOptionInput.Entry(ROLE_COAUTHOR, Optional.of(Component.literal("共同作者")), !state.author())), Component.literal("身份"), true)));
        var buttons = new ArrayList<ActionButton>();
        buttons.add(button("保存", "person-save"));
        if (!state.adding()) {
            buttons.add(button("往前挪一位", "person-forward"));
            buttons.add(button("移除这位", "person-remove"));
            buttons.add(button("说明页面…", "person-page"));
        }
        return dialog(state.adding() ? "添加署名" : "修改署名", List.of(text(lines)), inputs, buttons, button("返回", "list"), 2);
    }

    /** The last look before publishing: everything the pack will say about itself. */
    static MultiActionDialog confirm(String name, PackLook look, PackCredits credits, String publishAs, long warnings, int links) {
        var lines = new ArrayList<Component>();
        lines.add(note("大厅名 ").append(value(name)));
        lines.add(note("发布为 ").append(value(publishAs)));
        lines.addAll(creditLines(credits));
        var description = look.description() == null ? null : look.description().lines().filter(line -> !line.isBlank()).findFirst().orElse("").strip();
        lines.add(description == null ? reminder("还没写简介") : note("简介 ").append(value(cut(description, SHOWN_DESCRIPTION))));
        if (links > 0) lines.add(note("说明页面里带 ").append(value(links + " 个外部链接")).append(note("，装这个大厅的服主会看到")));
        if (warnings > 0) lines.add(reminder("另有 " + warnings + " 条提醒，不影响发布"));
        lines.add(note("发布要花一点时间，完成后聊天栏会通知。"));
        return dialog("确认发布", List.of(icon(look, "图标：" + iconName(look)), text(lines)), List.of(),
                List.of(button("确认发布", "publish-yes")), button("返回", "info"), 1);
    }

    // ---- Parts ---------------------------------------------------------------------------------------------------

    /** The authors' line and the co-authors' line; one line saying so when nobody is credited. */
    private static List<Component> creditLines(PackCredits credits) {
        if (credits.isEmpty()) return List.of(note("署名 ").append(value("佚名")));
        var lines = new ArrayList<Component>();
        if (!credits.authors().isEmpty()) lines.add(note("作者 ").append(value(names(credits.authors()))));
        if (!credits.coauthors().isEmpty()) lines.add(note("共同作者 ").append(value(names(credits.coauthors()))));
        return lines;
    }

    private static String names(List<Credit> credits) { return String.join("、", credits.stream().map(Credit::name).toList()); }

    /** A person on their button: the nickname, and the player name when it differs. */
    private static String shown(Credit credit) {
        var name = cut(credit.name(), SHOWN_NAME);
        return credit.account() == null || credit.account().equals(credit.name()) ? name : name + " " + Credit.ACCOUNT_MARK + credit.account();
    }

    private static String iconName(PackLook look) { return look.icon() == null ? "默认的收纳袋" : look.icon(); }

    /** The pack's icon as the menus will show it, with {@code caption} beside it. */
    private static DialogBody icon(PackLook look, String caption) {
        var stack = new ItemStack(PackIcons.item(look));
        if (look.glint()) stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return new ItemBody(ItemStackTemplate.fromNonEmptyStack(stack), Optional.of(DialogText.beside(note(caption), WIDTH - 24)), false, false, 16, 16);
    }

    static DialogBody text(List<Component> lines) {
        var body = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) body.append("\n");
            body.append(lines.get(i));
        }
        return new PlainMessage(body, WIDTH);
    }

    static MutableComponent note(String text) { return Component.literal(text).withStyle(ChatFormatting.GRAY); }
    static MutableComponent value(String text) { return Component.literal(text).withStyle(ChatFormatting.WHITE); }
    static MutableComponent reminder(String text) { return Component.literal(text).withStyle(ChatFormatting.YELLOW); }
    static MutableComponent refusal(String text) { return Component.literal(text).withStyle(ChatFormatting.RED); }

    /** {@code text} cut to what a box of {@code length} UTF-16 units may start with: vanilla refuses a longer initial value. */
    static String clamp(String text, int length) {
        if (text.length() <= length) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(length - 1)) ? length - 1 : length);
    }

    private static String cut(String text, int codePoints) {
        return text.codePointCount(0, text.length()) <= codePoints ? text : text.substring(0, text.offsetByCodePoints(0, codePoints)) + "…";
    }

    /**
     * Not WAIT_FOR_RESPONSE, as the admin panel's pages: the page stays until the server replaces or clears it.
     * {@code exit} is also what Esc does.
     */
    private static MultiActionDialog dialog(String title, List<DialogBody> body, List<Input> inputs, List<ActionButton> buttons, ActionButton exit, int columns) {
        var common = new CommonDialogData(Component.literal(title), Optional.of(Component.literal("大厅信息")), true, false, DialogAction.NONE, body, inputs);
        return new MultiActionDialog(common, buttons, Optional.of(exit), columns);
    }

    private static ActionButton button(String label, String action) { return button(label, action, BUTTON); }
    private static ActionButton wide(String label, String action) { return button(label, action, WIDTH); }
    private static ActionButton button(String label, String action, int width) {
        return new ActionButton(new CommonButtonData(Component.literal(label), width), Optional.of(new CustomAll(DialogClicks.id(ACTIONS, action), Optional.empty())));
    }
}
