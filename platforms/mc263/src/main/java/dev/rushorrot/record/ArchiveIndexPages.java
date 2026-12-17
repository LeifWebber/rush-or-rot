package dev.rushorrot.record;

import dev.rushorrot.RulesVersion;
import dev.rushorrot.core.record.LeaderboardEntry;
import dev.rushorrot.core.record.ModVersions;
import dev.rushorrot.core.record.RoundListing;
import dev.rushorrot.core.record.Season;
import dev.rushorrot.core.record.SeasonEdition;
import dev.rushorrot.dialog.DialogClicks;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.PlainMessage;

/**
 * The camp archive's round list ({@code archive_index}) as a vanilla dialog: settled rounds, newest first, each button
 * putting that round on the archive's stands for everyone. Pure functions of the records; the archive routes the clicks
 * under {@code rush_or_rot:archive/} and checks each again.
 */
public final class ArchiveIndexPages {
    /** Rounds per page, as on the record desk's list. */
    public static final int PAGE = RecordDeskPages.ROUNDS_PAGE;
    public static final String ACTIONS = "archive";
    private static final String TITLE = "档案目录";
    private static final int WIDTH = 320;
    private static final int NUMBER_BUTTON = 64;
    private static final int WIDE_BUTTON = 140;

    /** The label of a past season's button to the rules it ran on. */
    public static final String RULES = "查看本赛季规则";

    /** Places of a past season's final board its page shows. */
    public static final int SEASON_BOARD = 10;

    /** The round the archive shows now, for the list's way to its full roster. */
    public record Current(long sequence, UUID round) {}

    private ArchiveIndexPages() {}

    /**
     * One page of rounds; {@code rows} may hold one more than a page, which only says another page follows. While the
     * archive shows a round, the top offers its full roster at the record desk.
     */
    public static MultiActionDialog index(List<RoundListing> rows, int page, Optional<Current> current) {
        return index(rows, page, current, false);
    }

    /** {@link #index(List, int, Optional)}, with a way to the past seasons when {@code pastSeasons}. */
    public static MultiActionDialog index(List<RoundListing> rows, int page, Optional<Current> current, boolean pastSeasons) {
        var lines = new ArrayList<Component>();
        if (rows.isEmpty()) lines.add(Component.literal(page == 1 ? "还没有往届记录" : "这一页没有记录").withStyle(ChatFormatting.GRAY));
        var buttons = new ArrayList<ActionButton>();
        current.ifPresent(c -> buttons.add(button("第 " + c.sequence() + " 轮完整名单", "roster/" + c.round(), WIDE_BUTTON)));
        buttons.add(button("最快通关榜", "board", WIDE_BUTTON));
        if (pastSeasons) buttons.add(button("往届赛季", "seasons", WIDE_BUTTON));
        for (var row : rows.stream().limit(PAGE).toList()) {
            lines.add(RecordDeskPages.listing(row));
            buttons.add(button("第 " + row.round().sequence() + " 轮", "show/" + row.round().sequence(), NUMBER_BUTTON));
        }
        if (page > 1) buttons.add(button("上一页", "index/" + (page - 1), NUMBER_BUTTON));
        if (rows.size() > PAGE) buttons.add(button("下一页", "index/" + (page + 1), NUMBER_BUTTON));
        var hint = Component.literal("点轮次，档案区的展位就换成那一轮的参赛者，大家一起看").withStyle(ChatFormatting.GRAY);
        return dialog(TITLE + " · 第 " + page + " 页", List.of(message(lines), message(List.of(hint))), buttons);
    }

    /**
     * The seasons before the one in play, latest first (docs/plan/管理面板二期.md 5): the stands only page through the
     * season in play, so the old ones are read here, each with its final board and its rounds. A season whose edition
     * was recorded ({@code editions}, by season) names the mod release it started under.
     */
    public static MultiActionDialog seasons(List<Season> past, Map<Integer, SeasonEdition> editions) {
        var lines = new ArrayList<Component>();
        var buttons = new ArrayList<ActionButton>();
        if (past.isEmpty()) lines.add(Component.literal("还没有往届赛季").withStyle(ChatFormatting.GRAY));
        for (var season : past) {
            String release = Optional.ofNullable(editions.get(season.number()))
                    .map(edition -> " · v" + ModVersions.release(edition.modVersion())).orElse("");
            lines.add(Component.literal(season.title() + " · 从第 " + season.firstSequence() + " 轮起" + release));
            buttons.add(button(season.title(), "season/" + season.number() + "/1", NUMBER_BUTTON));
        }
        buttons.add(button("档案目录", "index/1", NUMBER_BUTTON));
        var hint = Component.literal("往届的成绩只在这里查看，档案区的展位只翻本赛季").withStyle(ChatFormatting.GRAY);
        return dialog("往届赛季", List.of(message(lines), message(List.of(hint))), buttons);
    }

    /**
     * One past season: its final board on the first page, then its rounds, newest first; {@code rows} may hold one more
     * than a page, which only says another page follows. With the season's edition, a button opens the section of the
     * rules sheet the season ran on.
     */
    public static MultiActionDialog season(Season season, Optional<SeasonEdition> edition, List<LeaderboardEntry> board,
            List<RoundListing> rows, int page) {
        var body = new ArrayList<DialogBody>();
        if (page == 1) {
            var leaders = new ArrayList<Component>();
            leaders.add(Component.literal("最终最快通关榜").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
            if (board.isEmpty()) leaders.add(Component.literal("这个赛季没有上榜成绩").withStyle(ChatFormatting.GRAY));
            for (var entry : board.stream().limit(SEASON_BOARD).toList()) leaders.add(RecordDeskPages.leader(entry, true));
            body.add(message(leaders));
        }
        var lines = new ArrayList<Component>();
        lines.add(Component.literal("轮次").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD));
        if (rows.isEmpty()) lines.add(Component.literal(page == 1 ? "这个赛季没有结束的轮次" : "这一页没有记录").withStyle(ChatFormatting.GRAY));
        for (var row : rows.stream().limit(PAGE).toList()) lines.add(RecordDeskPages.listing(row));
        body.add(message(lines));
        var buttons = new ArrayList<ActionButton>();
        String at = "season/" + season.number() + "/";
        if (page > 1) buttons.add(button("上一页", at + (page - 1), NUMBER_BUTTON));
        if (rows.size() > PAGE) buttons.add(button("下一页", at + (page + 1), NUMBER_BUTTON));
        edition.ifPresent(e -> buttons.add(RecordDeskPages.rulesButton(RULES, RulesVersion.url(e.rulesVersion()), WIDE_BUTTON)));
        buttons.add(button("往届赛季", "seasons", NUMBER_BUTTON));
        buttons.add(button("档案目录", "index/1", NUMBER_BUTTON));
        return dialog(season.title() + " · 第 " + page + " 页", body, buttons);
    }

    /** The records could not be read just now. */
    public static MultiActionDialog unavailable() {
        return dialog(TITLE, List.of(message(List.of(Component.literal("暂时查不到记录，稍后再试").withStyle(ChatFormatting.GRAY)))),
                List.of(button("重试", "index/1", NUMBER_BUTTON)));
    }

    private static DialogBody message(List<? extends Component> lines) {
        var out = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) out.append("\n");
            out.append(lines.get(i));
        }
        return new PlainMessage(out, WIDTH);
    }

    private static ActionButton button(String label, String path, int width) {
        return new ActionButton(new CommonButtonData(Component.literal(label), width),
                Optional.of(new StaticAction(DialogClicks.click(ACTIONS, path))));
    }

    /**
     * Every button is answered by the server, with a clear, another page, or the record desk; the page stays until then.
     * Not {@code WAIT_FOR_RESPONSE}: vanilla's waiting screen ignores a clear, so "关闭" would leave the player waiting
     * five seconds for its back button.
     */
    private static MultiActionDialog dialog(String title, List<DialogBody> body, List<ActionButton> buttons) {
        var common = new CommonDialogData(Component.literal(title), Optional.of(Component.literal(TITLE)), true, false,
                DialogAction.NONE, body, List.of());
        return new MultiActionDialog(common, buttons, Optional.of(button("关闭", "close", NUMBER_BUTTON)), 4);
    }
}
