package dev.hardrush.core.record;

import dev.hardrush.core.config.Difficulty;
import dev.hardrush.core.config.GameMode;
import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.RoundResult;
import java.util.Locale;

/**
 * Player wording of the records (docs/plan/玩家消息文案.md, N2): the camp's history desk, the TAB list and the
 * history books. Identifiers, reason codes, fingerprints and raw milliseconds stay in {@code HistoryQueries}, which
 * serves the operator commands.
 */
public final class LibraryText {
    private LibraryText() {}

    /** Elapsed time as players read it at a glance: {@code h:mm:ss}. */
    public static String clock(long millis) {
        if (millis < 0) throw new IllegalArgumentException("Negative duration");
        long seconds = millis / 1000;
        return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    /**
     * A recorded time to the millisecond, {@code h:mm:ss.SSS}: board places compare whole milliseconds, so two times
     * that rank apart never read the same.
     */
    public static String precise(long millis) {
        if (millis < 0) throw new IllegalArgumentException("Negative duration");
        return clock(millis) + String.format(Locale.ROOT, ".%03d", millis % 1000);
    }

    public static String mode(GameMode mode) { return mode == GameMode.NORMAL ? "普通模式" : "极限挑战"; }

    public static String outcome(RoundResult result) {
        return switch (result.kind()) { case COMPLETED -> "挑战成功"; case FAILED -> "挑战失败"; case ABORTED -> "本轮已中止"; };
    }

    /** The one-word result of a round in a list. */
    public static String verdict(RoundResult result) {
        return switch (result.kind()) { case COMPLETED -> "成功"; case FAILED -> "失败"; case ABORTED -> "中止"; };
    }

    public static String difficulty(Difficulty difficulty) {
        return switch (difficulty) { case EASY -> "简单"; case NORMAL -> "普通"; case HARD -> "困难"; };
    }

    /** What a participant was when the round ended. */
    public static String finalRole(ParticipantRole role) {
        return switch (role) {
            case HUMAN_ACTIVE, HUMAN_RESPAWNING -> "人类";
            case MONSTER_LOBBY, MONSTER_DEPLOYED -> "怪物";
            case WITHDRAWN -> "退出本轮";
            case DISQUALIFIED -> "被取消资格";
            case LOBBY, TRANSITION_PENDING -> "未参赛";
        };
    }

    public static String title(RoundHighlight.Title title) {
        return switch (title) {
            case END_PIONEER -> "末地先锋";
            case DRAGON_SLAYER -> "屠龙功臣";
            case TOP_HUNTER -> "头号猎手";
            case NINE_LIVES -> "九死一生";
        };
    }

    /** What earned the title, from {@link RoundHighlight#value()}. */
    public static String feat(RoundHighlight highlight) {
        double value = highlight.value();
        return switch (highlight.title()) {
            case END_PIONEER -> "最早进入末地 · " + precise((long) (value / 1_000_000));
            case DRAGON_SLAYER -> "对末影龙造成 " + String.format(Locale.ROOT, "%.1f", value) + " 点伤害";
            case TOP_HUNTER -> "以怪物身份击杀人类 " + (long) value + " 次";
            case NINE_LIVES -> "复生 " + (long) value + " 次";
        };
    }

    /** How many pages {@code total} rows fill, {@code size} to a page; an empty list still shows one page. */
    public static int pages(long total, int size) {
        if (total < 0 || size < 1) throw new IllegalArgumentException("Invalid page bounds");
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, (total + size - 1) / size));
    }

    /** {@code page} (from 1) moved into the pages {@code total} rows fill. */
    public static int clampPage(long page, long total, int size) {
        return (int) Math.max(1, Math.min(page, pages(total, size)));
    }
}
