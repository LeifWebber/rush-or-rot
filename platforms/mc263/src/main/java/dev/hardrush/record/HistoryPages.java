package dev.hardrush.record;

import dev.hardrush.core.book.HistoryBookComposer;
import dev.hardrush.core.book.SafeBookText;
import dev.hardrush.core.record.CareerRecord;
import dev.hardrush.core.record.ChampionRecord;
import dev.hardrush.core.record.LeaderboardEntry;
import dev.hardrush.core.record.LibraryText;
import dev.hardrush.core.record.ParticipantRecord;
import dev.hardrush.core.record.RoundHighlight;
import dev.hardrush.core.record.RoundHistory;
import dev.hardrush.core.record.RoundResultText;
import dev.hardrush.core.round.RoundResult;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What each page of the history desk says, from the records alone: lines of text and faces, and buttons that either
 * ask the server for another page ({@link Go}, a path under {@link HistoryDialog}'s click prefix) or open a web page
 * ({@link Open}). No network types, so every page can be checked without a server; {@link HistoryDialog} draws them.
 *
 * <p>Paths: {@code home}, {@code board/<page>}, {@code rounds/<page>}, {@code round/<round>/<back>},
 * {@code roster/<round>/<page>/<back>}, {@code volumes/<round>/<page>/<back>}, {@code book/<round>/<volume>},
 * {@code career/<player>}, {@code close}. Pages count from 1; {@code <back>} is the round list page to return to.
 */
public final class HistoryPages {
    /** 《规则与数值说明》 on GitHub, its Chinese path percent-encoded. */
    public static final String RULES_URL = "https://github.com/Trileaf-MC/hardrush/blob/main/docs/"
            + "%E8%A7%84%E5%88%99%E5%85%AC%E7%A4%BA/%E8%A7%84%E5%88%99%E4%B8%8E%E6%95%B0%E5%80%BC%E8%AF%B4%E6%98%8E.md";
    /** The same address as a player types it; a client with web links turned off ignores the button. */
    public static final String RULES_URL_TEXT = "https://github.com/Trileaf-MC/hardrush/blob/main/docs/规则公示/规则与数值说明.md";
    public static final int HOME_LEADERS = 5;
    public static final int BOARD_PAGE = 10;
    public static final int ROUNDS_PAGE = 8;
    public static final int ROSTER_PAGE = 10;
    public static final int VOLUMES_PAGE = 20;
    private static final int NAME = 32;

    private HistoryPages() {}

    public enum Look { PLAIN, HEADING, KEY, ASIDE, WARNING }
    public sealed interface Span permits Text, Face, Link {}
    public record Text(String text, Look look) implements Span {}
    /** A player's face, drawn from their saved skin, or the default one for {@code id}. */
    public record Face(UUID id, String name) implements Span {}
    /** An address shown in full that also opens when clicked. */
    public record Link(String text, String url) implements Span {}
    public record Line(List<Span> spans) {
        public Line { spans = List.copyOf(spans); }
        public String plain() {
            var out = new StringBuilder();
            for (var span : spans) switch (span) {
                case Text text -> out.append(text.text());
                case Link link -> out.append(link.text());
                case Face ignored -> { }
            }
            return out.toString();
        }
    }
    /** Lines drawn together as one paragraph. */
    public record Block(List<Line> lines) {
        public Block { lines = List.copyOf(lines); }
    }
    public sealed interface Action permits Go, Open {}
    public record Go(String path) implements Action {}
    public record Open(String url) implements Action {}
    public record Button(String label, Action action) {}
    public record Page(String title, List<Block> blocks, List<Button> buttons) {
        public Page { blocks = List.copyOf(blocks); buttons = List.copyOf(buttons); }
        /** Every line's text, for tests and logs. */
        public String plain() {
            var out = new StringBuilder(title);
            for (var block : blocks) for (var line : block.lines()) out.append('\n').append(line.plain());
            return out.toString();
        }
        public Optional<Button> button(String label) { return buttons.stream().filter(b -> b.label().equals(label)).findFirst(); }
    }

    // ---- Pages ----------------------------------------------------------------------------------------------------

    /** The first page: who holds the title, then the head of the fastest board. */
    public static Page home(Optional<ChampionRecord> champion, List<LeaderboardEntry> leaders) {
        var crown = new ArrayList<Line>();
        crown.add(line(text("现任冠军", Look.HEADING)));
        champion.ifPresentOrElse(c -> {
            crown.add(line(face(c.playerId(), c.playerName()), text(" " + name(c.playerName()), Look.KEY)));
            var detail = new ArrayList<Span>(List.of(text("第 " + c.roundSequence() + " 轮夺冠 · 用时 " + LibraryText.precise(c.challengeMillis()))));
            if (c.timingUncertain()) detail.add(text("（计时存疑，未计入最快榜）", Look.WARNING));
            crown.add(new Line(detail));
            crown.add(line(text(c.defenses() == 0 ? "新科冠军，还没有守擂" : "已守擂 " + c.defenses() + " 轮")));
        }, () -> crown.add(line(text("虚位以待", Look.ASIDE))));
        var board = new ArrayList<Line>();
        board.add(line(text("最快通关榜 · 前 " + HOME_LEADERS + " 名", Look.HEADING)));
        if (leaders.isEmpty()) board.add(line(text("还没有有效的通关成绩", Look.ASIDE)));
        leaders.stream().limit(HOME_LEADERS).forEach(e -> board.add(line(text("#" + e.rank() + " "), face(e.playerId(), e.playerName()),
                text(" " + name(e.playerName())), text(" · " + LibraryText.precise(e.challengeMillis()), Look.KEY))));
        return new Page("战绩台", List.of(new Block(crown), new Block(board)),
                List.of(go("完整榜单", "board/1"), go("历届轮次", "rounds/1"), go("我的生涯", "career/self")));
    }

    /** The whole fastest board, {@link #BOARD_PAGE} players to a page. */
    public static Page board(List<LeaderboardEntry> rows, int page, int pages) {
        var lines = new ArrayList<Line>();
        lines.add(line(text("每人只计最快的一次有效成绩；用时相同并列。", Look.ASIDE)));
        if (rows.isEmpty()) lines.add(line(text("还没有有效的通关成绩", Look.ASIDE)));
        for (var e : rows) lines.add(line(text("#" + e.rank() + " "), face(e.playerId(), e.playerName()), text(" " + name(e.playerName())),
                text(" · " + LibraryText.precise(e.challengeMillis()), Look.KEY), text(" · 第 " + e.roundSequence() + " 轮", Look.ASIDE)));
        var buttons = new ArrayList<Button>();
        paging(buttons, page, pages, p -> "board/" + p);
        buttons.add(go("返回", "home"));
        return new Page("最快通关榜（第 " + page + "/" + pages + " 页）", List.of(new Block(lines)), buttons);
    }

    /** Settled rounds, newest first; each row has a button to its result card. */
    public static Page rounds(int page, List<RoundHistory> rounds, boolean more, Map<UUID, ParticipantRecord> winners) {
        var lines = new ArrayList<Line>();
        if (rounds.isEmpty()) lines.add(line(text("还没有结束的轮次", Look.ASIDE)));
        var buttons = new ArrayList<Button>();
        for (var r : rounds) {
            var spans = new ArrayList<Span>(List.of(text("第 " + r.sequence() + " 轮 · ", Look.KEY), text(LibraryText.verdict(r.result()))));
            if (r.result().kind() == RoundResult.Kind.COMPLETED) {
                spans.add(text(" · "));
                spans.addAll(winner(r, Optional.ofNullable(winners.get(r.roundId()))));
            }
            if (r.result().kind() != RoundResult.Kind.ABORTED) spans.add(text(" · " + LibraryText.precise(r.challengeMillis())));
            lines.add(new Line(spans));
            buttons.add(go("第 " + r.sequence() + " 轮成绩卡", "round/" + r.roundId() + "/" + page));
        }
        if (page > 1) buttons.add(go("上一页", "rounds/" + (page - 1)));
        if (more) buttons.add(go("下一页", "rounds/" + (page + 1)));
        buttons.add(go("返回", "home"));
        return new Page("历届轮次（第 " + page + " 页）", List.of(new Block(lines)), buttons);
    }

    /** One round's result card. {@code back} is the round list page it was opened from. */
    public static Page card(RoundHistory round, Optional<ParticipantRecord> winner, List<RoundHighlight> highlights,
                            long participants, int back) {
        var result = new ArrayList<Line>();
        var kind = round.result().kind();
        result.add(line(text(LibraryText.outcome(round.result()), Look.HEADING)));
        if (kind == RoundResult.Kind.COMPLETED) {
            var who = new ArrayList<Span>(List.of(text("胜者 ")));
            who.addAll(winner(round, winner));
            result.add(new Line(who));
            var time = new ArrayList<Span>(List.of(text("用时 "), text(LibraryText.precise(round.challengeMillis()), Look.KEY)));
            if (round.timingUncertain()) time.add(text("（计时存疑）", Look.WARNING));
            result.add(new Line(time));
            result.add(line(round.leaderboardEligible() ? text("成绩有效，计入最快通关榜", Look.ASIDE)
                    : text("成绩有待管理员核实，暂不计入最快通关榜", Look.WARNING)));
        } else {
            if (kind == RoundResult.Kind.FAILED) result.add(line(text("用时 " + LibraryText.precise(round.challengeMillis()))));
        }
        result.add(line(text(RoundResultText.reason(round.result()), Look.ASIDE)));
        var blocks = new ArrayList<Block>();
        blocks.add(new Block(result));
        var stars = new ArrayList<Line>();
        highlights.stream().sorted(Comparator.comparing(RoundHighlight::title)).forEach(h -> stars.add(line(
                text(LibraryText.title(h.title()) + " ", Look.KEY), face(h.playerId(), h.playerName()), text(" " + name(h.playerName())),
                text(" · " + LibraryText.feat(h), Look.ASIDE))));
        if (!stars.isEmpty()) {
            stars.addFirst(line(text("本轮高光", Look.HEADING)));
            blocks.add(new Block(stars));
        }
        blocks.add(new Block(List.of(line(text("参赛 " + participants + " 人")))));
        blocks.add(new Block(List.of(
                line(text("模组版本 " + (round.hardrushVersion().isBlank() ? "未知" : SafeBookText.literal(round.hardrushVersion(), 64))
                        + " · 难度 " + LibraryText.difficulty(round.rules().difficulty()) + " · 种子 " + round.seed(), Look.ASIDE)),
                line(text("规则与数值说明：", Look.ASIDE), new Link(RULES_URL_TEXT, RULES_URL)))));
        String id = round.roundId().toString();
        var buttons = new ArrayList<Button>();
        buttons.add(go("全员名单", "roster/" + id + "/1/" + back));
        buttons.add(new Button("规则与数值说明", new Open(RULES_URL)));
        buttons.add(go("领取这一轮的战绩书", "book/" + id + "/1"));
        int volumes = HistoryBookComposer.volumeCount(Math.min(participants, (long) HistoryBookComposer.MAX_VOLUMES * HistoryBookComposer.PARTICIPANTS_PER_VOLUME));
        if (volumes > 1) buttons.add(go("名单分卷（共 " + volumes + " 卷）", "volumes/" + id + "/1/" + back));
        buttons.add(go("返回", "rounds/" + back));
        return new Page("第 " + round.sequence() + " 轮成绩卡", blocks, buttons);
    }

    /** Everyone who entered the round, {@link #ROSTER_PAGE} to a page. */
    public static Page roster(RoundHistory round, List<ParticipantRecord> rows, int page, int pages, int back) {
        var lines = new ArrayList<Line>();
        if (rows.isEmpty()) lines.add(line(text("这一轮没有参赛记录", Look.ASIDE)));
        for (var p : rows) {
            lines.add(line(face(p.playerId(), p.playerName()), text(" " + name(p.playerName()), Look.KEY),
                    text(" · 最终是" + LibraryText.finalRole(p.finalRole()), Look.ASIDE)));
            lines.add(line(text("　人类存活 " + LibraryText.precise(p.humanMillis()) + " · " + (p.firstEndNanos() == null ? "未到过末地" : "到过末地")
                    + " · 阵亡 " + p.deathCount() + " · 复生 " + p.revivalCount())));
        }
        String id = round.roundId().toString();
        var buttons = new ArrayList<Button>();
        paging(buttons, page, pages, p -> "roster/" + id + "/" + p + "/" + back);
        buttons.add(go("返回", "round/" + id + "/" + back));
        return new Page("第 " + round.sequence() + " 轮全员名单（第 " + page + "/" + pages + " 页）", List.of(new Block(lines)), buttons);
    }

    /** The round's book volumes past the first, which carry the rest of the roster. */
    public static Page volumes(RoundHistory round, int volumes, int page, int back) {
        int pages = LibraryText.pages(volumes, VOLUMES_PAGE);
        String id = round.roundId().toString();
        var buttons = new ArrayList<Button>();
        int first = (page - 1) * VOLUMES_PAGE + 1;
        for (int n = first; n <= Math.min(volumes, first + VOLUMES_PAGE - 1); n++) {
            buttons.add(go("领取第 " + n + " 卷" + (n == 1 ? "（结果与榜单）" : ""), "book/" + id + "/" + n));
        }
        paging(buttons, page, pages, p -> "volumes/" + id + "/" + p + "/" + back);
        buttons.add(go("返回", "round/" + id + "/" + back));
        return new Page("第 " + round.sequence() + " 轮战绩书（共 " + volumes + " 卷）", List.of(new Block(List.of(
                line(text("第 1 卷是结果与榜单，之后每卷收录 " + HistoryBookComposer.PARTICIPANTS_PER_VOLUME + " 名参赛者。", Look.ASIDE))))), buttons);
    }

    /**
     * One player's totals. {@code career} is empty for a player with no settled round; {@code name} then names them.
     * The personal best appears only once they hold a place on the board.
     */
    public static Page career(UUID player, String name, Optional<CareerRecord> career) {
        var lines = new ArrayList<Line>();
        String shown = career.map(CareerRecord::playerName).orElse(name);
        lines.add(line(face(player, shown), text(" " + name(shown), Look.KEY)));
        career.ifPresentOrElse(c -> {
            lines.add(line(text("参赛场数 "), text(Long.toString(c.roundsPlayed()), Look.KEY)));
            lines.add(line(text("夺冠次数 "), text(Long.toString(c.wins()), Look.KEY)));
            c.best().ifPresent(best -> lines.add(line(text("个人最快 "), text(LibraryText.precise(best.challengeMillis()), Look.KEY),
                    text("（第 " + best.roundSequence() + " 轮）", Look.ASIDE))));
            lines.add(c.rank().isPresent() ? line(text("当前榜上名次 "), text("第 " + c.rank().getAsInt() + " 名", Look.KEY))
                    : line(text("当前榜上名次 "), text("未上榜", Look.ASIDE)));
            lines.add(line(text("进入过末地 "), text(c.endRounds() + " 轮", Look.KEY)));
            lines.add(line(text("以怪物身份击杀人类 "), text(c.monsterKills() + " 次", Look.KEY)));
        }, () -> lines.add(line(text("还没有参赛记录", Look.ASIDE))));
        return new Page(name(shown) + " 的生涯", List.of(new Block(lines)), List.of(go("返回", "home")));
    }

    /** A query failed or the desk is busy; {@code retry} asks again. */
    public static Page failure(String retry) {
        return new Page("战绩台", List.of(new Block(List.of(line(text("暂时查不到记录，稍后再试", Look.WARNING))))),
                List.of(go("重试", retry), go("返回", "home")));
    }

    // ---- Pieces ---------------------------------------------------------------------------------------------------

    /** The winner's face and name, or why there is none to show. */
    private static List<Span> winner(RoundHistory round, Optional<ParticipantRecord> record) {
        UUID id = round.result().winner();
        if (id == null) return List.of(text("胜者待核实", Look.WARNING));
        String shown = record.map(ParticipantRecord::playerName).orElse("未知玩家");
        var spans = new ArrayList<Span>(List.of(face(id, shown), text(" " + name(shown), Look.KEY)));
        if (!round.trustedWinner()) spans.add(text("（待核实）", Look.WARNING));
        return spans;
    }

    private static void paging(List<Button> buttons, int page, int pages, java.util.function.IntFunction<String> path) {
        if (page > 1) buttons.add(go("上一页", path.apply(page - 1)));
        if (page < pages) buttons.add(go("下一页", path.apply(page + 1)));
    }

    static String name(String name) { return SafeBookText.literal(name, NAME); }
    private static Line line(Span... spans) { return new Line(List.of(spans)); }
    private static Text text(String text) { return new Text(text, Look.PLAIN); }
    private static Text text(String text, Look look) { return new Text(text, look); }
    private static Face face(UUID id, String name) { return new Face(id, name); }
    private static Button go(String label, String path) { return new Button(label, new Go(path)); }
}
