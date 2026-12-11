package dev.rushorrot.core.record;

import dev.rushorrot.core.config.Difficulty;
import dev.rushorrot.core.config.GameMode;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundResult;
import java.util.Locale;

/**
 * Player wording of the records: the TAB list, the history book and the camp's record desk (docs/plan/玩家消息文案.md,
 * N2). Identifiers, reason codes and fingerprints stay in {@code HistoryQueries}, which serves the operator commands.
 * Clear times use {@link RaceTime}; everything else that is a duration reads as a {@link #clock}.
 */
public final class RecordText {
    private RecordText() {}

    /** Elapsed time as players read it: {@code h:mm:ss}. */
    public static String clock(long millis) {
        if (millis < 0) throw new IllegalArgumentException("Negative duration");
        long seconds = millis / 1000;
        return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    public static String mode(GameMode mode) { return mode == GameMode.NORMAL ? "普通模式" : "极限挑战"; }

    public static String outcome(RoundResult result) {
        return switch (result.kind()) { case COMPLETED -> "挑战成功"; case FAILED -> "挑战失败"; case ABORTED -> "本轮已中止"; };
    }

    /** A round's result as players read it: {@link #outcome(RoundResult)}, unless an administrator voided it. */
    public static String outcome(RoundHistory round) { return round.voided() ? "成绩已作废" : outcome(round.result()); }

    /** The one-word result a list of rounds shows. */
    public static String shortOutcome(RoundHistory round) {
        if (round.voided()) return "已作废";
        return switch (round.result().kind()) { case COMPLETED -> "成功"; case FAILED -> "失败"; case ABORTED -> "中止"; };
    }

    /** What a voided round's records say in place of its winner and time. */
    public static final String VOIDED = "管理员作废了这一轮的成绩：不计入最快榜和冠军，参赛记录照常保留";

    public static String difficulty(Difficulty difficulty) {
        return switch (difficulty) { case EASY -> "简单"; case NORMAL -> "普通"; case HARD -> "困难"; };
    }

    /** How a participant left the round, as a roster states it after "最终". */
    public static String finalRole(ParticipantRole role) {
        return switch (role) {
            case HUMAN_ACTIVE, HUMAN_RESPAWNING -> "是人类";
            case MONSTER_LOBBY, MONSTER_DEPLOYED -> "是怪物";
            case WITHDRAWN -> "退出本轮";
            case DISQUALIFIED -> "被取消资格";
            case LOBBY, TRANSITION_PENDING -> "未参赛";
        };
    }

    /** A roster line after the player's name: time alive as a human, the End, deaths and revivals, the final role. */
    public static String rosterStats(ParticipantRecord p) {
        return "人类 " + clock(p.humanMillis()) + " · " + (p.reachedEnd() ? "到过末地" : "没到末地")
                + " · 阵亡 " + p.deathCount() + " · 复生 " + p.revivalCount() + " · 最终" + finalRole(p.finalRole());
    }
}
