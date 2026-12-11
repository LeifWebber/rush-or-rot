package dev.rushorrot.core.book;

import dev.rushorrot.core.api.BookPort;
import dev.rushorrot.core.book.BookPage.Face;
import dev.rushorrot.core.book.BookPage.Hover;
import dev.rushorrot.core.book.BookPage.Line;
import dev.rushorrot.core.book.BookPage.Span;
import dev.rushorrot.core.book.BookPage.Text;
import dev.rushorrot.core.book.BookPage.Tone;
import dev.rushorrot.core.book.BookPage.TurnTo;
import dev.rushorrot.core.record.LeaderboardEntry;
import dev.rushorrot.core.record.ParticipantRecord;
import dev.rushorrot.core.record.RaceTime;
import dev.rushorrot.core.record.RecordText;
import dev.rushorrot.core.record.RoundHighlights;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.record.RoundResultText;
import dev.rushorrot.core.round.RoundResult;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * A round's report (第 N 轮战报): at most four fixed pages, one subject each, laid out row by row rather than flowed.
 * <ol>
 *   <li>谁赢了: the result, the winner and their time, whether it is a new server record, a summary and page links.</li>
 *   <li>本轮高光: the round's standout players; left out when there are none.</li>
 *   <li>最快通关榜: the head of the server's board when the book is composed, and the reader's own best.</li>
 *   <li>参赛名单: one row per participant, with a short tag and a tooltip of their numbers; the desk has the rest.</li>
 * </ol>
 * The board page makes every copy personal, so a report is composed for one reader. Wording never says "last round":
 * a book outlives the moment it was handed out, so it names its round.
 */
public final class HistoryBookComposer {
    /** Places of the board a report shows. */
    public static final int BOARD_SIZE = 5;
    /**
     * Whether rows show players' heads inline. The one switch for the whole layout: if a vanilla client draws heads in
     * books badly, turning it off gives the same pages with names alone.
     */
    public static final boolean INLINE_HEADS = true;
    /** Estimated flat JSON per page this composer allows, below vanilla's 32767 ({@code WrittenBookContent.PAGE_LENGTH}). */
    static final int PAGE_JSON_BUDGET = 30_000;
    private static final int NAME_LENGTH = 64;
    private static final int SPACE = SafeBookText.width(" ", false);
    private static final int ROSTER_ROWS = BookPage.MAX_LINES - 1;

    private HistoryBookComposer() { }

    public static BookPort.Book compose(ReportFacts facts) { return compose(facts, INLINE_HEADS); }

    /** {@code heads} chooses the layout with inline heads or the one with names alone. */
    public static BookPort.Book compose(ReportFacts facts, boolean heads) {
        var round = facts.round();
        var highlights = RoundHighlights.of(round, facts.participants());
        boolean starred = highlights.endPioneer().isPresent() || highlights.dragonSlayer().isPresent()
                || highlights.topHunter().isPresent() || highlights.mostRevived().isPresent();
        int highlightsPage = starred ? 2 : 0;
        int boardPage = starred ? 3 : 2;
        int rosterPage = boardPage + 1;
        var rows = new Rows(heads);
        var pages = new ArrayList<BookPage>();
        pages.add(front(facts, rows, highlightsPage, boardPage, rosterPage));
        if (starred) pages.add(highlights(highlights, round, rows));
        pages.add(board(facts, rows));
        pages.add(roster(facts, rows));
        String title = "第 " + round.sequence() + " 轮战报";
        return new BookPort.Book(round.roundId(), round.sequence(), Math.toIntExact(round.edition()), title, "怪猎速通",
                pages.stream().map(HistoryBookComposer::withinBudget).toList());
    }

    // ---- 第 1 页 · 谁赢了 -----------------------------------------------------------------------------------------

    private static BookPage front(ReportFacts facts, Rows rows, int highlightsPage, int boardPage, int rosterPage) {
        var round = facts.round();
        var lines = new ArrayList<Line>();
        lines.add(new Line(new Text("第 " + round.sequence() + " 轮", Tone.HEADING, true)));
        if (round.edition() > 1) lines.add(new Line(new Text("成绩经第 " + (round.edition() - 1) + " 次修订", Tone.ASIDE)));
        lines.add(Line.BLANK);
        var kind = round.result().kind();
        if (round.voided()) {
            lines.add(new Line(new Text("成 绩 已 作 废", Tone.FAILURE, true)));
            lines.add(Line.BLANK);
            lines.addAll(wrap(RecordText.VOIDED, Tone.ASIDE));
        } else switch (kind) {
            case COMPLETED -> {
                lines.add(new Line(new Text("挑 战 成 功", Tone.SUCCESS, true)));
                lines.add(Line.BLANK);
                var winner = round.effectiveWinner().flatMap(id -> find(facts.participants(), id));
                if (winner.isPresent()) {
                    lines.add(rows.who(winner.get(), Tone.WINNER, true, 0, details(winner.get(), round)));
                } else if (round.effectiveWinner().isPresent()) {
                    lines.add(new Line(new Text("胜者记录缺失", Tone.ASIDE)));
                } else {
                    lines.add(new Line(new Text("胜者有待管理员核实", Tone.ASIDE)));
                }
                lines.add(new Line(new Text("用时 ", Tone.PLAIN), new Text(RaceTime.format(round.challengeMillis()), Tone.PLAIN, true)));
                if (facts.newRecord()) lines.add(new Line(new Text("新的最快纪录", Tone.RECORD, true)));
                if (round.timingUncertain()) lines.add(new Line(new Text("计时存疑，不计入榜单", Tone.ASIDE)));
            }
            case FAILED, ABORTED -> {
                lines.add(new Line(new Text(kind == RoundResult.Kind.FAILED ? "未 能 屠 龙" : "本 轮 中 止", Tone.FAILURE, true)));
                lines.add(Line.BLANK);
                lines.addAll(wrap(RoundResultText.reason(round.result()), Tone.ASIDE));
                lines.add(new Line(new Text("历时 " + RaceTime.format(round.challengeMillis()), Tone.PLAIN)));
                if (round.timingUncertain()) lines.add(new Line(new Text("计时存疑", Tone.ASIDE)));
            }
        }
        lines.add(Line.BLANK);
        long entered = facts.participants().size();
        long reachedEnd = facts.participants().stream().filter(ParticipantRecord::reachedEnd).count();
        var summary = new Text(entered + " 人参赛 · " + reachedEnd + " 人到过末地", Tone.ASIDE);
        if (summary.width() <= SafeBookText.LINE_WIDTH) lines.add(new Line(summary));
        else {
            lines.add(new Line(new Text(entered + " 人参赛", Tone.ASIDE)));
            lines.add(new Line(new Text(reachedEnd + " 人到过末地", Tone.ASIDE)));
        }
        lines.add(Line.BLANK);
        var links = new ArrayList<Span>();
        if (highlightsPage > 0) link(links, "[高光]", highlightsPage);
        link(links, "[榜单]", boardPage);
        link(links, "[名单]", rosterPage);
        lines.add(new Line(links));
        return page(lines);
    }

    private static void link(List<Span> links, String label, int page) {
        if (!links.isEmpty()) links.add(new Text(" ", Tone.PLAIN));
        links.add(new Text(label, Tone.LINK, false, Optional.of(new TurnTo(page))));
    }

    // ---- 第 2 页 · 本轮高光 ---------------------------------------------------------------------------------------

    private static BookPage highlights(RoundHighlights highlights, RoundHistory round, Rows rows) {
        var lines = new ArrayList<Line>();
        lines.add(new Line(new Text("本轮高光", Tone.HEADING, true)));
        star(lines, rows, round, "末地先锋", highlights.endPioneer(), p -> RecordText.clock(p.firstEndNanos() / 1_000_000));
        star(lines, rows, round, "屠龙功臣", highlights.dragonSlayer(), p -> "龙伤 " + Math.round(p.firstDragonDamage()));
        star(lines, rows, round, "头号猎手", highlights.topHunter(), p -> "猎杀 " + p.monsterKills() + " 人");
        star(lines, rows, round, "九死一生", highlights.mostRevived(), p -> "复生 " + p.revivalCount() + " 次");
        return page(lines);
    }

    private static void star(List<Line> lines, Rows rows, RoundHistory round, String title, Optional<ParticipantRecord> holder,
            Function<ParticipantRecord, String> fact) {
        if (holder.isEmpty()) return;
        var p = holder.get();
        lines.add(Line.BLANK);
        lines.add(new Line(new Text(title, Tone.HEADING), new Text(" · " + fact.apply(p), Tone.ASIDE)));
        lines.add(rows.who(p, Tone.PLAIN, false, 0, details(p, round)));
    }

    // ---- 第 3 页 · 最快通关榜 -------------------------------------------------------------------------------------

    private static BookPage board(ReportFacts facts, Rows rows) {
        var lines = new ArrayList<Line>();
        lines.add(new Line(new Text("最快通关榜", Tone.HEADING, true)));
        if (facts.fastest().isEmpty()) lines.add(new Line(new Text("暂无上榜成绩", Tone.ASIDE)));
        for (LeaderboardEntry entry : facts.fastest()) {
            boolean first = entry.rank() == 1;
            boolean self = entry.playerId().equals(facts.readerId());
            var rank = new Text(entry.rank() + " ", first ? Tone.RECORD : Tone.PLAIN, true);
            lines.add(rows.named(List.of(rank), entry.playerId(), entry.playerName(), entry.skin(),
                    first ? Tone.RECORD : Tone.PLAIN, self, 0, Optional.empty()));
            lines.add(new Line(new Text("    " + RaceTime.format(entry.challengeMillis()), Tone.ASIDE, false,
                    Optional.of(new Hover(List.of("第 " + entry.round().sequence() + " 轮通关"))))));
        }
        lines.add(Line.BLANK);
        var best = facts.reader().flatMap(career -> career.personalBest());
        lines.add(new Line(new Text("你的最快 ", Tone.HEADING),
                new Text(best.map(round -> RaceTime.format(round.challengeMillis())).orElse("暂无上榜成绩"), Tone.PLAIN, best.isPresent())));
        long championships = facts.reader().map(career -> career.championships()).orElse(0L);
        String standing = facts.reader().flatMap(career -> career.rank()).map(rank -> "第 " + rank + " 名 · ").orElse("");
        lines.add(new Line(new Text(standing + "夺冠 " + championships + " 次", Tone.ASIDE)));
        return page(lines);
    }

    // ---- 第 4 页 · 参赛名单 ---------------------------------------------------------------------------------------

    /**
     * The roster, ordered by how far each player got: the winner, then whoever reached the End, then the longest time
     * alive as a human, then by name (and ID, so the order never depends on the store's).
     */
    static List<ParticipantRecord> rosterOrder(RoundHistory round, List<ParticipantRecord> participants) {
        UUID winner = round.effectiveWinner().orElse(null);
        return participants.stream().sorted(Comparator
                .comparing((ParticipantRecord p) -> !p.playerId().equals(winner))
                .thenComparing(p -> !p.reachedEnd())
                .thenComparing(Comparator.comparingLong(ParticipantRecord::humanNanos).reversed())
                .thenComparing(p -> p.playerName().toLowerCase(Locale.ROOT))
                .thenComparing(p -> p.playerId().toString())).toList();
    }

    /**
     * The one word that sums up a player's round, first that applies: the winner's time, reached the End, humans
     * hunted as a monster, revivals, left or disqualified, and otherwise how the round left them.
     */
    static String tag(RoundHistory round, ParticipantRecord p) {
        if (round.effectiveWinner().map(p.playerId()::equals).orElse(false)) return RecordText.clock(round.challengeMillis());
        if (p.reachedEnd()) return "到过末地";
        if (p.monsterKills() > 0) return "猎杀 " + p.monsterKills() + " 人";
        if (p.revivalCount() > 0) return "复生 " + p.revivalCount() + " 次";
        return switch (p.finalRole()) {
            case WITHDRAWN -> "已退出";
            case DISQUALIFIED -> "取消资格";
            case HUMAN_ACTIVE -> "坚持到底";
            case HUMAN_RESPAWNING -> "阵亡";
            case MONSTER_LOBBY, MONSTER_DEPLOYED -> "化身怪物";
            case LOBBY, TRANSITION_PENDING -> "未出发";
        };
    }

    private static BookPage roster(ReportFacts facts, Rows rows) {
        var round = facts.round();
        var ordered = rosterOrder(round, facts.participants());
        var lines = new ArrayList<Line>();
        lines.add(new Line(new Text("参赛名单 · " + ordered.size() + " 人", Tone.HEADING, true)));
        if (ordered.isEmpty()) lines.add(new Line(new Text("这一轮没有参赛记录", Tone.ASIDE)));
        // Every row fits when they all do; otherwise two rows give way to the note pointing at the desk.
        int shown = ordered.size() <= ROSTER_ROWS ? ordered.size() : ROSTER_ROWS - 2;
        for (var p : ordered.subList(0, shown)) {
            boolean won = round.effectiveWinner().map(p.playerId()::equals).orElse(false);
            var tag = new Text(" " + tag(round, p), won ? Tone.WINNER : Tone.ASIDE);
            lines.add(rows.who(p, won ? Tone.WINNER : Tone.PLAIN, won, tag.width(), details(p, round)).append(tag));
        }
        if (shown < ordered.size()) {
            lines.add(new Line(new Text("还有 " + (ordered.size() - shown) + " 人", Tone.ASIDE)));
            lines.add(new Line(new Text("完整名单见营地战绩台", Tone.ASIDE)));
        }
        return page(lines);
    }

    /** A player's numbers for a tooltip: plain lines, their full name first. */
    private static Hover details(ParticipantRecord p, RoundHistory round) {
        var lines = new ArrayList<String>();
        lines.add(SafeBookText.literal(p.playerName(), NAME_LENGTH));
        if (round.effectiveWinner().map(p.playerId()::equals).orElse(false)) {
            lines.add("通关用时 " + RaceTime.format(round.challengeMillis()));
        }
        lines.add("人类存活 " + RecordText.clock(p.humanMillis()));
        if (p.reachedEnd()) lines.add("首次进入末地 " + RecordText.clock(p.firstEndNanos() / 1_000_000));
        lines.add("阵亡 " + p.deathCount() + " 次 · 复生 " + p.revivalCount() + " 次");
        lines.add("完成进度 " + p.advancementCount() + " 个");
        return new Hover(lines);
    }

    // ---- Pieces ---------------------------------------------------------------------------------------------------

    /** Rows naming a player, with or without their head. */
    private record Rows(boolean heads) {
        Line who(ParticipantRecord p, Tone tone, boolean bold, int reserved, Hover hover) {
            return named(List.of(), p.playerId(), p.playerName(), p.skin(), tone, bold, reserved, Optional.of(hover));
        }

        /** {@code before}, the head, then the name cut to leave {@code reserved} pixels for what follows on the row. */
        Line named(List<Span> before, UUID id, String rawName, dev.rushorrot.core.round.PlayerSkin skin, Tone tone, boolean bold,
                int reserved, Optional<Hover> hover) {
            var spans = new ArrayList<>(before);
            String name = SafeBookText.literal(rawName, NAME_LENGTH);
            int used = before.stream().mapToInt(Span::width).sum() + reserved;
            String prefix = "";
            if (heads) {
                spans.add(new Face(id, name, skin));
                used += SafeBookText.HEAD_WIDTH;
                prefix = " ";
                used += SPACE;
            }
            String shown = SafeBookText.fit(name, SafeBookText.LINE_WIDTH - used, bold);
            spans.add(new Text(prefix + shown, tone, bold, hover.map(BookPage.Action.class::cast)));
            return new Line(spans);
        }
    }

    /** {@code text} broken into rows that each fit the page. */
    private static List<Line> wrap(String text, Tone tone) {
        var lines = new ArrayList<Line>();
        var row = new StringBuilder();
        for (int index = 0; index < text.length(); ) {
            int point = text.codePointAt(index);
            index += Character.charCount(point);
            String candidate = row + new String(Character.toChars(point));
            if (!row.isEmpty() && SafeBookText.width(candidate, false) > SafeBookText.LINE_WIDTH) {
                lines.add(new Line(new Text(row.toString().strip(), tone)));
                row.setLength(0);
                if (point == ' ') continue;
            }
            row.appendCodePoint(point);
        }
        if (!row.toString().isBlank()) lines.add(new Line(new Text(row.toString().strip(), tone)));
        return lines;
    }

    /** A page of {@code lines}, giving up blank rows from the bottom when there are more than a page holds. */
    private static BookPage page(List<Line> lines) {
        var rows = new ArrayList<>(lines);
        for (int index = rows.size() - 1; index >= 0 && rows.size() > BookPage.MAX_LINES; index--) {
            if (rows.get(index).spans().isEmpty()) rows.remove(index);
        }
        return new BookPage(rows.stream().map(HistoryBookComposer::shrink).toList());
    }

    /**
     * {@code line} cut to the page width from its end, should absurd numbers make it wider: the client must never wrap a
     * row onto a line the page does not have.
     */
    private static Line shrink(Line line) {
        var spans = new ArrayList<>(line.spans());
        for (int index = spans.size() - 1; index >= 0 && new Line(spans).width() > SafeBookText.LINE_WIDTH; index--) {
            if (!(spans.get(index) instanceof Text text)) continue;
            int excess = new Line(spans).width() - SafeBookText.LINE_WIDTH;
            String cut = SafeBookText.fit(text.text(), Math.max(0, text.width() - excess), text.bold());
            if (SafeBookText.width(cut, text.bold()) < text.width()) spans.set(index, new Text(cut, text.tone(), text.bold(), text.action()));
            else spans.remove(index);
        }
        var result = new Line(spans);
        if (result.width() > SafeBookText.LINE_WIDTH) throw new IllegalStateException("A book row is wider than the page");
        return result;
    }

    /** {@code page}, with the largest skins dropped (default heads) until its estimated JSON fits the budget. */
    private static BookPage withinBudget(BookPage page) {
        var current = page;
        while (current.estimatedJsonLength() > PAGE_JSON_BUDGET) {
            Face largest = null;
            for (var line : current.lines()) {
                for (var span : line.spans()) {
                    if (span instanceof Face face && face.skin() != null && (largest == null || skinSize(face) > skinSize(largest))) largest = face;
                }
            }
            if (largest == null) throw new IllegalStateException("Book page exceeds its JSON budget");
            Face strip = largest;
            current = new BookPage(current.lines().stream().map(line -> new Line(line.spans().stream()
                    .map(span -> span == strip ? strip.withoutSkin() : span).toList())).toList());
        }
        return current;
    }

    private static int skinSize(Face face) {
        return face.skin().value().length() + (face.skin().signature() == null ? 0 : face.skin().signature().length());
    }

    private static Optional<ParticipantRecord> find(List<ParticipantRecord> participants, UUID id) {
        return participants.stream().filter(p -> p.playerId().equals(id)).findFirst();
    }
}
