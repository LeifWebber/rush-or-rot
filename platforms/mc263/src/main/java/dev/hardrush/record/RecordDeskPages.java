package dev.hardrush.record;

import dev.hardrush.core.book.HistoryBookComposer;
import dev.hardrush.core.book.SafeBookText;
import dev.hardrush.core.record.Career;
import dev.hardrush.core.record.Champion;
import dev.hardrush.core.record.LeaderboardEntry;
import dev.hardrush.core.record.ParticipantRecord;
import dev.hardrush.core.record.RaceTime;
import dev.hardrush.core.record.RecordText;
import dev.hardrush.core.record.RoundCard;
import dev.hardrush.core.record.RoundHistory;
import dev.hardrush.core.record.RoundListing;
import dev.hardrush.core.record.RoundResultText;
import dev.hardrush.core.round.PlayerSkin;
import dev.hardrush.core.round.RoundResult;
import dev.hardrush.dialog.DialogClicks;
import dev.hardrush.notice.Notices;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.objects.PlayerSprite;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.PlainMessage;

/**
 * The record desk's pages as vanilla dialogs: pure functions of what the records say, so a test builds every page
 * directly. {@link RecordDesk} queries, routes the clicks and re-checks them; the click paths are listed there.
 *
 * <p>Heads are drawn only in the body: a button label is a plain vanilla button, so buttons carry words alone. Every
 * page but the round card waits for the server's answer; the card keeps itself open after a click instead
 * ({@link DialogAction#NONE}) because its rules button opens a web link, and the client returns from the link prompt to
 * whatever the click left behind.
 */
public final class RecordDeskPages {
    public static final int BOARD_PAGE = 10;
    public static final int ROUNDS_PAGE = 8;
    public static final int ROSTER_PAGE = 10;
    public static final int VOLUMES_PAGE = 20;
    public static final int FRONT_FASTEST = 5;
    /** The public rules sheet, written out for players whose client ignores web links. */
    public static final String RULES_TEXT = "https://github.com/Trileaf-MC/hardrush/blob/main/docs/规则公示/规则与数值说明.md";
    /** {@link #RULES_TEXT} with each path segment URL-encoded, as the link button opens it. */
    public static final URI RULES_URL = URI.create(Arrays.stream(RULES_TEXT.split("/", -1))
            .map(segment -> segment.contains(":") ? segment : encode(segment)).collect(Collectors.joining("/")));

    static final String TITLE = "战绩台";
    private static final int WIDTH = 320;
    private static final int BUTTON = 100;
    private static final int WIDE_BUTTON = 150;
    private static final int NUMBER_BUTTON = 64;
    private static final int NAME_LENGTH = 32;

    private RecordDeskPages() {}

    // ---- Pages ----------------------------------------------------------------------------------------------------

    /** The first screen: the reigning champion, then the head of the fastest-clear board. */
    public static MultiActionDialog front(Optional<Champion> champion, List<LeaderboardEntry> fastest, UUID viewer) {
        var body = new ArrayList<DialogBody>();
        var reign = new ArrayList<Component>();
        reign.add(heading("现任冠军", ChatFormatting.GOLD));
        champion.ifPresentOrElse(c -> {
            reign.add(who(c.playerId(), c.playerName(), c.skin()).withStyle(ChatFormatting.BOLD));
            reign.add(Component.literal("第 " + c.round().sequence() + " 轮夺冠 · 用时 " + RaceTime.format(c.round().challengeMillis())
                    + (c.round().timingUncertain() ? "（计时存疑）" : "")
                    + " · " + (c.defenses() == 0 ? "新科冠军" : "已守擂 " + c.defenses() + " 轮")));
        }, () -> reign.add(Component.literal("虚位以待 · 第一个屠龙通关的人就是冠军").withStyle(ChatFormatting.GRAY)));
        body.add(message(reign));
        var board = new ArrayList<Component>();
        board.add(heading("最快通关榜", ChatFormatting.AQUA));
        if (fastest.isEmpty()) board.add(Component.literal("还没有通关成绩").withStyle(ChatFormatting.GRAY));
        fastest.stream().limit(FRONT_FASTEST).forEach(entry -> board.add(leader(entry, false)));
        body.add(message(board));
        var buttons = List.of(button("完整榜单", "board/1", BUTTON), button("历届轮次", "rounds/1", BUTTON),
                button("我的生涯", "career/" + viewer, BUTTON));
        return dialog(TITLE, body, buttons, 3, DialogAction.WAIT_FOR_RESPONSE);
    }

    /** One page of the full board; {@code rows} may hold one more than a page, which only says another page follows. */
    public static MultiActionDialog board(List<LeaderboardEntry> rows, int page) {
        var lines = new ArrayList<Component>();
        lines.add(Component.literal("每人只计最快一次 · 用时相同并列 · 有待核实的成绩不入榜").withStyle(ChatFormatting.GRAY));
        if (rows.isEmpty()) lines.add(Component.literal(page == 1 ? "还没有通关成绩" : "这一页没有成绩").withStyle(ChatFormatting.GRAY));
        rows.stream().limit(BOARD_PAGE).forEach(entry -> lines.add(leader(entry, true)));
        var buttons = new ArrayList<ActionButton>();
        if (page > 1) buttons.add(button("上一页", "board/" + (page - 1), BUTTON));
        if (rows.size() > BOARD_PAGE) buttons.add(button("下一页", "board/" + (page + 1), BUTTON));
        buttons.add(button("返回首屏", "front", BUTTON));
        return dialog("最快通关榜 · 第 " + page + " 页", List.of(message(lines)), buttons, 3, DialogAction.WAIT_FOR_RESPONSE);
    }

    /** One page of settled rounds, newest first; each round's button opens its card. */
    public static MultiActionDialog rounds(List<RoundListing> rows, int page) {
        var lines = new ArrayList<Component>();
        if (rows.isEmpty()) lines.add(Component.literal(page == 1 ? "还没有往届记录" : "这一页没有记录").withStyle(ChatFormatting.GRAY));
        var buttons = new ArrayList<ActionButton>();
        for (var row : rows.stream().limit(ROUNDS_PAGE).toList()) {
            lines.add(listing(row));
            buttons.add(button("第 " + row.round().sequence() + " 轮", "card/" + row.round().roundId() + "/" + page, NUMBER_BUTTON));
        }
        if (page > 1) buttons.add(button("上一页", "rounds/" + (page - 1), NUMBER_BUTTON));
        if (rows.size() > ROUNDS_PAGE) buttons.add(button("下一页", "rounds/" + (page + 1), NUMBER_BUTTON));
        buttons.add(button("返回首屏", "front", NUMBER_BUTTON));
        var body = List.<DialogBody>of(message(lines),
                message(List.of(Component.literal("点下面的轮次查看成绩卡").withStyle(ChatFormatting.GRAY))));
        return dialog("历届轮次 · 第 " + page + " 页", body, buttons, 4, DialogAction.WAIT_FOR_RESPONSE);
    }

    /**
     * One round's score card. {@code from} is the page of rounds it was opened from, for the way back; {@code notice}
     * is the answer to a book claim that gave no book, in the action bar's markup.
     */
    public static MultiActionDialog card(RoundCard card, int from, Optional<String> notice) {
        var round = card.round();
        var id = round.roundId();
        var body = new ArrayList<DialogBody>();
        notice.ifPresent(markup -> body.add(message(List.of(Component.empty().withStyle(ChatFormatting.RED).append(Notices.format(markup))))));
        var result = new ArrayList<Component>();
        result.add(heading(RecordText.outcome(round.result()) + " · " + RecordText.mode(round.rules().mode()),
                round.result().kind() == RoundResult.Kind.COMPLETED ? ChatFormatting.GOLD : ChatFormatting.WHITE));
        switch (round.result().kind()) {
            case COMPLETED -> {
                var time = "用时 " + RaceTime.format(round.challengeMillis());
                card.winner().ifPresentOrElse(winner -> {
                    result.add(Component.literal("胜者 ").append(who(winner.playerId(), winner.playerName(), winner.skin()))
                            .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
                    result.add(Component.literal(time).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
                    if (round.timingUncertain()) result.add(Component.literal("计时存疑，这一轮不计入最快榜").withStyle(ChatFormatting.YELLOW));
                }, () -> {
                    result.add(Component.literal("胜者有待管理员核实").withStyle(ChatFormatting.YELLOW));
                    result.add(Component.literal(time + "（有待核实）"));
                });
            }
            case FAILED -> {
                result.add(Component.literal(RoundResultText.reason(round.result())).withStyle(ChatFormatting.GRAY));
                result.add(Component.literal("历时 " + RecordText.clock(round.challengeMillis())));
            }
            case ABORTED -> result.add(Component.literal(RoundResultText.reason(round.result())).withStyle(ChatFormatting.GRAY));
        }
        body.add(message(result));
        var highlights = card.highlights();
        var stars = new ArrayList<Component>();
        highlights.endPioneer().ifPresent(p -> stars.add(star("末地先锋", p, "")));
        highlights.dragonSlayer().ifPresent(p -> stars.add(star("屠龙功臣", p, "")));
        highlights.topHunter().ifPresent(p -> stars.add(star("头号猎手", p, " · 击杀 " + p.monsterKills() + " 人")));
        highlights.mostRevived().ifPresent(p -> stars.add(star("九死一生", p, " · 复生 " + p.revivalCount() + " 次")));
        if (!stars.isEmpty()) {
            stars.addFirst(heading("本轮高光", ChatFormatting.LIGHT_PURPLE));
            body.add(message(stars));
        }
        body.add(message(List.of(Component.literal("参赛 " + card.participantCount() + " 人"))));
        var facts = Stream.concat(card.hardrushVersion().map(version -> "HardRush " + version).stream(),
                Stream.of("难度 " + RecordText.difficulty(round.rules().difficulty()), "种子 " + round.seed()))
                .collect(Collectors.joining(" · "));
        body.add(message(List.of(Component.literal(facts).withStyle(ChatFormatting.GRAY),
                Component.literal("规则与数值说明：" + RULES_TEXT).withStyle(ChatFormatting.DARK_GRAY))));
        int volumes = volumeCount(card.participantCount());
        String back = "/" + id + "/" + from;
        var buttons = List.of(
                button("全员名单", "roster" + back + "/1", WIDE_BUTTON),
                button("领取这一轮的战绩书", volumes == 1 ? "book" + back + "/1" : "volumes" + back + "/1", WIDE_BUTTON),
                new ActionButton(new CommonButtonData(Component.literal("规则与数值说明"),
                        Optional.of(Component.literal("在浏览器打开：" + RULES_TEXT)), WIDE_BUTTON),
                        Optional.of(new StaticAction(new ClickEvent.OpenUrl(RULES_URL)))),
                button("返回历届轮次", "rounds/" + from, WIDE_BUTTON),
                button("返回首屏", "front", WIDE_BUTTON));
        return dialog("第 " + round.sequence() + " 轮成绩", body, buttons, 2, DialogAction.NONE);
    }

    /** One page of a round's roster; {@code rows} may hold one more than a page. */
    public static MultiActionDialog roster(RoundHistory round, List<ParticipantRecord> rows, int page, int from) {
        var lines = new ArrayList<Component>();
        if (rows.isEmpty()) lines.add(Component.literal("这一页没有参赛记录").withStyle(ChatFormatting.GRAY));
        for (var p : rows.stream().limit(ROSTER_PAGE).toList()) {
            lines.add(who(p.playerId(), p.playerName(), p.skin()));
            lines.add(Component.literal("    " + RecordText.rosterStats(p)).withStyle(ChatFormatting.GRAY));
        }
        String at = round.roundId() + "/" + from;
        var buttons = new ArrayList<ActionButton>();
        if (page > 1) buttons.add(button("上一页", "roster/" + at + "/" + (page - 1), BUTTON));
        if (rows.size() > ROSTER_PAGE) buttons.add(button("下一页", "roster/" + at + "/" + (page + 1), BUTTON));
        buttons.add(button("返回成绩卡", "card/" + at, BUTTON));
        buttons.add(button("返回首屏", "front", BUTTON));
        return dialog("第 " + round.sequence() + " 轮全员名单 · 第 " + page + " 页", List.of(message(lines)), buttons, 2,
                DialogAction.WAIT_FOR_RESPONSE);
    }

    /** The volumes of a round's book with more than one, a page of them at a time. */
    public static MultiActionDialog volumes(RoundHistory round, int total, int page, int from) {
        String at = round.roundId() + "/" + from;
        var buttons = new ArrayList<ActionButton>();
        int first = (page - 1) * VOLUMES_PAGE + 1;
        for (int n = first; n <= Math.min(total, first + VOLUMES_PAGE - 1); n++) {
            buttons.add(button("第 " + n + " 卷", "book/" + at + "/" + n, NUMBER_BUTTON));
        }
        if (page > 1) buttons.add(button("上一批", "volumes/" + at + "/" + (page - 1), NUMBER_BUTTON));
        if (first + VOLUMES_PAGE - 1 < total) buttons.add(button("下一批", "volumes/" + at + "/" + (page + 1), NUMBER_BUTTON));
        buttons.add(button("返回成绩卡", "card/" + at, NUMBER_BUTTON));
        var lines = List.<Component>of(Component.literal("这一轮的战绩书共 " + total + " 卷"),
                Component.literal("第 1 卷是结果与榜单，之后各卷是参赛名单").withStyle(ChatFormatting.GRAY));
        return dialog("第 " + round.sequence() + " 轮战绩书", List.of(message(lines)), buttons, 4, DialogAction.WAIT_FOR_RESPONSE);
    }

    /**
     * A player's career. {@code fallbackName} names a player without settled rounds (null when not known), and
     * {@code self} whether the viewer is looking at their own.
     */
    public static MultiActionDialog career(UUID subject, Optional<Career> career, String fallbackName, boolean self) {
        var lines = new ArrayList<Component>();
        String name = career.map(Career::latestName).orElse(fallbackName);
        lines.add(who(subject, name == null ? "这位玩家" : name, career.map(Career::latestSkin).orElse(null)).withStyle(ChatFormatting.BOLD));
        career.ifPresentOrElse(c -> {
            lines.add(Component.literal("参赛 " + c.roundsPlayed() + " 场 · 夺冠 " + c.championships() + " 次"));
            c.personalBest().ifPresent(best -> lines.add(Component.literal("个人最快 " + RaceTime.format(best.challengeMillis())
                    + "（第 " + best.sequence() + " 轮）").withStyle(ChatFormatting.GOLD)));
            c.rank().ifPresent(rank -> lines.add(Component.literal("最快通关榜第 " + rank + " 名")));
            lines.add(Component.literal("进入末地 " + c.endRounds() + " 轮"));
            lines.add(Component.literal("以怪物身份击杀人类 " + c.monsterKills() + " 次"));
        }, () -> lines.add(Component.literal(self ? "你还没有打完过一轮，战绩会在第一轮结束后出现" : "还没有打完过一轮的记录")
                .withStyle(ChatFormatting.GRAY)));
        String title = self ? "我的生涯" : SafeBookText.literal(name == null ? "这位玩家" : name, NAME_LENGTH) + " 的生涯";
        return dialog(title, List.of(message(lines)), List.of(button("返回首屏", "front", BUTTON)), 1, DialogAction.WAIT_FOR_RESPONSE);
    }

    /** A round that has no card (not settled yet, or gone). */
    public static MultiActionDialog missingRound(int from) {
        return dialog(TITLE, List.of(message(List.of(Component.literal("这一轮还没有结束，结束后再来看").withStyle(ChatFormatting.GRAY)))),
                List.of(button("返回历届轮次", "rounds/" + from, BUTTON), button("返回首屏", "front", BUTTON)), 2,
                DialogAction.WAIT_FOR_RESPONSE);
    }

    /** The records could not be read just now; nothing was lost. */
    public static MultiActionDialog unavailable() {
        return dialog(TITLE, List.of(message(List.of(Component.literal("战绩台暂时查不到记录，稍后再试").withStyle(ChatFormatting.GRAY)))),
                List.of(button("重试", "front", BUTTON)), 1, DialogAction.WAIT_FOR_RESPONSE);
    }

    /** Volumes of a round's book with this many participants; {@code 0} when the count is past what a book can hold. */
    static int volumeCount(long participants) {
        try { return HistoryBookComposer.volumeCount(participants); }
        catch (IllegalArgumentException unbound) { return 0; }
    }

    // ---- Pieces ---------------------------------------------------------------------------------------------------

    /** A board line: rank, head, name and time; the record holders (every rank one) are marked. */
    private static MutableComponent leader(LeaderboardEntry entry, boolean withRound) {
        boolean holder = entry.rank() == 1;
        var line = Component.literal(entry.rank() + ". ").append(who(entry.playerId(), entry.playerName(), entry.skin()))
                .append("  " + RaceTime.format(entry.challengeMillis()));
        if (withRound) line.append(Component.literal(" · 第 " + entry.round().sequence() + " 轮").withStyle(ChatFormatting.GRAY));
        if (holder) line.withStyle(ChatFormatting.GOLD).append(Component.literal("  纪录保持者").withStyle(ChatFormatting.YELLOW));
        return line;
    }

    /** A list line: the round, its result, the winner when established, and how long it ran. */
    private static MutableComponent listing(RoundListing row) {
        var round = row.round();
        var line = Component.literal("第 " + round.sequence() + " 轮 · " + RecordText.shortOutcome(round.result()));
        switch (round.result().kind()) {
            case COMPLETED -> {
                line.append(" · ");
                row.winner().ifPresentOrElse(w -> line.append(who(w.playerId(), w.playerName(), w.skin())),
                        () -> line.append(Component.literal("胜者待核实").withStyle(ChatFormatting.YELLOW)));
                line.append(" · " + RaceTime.format(round.challengeMillis()));
            }
            case FAILED -> line.append(" · 历时 " + RecordText.clock(round.challengeMillis()));
            case ABORTED -> { }
        }
        return line;
    }

    private static MutableComponent star(String title, ParticipantRecord p, String detail) {
        return Component.literal(title + " ").withStyle(ChatFormatting.LIGHT_PURPLE)
                .append(who(p.playerId(), p.playerName(), p.skin()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(detail).withStyle(ChatFormatting.GRAY));
    }

    /** A player's head in their recorded skin (the default one without), then their name. */
    static MutableComponent who(UUID id, String name, PlayerSkin skin) {
        return Component.empty().append(Component.object(new PlayerSprite(PlayerSkins.profile(id, name, skin), true)))
                .append(" " + SafeBookText.literal(name, NAME_LENGTH));
    }

    private static MutableComponent heading(String text, ChatFormatting color) {
        return Component.literal(text).withStyle(color, ChatFormatting.BOLD);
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
                Optional.of(new StaticAction(DialogClicks.click(RecordDesk.ACTIONS, path))));
    }

    /**
     * Every page closes through a request the server answers with a clear: with no action the button would leave a
     * waiting screen (or, on the card, nothing) behind.
     */
    private static MultiActionDialog dialog(String title, List<DialogBody> body, List<ActionButton> buttons, int columns, DialogAction after) {
        var common = new CommonDialogData(Component.literal(title), Optional.of(Component.literal(TITLE)), true, false, after, body, List.of());
        return new MultiActionDialog(common, buttons, Optional.of(button("关闭", "close", BUTTON)), columns);
    }

    private static String encode(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
