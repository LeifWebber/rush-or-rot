package dev.rushorrot.lobby.workshop;

import static dev.rushorrot.lobby.workshop.LobbyInfoPages.clamp;
import static dev.rushorrot.lobby.workshop.LobbyInfoPages.note;
import static dev.rushorrot.lobby.workshop.LobbyInfoPages.refusal;
import static dev.rushorrot.lobby.workshop.LobbyInfoPages.reminder;
import static dev.rushorrot.lobby.workshop.LobbyInfoPages.text;
import static dev.rushorrot.lobby.workshop.LobbyInfoPages.value;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Figure;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.PageButton;
import dev.rushorrot.core.lobby.plan.PersonPage;
import dev.rushorrot.core.lobby.plan.StandLook;
import dev.rushorrot.core.lobby.plan.StandPose;
import dev.rushorrot.dialog.DialogClicks;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.Input;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.CustomAll;
import net.minecraft.server.dialog.input.BooleanInput;
import net.minecraft.server.dialog.input.SingleOptionInput;
import net.minecraft.server.dialog.input.TextInput;

/**
 * The person stand dialogs' pages (design 自定义假人 6.2): a styled marker's settings and the page editor, which the
 * credits' person pages share ({@link LobbyInfoDialog}). Pure functions of what they show, in the lobby info dialog's
 * look: grey notes, red refusals, labels outside the boxes. Every button sends the page's inputs along.
 */
final class StandPages {
    static final int WIDTH = LobbyInfoPages.WIDTH, BUTTON = LobbyInfoPages.BUTTON;
    /**
     * The boxes' limits, in UTF-16 units against rules in code points (see {@link LobbyInfoPages}): the server refuses
     * what is really too long, saying so. The player name's box leaves room for a typed {@code @}.
     */
    static final int ACCOUNT_LENGTH = Credit.MAX_ACCOUNT_LENGTH + 1, NICKNAME_LENGTH = Figure.MAX_NAME * 2, DETAIL_LENGTH = Figure.MAX_DETAIL * 2,
            TEXT_LENGTH = PersonPage.MAX_TEXT * 2, LABEL_LENGTH = PageButton.MAX_LABEL * 2,
            VALUE_LENGTH = Math.max(PageButton.MAX_URL, PageButton.MAX_COPY * 2);
    private static final int TEXT_HEIGHT = 96;

    private StandPages() {}

    /**
     * What the settings page shows.
     *
     * @param function  the marker's function, one of {@code CreditStands.STYLED_FUNCTIONS}
     * @param typed     in the boxes: as saved, or what a refused save typed
     * @param who       a credit stand's: who the credits put on it now (a line); a figure's: whether its player was found
     * @param worn      how many slots the stand wears something in, the main hand's book of an author's not counted
     * @param page      a figure's page as saved, else null
     * @param error     why the last click was refused; null when it was not
     */
    record Settings(LobbyFunction function, StandForm typed, String who, int worn, PersonPage page, String error) {}

    static MultiActionDialog settings(String actions, Settings state) {
        boolean figure = state.function() == LobbyFunction.FIGURE_SLOT;
        var typed = state.typed();
        var lines = new ArrayList<Component>();
        if (state.error() != null) lines.add(refusal(state.error()));
        if (figure) {
            lines.add(note("营地按游戏 ID 找正版玩家的皮肤，本人换了皮肤也会跟着换。昵称空着就显示游戏 ID。"));
            if (state.who() != null) lines.add(note(state.who()));
        } else if (state.who() != null) lines.add(note(state.who()));
        if (!typed.pose().upright()) lines.add(reminder("姿势是" + typed.pose().displayName + "时不看人，“看向玩家”不生效"));
        lines.add(state.worn() == 0 ? note("装备：没有") : note("装备：").append(value(state.worn() + " 件")));
        if (figure) lines.add(note("说明页面（右键假人时打开）：").append(value(pageLine(state.page()))));
        var inputs = new ArrayList<Input>();
        if (figure) {
            inputs.add(new Input(StandForm.ACCOUNT, new TextInput(WIDTH, Component.literal("游戏 ID，用于对应皮肤"), true,
                    clamp(typed.account(), ACCOUNT_LENGTH), ACCOUNT_LENGTH, Optional.empty())));
            inputs.add(new Input(StandForm.NICKNAME, new TextInput(WIDTH, Component.literal("昵称（铭牌上的名字，最多 " + Figure.MAX_NAME + " 字）"), true,
                    clamp(typed.nickname(), NICKNAME_LENGTH), NICKNAME_LENGTH, Optional.empty())));
            inputs.add(new Input(StandForm.DETAIL, new TextInput(WIDTH, Component.literal("说明行（铭牌下面的灰字，最多 " + Figure.MAX_DETAIL + " 字，可空）"), true,
                    clamp(typed.detail(), DETAIL_LENGTH), DETAIL_LENGTH, Optional.empty())));
        }
        inputs.add(new Input(StandForm.LOOK, new SingleOptionInput(WIDTH, Arrays.stream(StandLook.values())
                .map(l -> new SingleOptionInput.Entry(l.id, Optional.of(Component.literal(l.displayName)), l == typed.look())).toList(),
                Component.literal("看向玩家"), true)));
        inputs.add(new Input(StandForm.HITTABLE, new BooleanInput(Component.literal("可以击打（打不死，也不会被打动）"), typed.hittable(), "true", "false")));
        inputs.add(new Input(StandForm.POSE, new SingleOptionInput(WIDTH, Arrays.stream(StandPose.values())
                .map(p -> new SingleOptionInput.Entry(p.id, Optional.of(Component.literal(p.displayName)), p == typed.pose())).toList(),
                Component.literal("姿势"), true)));
        var buttons = new ArrayList<ActionButton>();
        buttons.add(button(actions, figure ? "照抄我身上的装备" : "照抄我身上的盔甲和副手", "copy-gear"));
        buttons.add(button(actions, "清空装备", "clear-gear"));
        if (figure) buttons.add(button(actions, "说明页面…", "page"));
        buttons.add(button(actions, "不保存，关闭", "close"));
        var title = state.function().displayName() + "设置";
        return dialog(title, "工坊", text(lines), inputs, buttons, button(actions, "保存", "save"), 2);
    }

    /**
     * The page editor: {@code whose} names the stand it belongs to; {@code save} and {@code back} are the actions of
     * saving and of going back without saving, in {@code actions}' dialog, whose name is {@code external}.
     */
    static MultiActionDialog pageEditor(String actions, String external, String whose, PageForm typed, String error, String save, String back) {
        var lines = new ArrayList<Component>();
        if (error != null) lines.add(refusal(error));
        lines.add(note("右键").append(value(whose)).append(note("时打开：一段文字，下面最多 " + PersonPage.MAX_BUTTONS + " 个按钮。")));
        lines.add(note("网址只能以 " + PageButton.SCHEME + " 开头，玩家点了会先看到完整地址；复制文字适合放群号。名称和内容都空着的行不算。"));
        var inputs = new ArrayList<Input>();
        inputs.add(new Input(PageForm.TEXT, new TextInput(WIDTH, Component.literal("文字（最多 " + PersonPage.MAX_TEXT + " 字，可以换行）"), true,
                clamp(typed.text(), TEXT_LENGTH), TEXT_LENGTH, Optional.of(new TextInput.MultilineOptions(Optional.empty(), Optional.of(TEXT_HEIGHT))))));
        for (int i = 0; i < PageForm.ROWS; i++) {
            var row = typed.rows().get(i);
            inputs.add(new Input(PageForm.label(i), new TextInput(WIDTH, Component.literal("按钮 " + (i + 1) + " 的名称（最多 " + PageButton.MAX_LABEL + " 字）"), true,
                    clamp(row.label(), LABEL_LENGTH), LABEL_LENGTH, Optional.empty())));
            inputs.add(new Input(PageForm.kind(i), new SingleOptionInput(WIDTH, Arrays.stream(PageButton.Kind.values())
                    .map(k -> new SingleOptionInput.Entry(k.id, Optional.of(Component.literal(k.displayName)), k == row.kind())).toList(),
                    Component.literal("按钮 " + (i + 1) + " 的动作"), true)));
            inputs.add(new Input(PageForm.value(i), new TextInput(WIDTH, Component.literal("按钮 " + (i + 1) + " 的网址或要复制的文字"), true,
                    clamp(row.value(), VALUE_LENGTH), VALUE_LENGTH, Optional.empty())));
        }
        return dialog("说明页面", external, text(lines), inputs, List.of(button(actions, "不保存，返回", back)), button(actions, "保存", save), 1);
    }

    /** A page in a line: what right-clicking the stand opens. */
    static String pageLine(PersonPage page) {
        if (page == null || page.isEmpty()) return "空，右键没有反应";
        if (page.buttons().isEmpty()) return "只有文字";
        return (page.text().isBlank() ? "" : "文字和 ") + page.buttons().size() + " 个按钮";
    }

    /** Not WAIT_FOR_RESPONSE: the page stays until the server replaces or clears it. {@code exit} is also what Esc does. */
    private static MultiActionDialog dialog(String title, String external, net.minecraft.server.dialog.body.DialogBody body, List<Input> inputs,
                                            List<ActionButton> buttons, ActionButton exit, int columns) {
        var common = new CommonDialogData(Component.literal(title), Optional.of(Component.literal(external)), true, false, DialogAction.NONE, List.of(body), inputs);
        return new MultiActionDialog(common, buttons, Optional.of(exit), columns);
    }

    private static ActionButton button(String actions, String label, String action) {
        return new ActionButton(new CommonButtonData(Component.literal(label), BUTTON),
                Optional.of(new CustomAll(DialogClicks.id(actions, action), Optional.empty())));
    }
}
