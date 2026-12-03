package dev.hardrush.core.lobby;

import dev.hardrush.core.lobby.plan.Point;
import dev.hardrush.core.record.ArchiveRound;
import dev.hardrush.core.record.ChampionStand;
import dev.hardrush.core.record.FinisherLook;
import dev.hardrush.core.record.LeaderboardEntry;
import dev.hardrush.core.record.ParticipantRecord;
import dev.hardrush.core.record.RaceTime;
import dev.hardrush.core.record.RecordText;
import dev.hardrush.core.record.RoundHighlights;
import dev.hardrush.core.record.RoundHistory;
import dev.hardrush.core.round.PlayerSkin;
import dev.hardrush.core.round.RoundResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Who stands where in the camp's archive (档案区), and what its title sign reads: pure functions of the records, so the
 * platform only reads them and sends the models.
 *
 * <p>The stands are filled in {@link #order(List) their order}. The board's page puts its first places there. A
 * round's page puts the winner first, dressed as at the winning blow, then the humans who reached the End (earliest
 * first), the other humans (longest alive first) and those who ended as monsters (most kills first). Who ended as a
 * monster is grouped with the monsters even after reaching the End. Whoever does not fit is not shown; the title says
 * how many took part.
 */
public final class ArchiveLineup {
    /** The board's heading, the first line of its title. */
    public static final String BOARD_TITLE = "全服最快通关榜";

    private ArchiveLineup() {}

    /**
     * One model on one stand.
     *
     * @param skin the recorded skin; {@code null} draws the default one
     * @param wear item texts in {@link FinisherLook}'s slot order, an empty slot {@code null}
     */
    public record Figure(UUID playerId, String name, PlayerSkin skin, String subtitle, List<String> wear) {
        public Figure {
            Objects.requireNonNull(playerId); Objects.requireNonNull(name); Objects.requireNonNull(subtitle);
            if (wear.size() != FinisherLook.SLOTS) throw new IllegalArgumentException("A figure wears six slots");
            wear = Collections.unmodifiableList(new ArrayList<>(wear));
        }
    }

    /**
     * What the title slots read: four sign lines, each within what a sign shows at once (about ten wide characters),
     * and the longer text of a text display.
     */
    public record Title(List<String> sign, String display) {
        public Title {
            sign = List.copyOf(sign); Objects.requireNonNull(display);
            if (sign.size() > 4) throw new IllegalArgumentException("A sign has four lines");
        }
    }

    /** A page as the stands show it: the figures in stand order, at most one per stand, and its title. */
    public record Lineup(ArchivePages.Page page, List<Figure> figures, Title title) {
        public Lineup { Objects.requireNonNull(page); figures = List.copyOf(figures); Objects.requireNonNull(title); }
    }

    private static final List<String> BARE = Collections.nCopies(FinisherLook.SLOTS, null);

    // ---- The stands ------------------------------------------------------------------------------------------------

    /**
     * The stands in the order they are filled: higher first; at the same height, nearer the middle of all the stands
     * (their mean {@code x} and {@code z}) first; then by position, so the order never depends on the pack's listing.
     */
    public static List<Point> order(List<Point> slots) {
        if (slots.isEmpty()) return List.of();
        double cx = slots.stream().mapToDouble(Point::x).average().orElseThrow();
        double cz = slots.stream().mapToDouble(Point::z).average().orElseThrow();
        Comparator<Point> order = Comparator.comparingDouble(Point::y).reversed()
                .thenComparingDouble(p -> (p.x() - cx) * (p.x() - cx) + (p.z() - cz) * (p.z() - cz))
                .thenComparingDouble(Point::x).thenComparingDouble(Point::z).thenComparingDouble(Point::yaw);
        return slots.stream().sorted(order).toList();
    }

    // ---- The board -------------------------------------------------------------------------------------------------

    /** The head of the fastest-clear board, one place per stand. */
    public static Lineup board(List<LeaderboardEntry> rows, int stands) {
        var figures = rows.stream().limit(Math.max(0, stands)).map(entry -> new Figure(entry.playerId(), entry.playerName(), entry.skin(),
                "第 " + entry.rank() + " 名 · " + RaceTime.format(entry.challengeMillis()), BARE)).toList();
        var second = rows.isEmpty() ? "还没有通关成绩" : "前 " + figures.size() + " 名";
        var sign = List.of(BOARD_TITLE, second, "", "右键模型看生涯");
        var display = BOARD_TITLE + "\n" + (rows.isEmpty() ? second : "前 " + figures.size() + " 名 · 右键模型查看生涯");
        return new Lineup(ArchivePages.FASTEST, figures, new Title(sign, display));
    }

    // ---- A round ---------------------------------------------------------------------------------------------------

    /** {@code data}'s participants on the stands, in the order described above. */
    public static Lineup round(ArchiveRound data, int stands) {
        var round = data.round();
        var winnerId = round.effectiveWinner().orElse(null);
        var highlights = data.highlights();
        var winner = data.participants().stream().filter(p -> p.playerId().equals(winnerId)).findFirst();
        var ordered = new ArrayList<ParticipantRecord>();
        winner.ifPresent(ordered::add);
        var rest = data.participants().stream().filter(p -> winner.map(w -> w != p).orElse(true)).toList();
        Comparator<ParticipantRecord> names = Comparator.comparing(ParticipantRecord::playerName)
                .thenComparing(p -> p.playerId().toString());
        ordered.addAll(rest.stream().filter(p -> !p.finalRole().isMonster() && p.reachedEnd())
                .sorted(Comparator.comparingLong(ParticipantRecord::firstEndNanos).thenComparing(names)).toList());
        ordered.addAll(rest.stream().filter(p -> !p.finalRole().isMonster() && !p.reachedEnd())
                .sorted(Comparator.comparingLong(ParticipantRecord::humanNanos).reversed().thenComparing(names)).toList());
        ordered.addAll(rest.stream().filter(p -> p.finalRole().isMonster())
                .sorted(Comparator.comparingInt(ParticipantRecord::monsterKills).reversed().thenComparing(names)).toList());
        var figures = new ArrayList<Figure>();
        for (var p : ordered.stream().limit(Math.max(0, stands)).toList()) {
            boolean won = p.playerId().equals(winnerId);
            var wear = won ? ChampionStand.wear(p.playerId(), data.finisher()) : BARE;
            figures.add(new Figure(p.playerId(), p.playerName(), p.skin(), subtitle(p, won, round, highlights), wear));
        }
        return new Lineup(new ArchivePages.Round(round.sequence()), figures, roundTitle(data));
    }

    /**
     * One short line under a participant's name, the most telling first: the winner and the time (marked in doubt like
     * the podium's when it is); a title of the round; having reached the End; the humans killed as a monster; otherwise
     * how long they lived as a human, or that they ended as a monster.
     */
    static String subtitle(ParticipantRecord p, boolean won, RoundHistory round, RoundHighlights highlights) {
        if (won) return "胜者 · " + RaceTime.format(round.challengeMillis()) + doubt(round);
        var title = title(p, highlights);
        if (title.isPresent()) return title.get();
        if (p.reachedEnd()) return "到过末地";
        if (p.finalRole().isMonster() && p.monsterKills() > 0) return "猎杀 " + p.monsterKills() + " 人";
        if (p.finalRole().isMonster()) return "以怪物身份结束";
        return "人类存活 " + RecordText.clock(p.humanMillis());
    }

    /** The first title {@code p} holds, in the score card's order. */
    private static Optional<String> title(ParticipantRecord p, RoundHighlights highlights) {
        if (holds(highlights.endPioneer(), p)) return Optional.of("末地先锋");
        if (holds(highlights.dragonSlayer(), p)) return Optional.of("屠龙功臣");
        if (holds(highlights.topHunter(), p)) return Optional.of("头号猎手");
        if (holds(highlights.mostRevived(), p)) return Optional.of("九死一生");
        return Optional.empty();
    }

    private static boolean holds(Optional<ParticipantRecord> holder, ParticipantRecord p) {
        return holder.map(h -> h.playerId().equals(p.playerId())).orElse(false);
    }

    /**
     * The round's number, result, time and how many took part, e.g. {@code 第 12 轮 / 胜利 / 用时 0:37:12 / 共 8 人参赛}.
     * A time in doubt is marked as on the podium: on the sign, after the result, since the time's line has no room
     * left; on a text display, after the time.
     */
    static Title roundTitle(ArchiveRound data) {
        var round = data.round();
        var result = result(round);
        var time = "用时 " + RecordText.clock(round.challengeMillis());
        var count = "共 " + data.participants().size() + " 人参赛";
        var heading = "第 " + round.sequence() + " 轮";
        return new Title(List.of(heading, result + doubt(round), time, count),
                heading + " · " + result + "\n用时 " + RaceTime.format(round.challengeMillis()) + doubt(round) + "\n" + count);
    }

    /** The podium's mark of a time in doubt ({@link ChampionStand#subtitle()}), or nothing. */
    private static String doubt(RoundHistory round) { return round.timingUncertain() ? "（计时存疑）" : ""; }

    /** One word for the result: a won round, a failed one, one an administrator stopped, or one whose result was voided. */
    public static String result(RoundHistory round) {
        if (round.voided()) return "成绩已作废";
        return switch (round.result().kind()) { case COMPLETED -> "胜利"; case FAILED -> "失败"; case ABORTED -> "中止"; };
    }
}
