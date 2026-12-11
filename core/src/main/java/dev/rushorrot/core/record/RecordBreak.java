package dev.rushorrot.core.record;

import java.util.Objects;
import java.util.OptionalLong;

/**
 * What a settled round's clear did to the records when it was played, judged only against eligible clears of earlier
 * rounds (by sequence): later rounds never take it away. A server record outranks the winner's own: beating the server's
 * fastest clear is necessarily beating one's own too.
 *
 * @param kind           the strongest thing the clear did
 * @param millis         the round's clear time in milliseconds; 0 for {@link Kind#NONE}
 * @param fasterByMillis how much faster than the previous best it was, for {@link Kind#NEW_RECORD} and a
 *                       {@link Kind#PERSONAL_BEST} that beat an earlier clear; empty otherwise (a first clear)
 */
public record RecordBreak(Kind kind, long millis, OptionalLong fasterByMillis) {
    public enum Kind {
        /** Not an eligible clear, or slower than (or equal to) both the server's and the winner's earlier best. */
        NONE,
        /** The server's first eligible clear. */
        FIRST_RECORD,
        /** Strictly faster than every earlier eligible clear on the server. */
        NEW_RECORD,
        /** No server record, but strictly faster than the winner's own earlier clears, or the winner's first. */
        PERSONAL_BEST
    }

    public static final RecordBreak NONE = new RecordBreak(Kind.NONE, 0, OptionalLong.empty());

    public RecordBreak {
        Objects.requireNonNull(kind); Objects.requireNonNull(fasterByMillis);
        if (millis < 0) throw new IllegalArgumentException("Negative clear time");
        if (fasterByMillis.isPresent() && fasterByMillis.getAsLong() <= 0) throw new IllegalArgumentException("Not faster");
        boolean valid = switch (kind) {
            case NONE -> millis == 0 && fasterByMillis.isEmpty();
            case FIRST_RECORD -> fasterByMillis.isEmpty();
            case NEW_RECORD -> fasterByMillis.isPresent();
            case PERSONAL_BEST -> true;
        };
        if (!valid) throw new IllegalArgumentException("Inconsistent record break: " + kind);
    }

    /**
     * Judges a clear of {@code millis} against the bests before it.
     *
     * @param eligible       whether the clear stands on the board at all ({@link RoundHistory#leaderboardEligible})
     * @param serverBest     the fastest eligible clear of any earlier round, if any
     * @param personalBest   the winner's own fastest eligible clear of an earlier round, if any
     */
    public static RecordBreak judge(boolean eligible, long millis, OptionalLong serverBest, OptionalLong personalBest) {
        Objects.requireNonNull(serverBest); Objects.requireNonNull(personalBest);
        if (millis < 0) throw new IllegalArgumentException("Negative clear time");
        if (!eligible) return NONE;
        if (serverBest.isEmpty()) return new RecordBreak(Kind.FIRST_RECORD, millis, OptionalLong.empty());
        if (millis < serverBest.getAsLong()) return new RecordBreak(Kind.NEW_RECORD, millis, OptionalLong.of(serverBest.getAsLong() - millis));
        if (personalBest.isEmpty()) return new RecordBreak(Kind.PERSONAL_BEST, millis, OptionalLong.empty());
        if (millis < personalBest.getAsLong())
            return new RecordBreak(Kind.PERSONAL_BEST, millis, OptionalLong.of(personalBest.getAsLong() - millis));
        return NONE;
    }

    /** The round set a new fastest clear for the server: its first, or one strictly faster than every earlier one. */
    public boolean serverRecord() { return kind == Kind.FIRST_RECORD || kind == Kind.NEW_RECORD; }

    /** The title everyone sees for a server record; empty text for the winner's own best, which is a subtitle alone. */
    public String title() {
        return switch (kind) {
            case FIRST_RECORD -> "首个纪录";
            case NEW_RECORD -> "新纪录";
            case PERSONAL_BEST, NONE -> "";
        };
    }

    /** The line under {@link #title()}, e.g. {@code 快了 1.250 秒}. */
    public String subtitle() {
        return switch (kind) {
            case FIRST_RECORD -> "用时 " + RaceTime.format(millis);
            case NEW_RECORD -> "快了 " + seconds(fasterByMillis.getAsLong()) + " 秒";
            case PERSONAL_BEST -> fasterByMillis.isPresent()
                    ? "刷新个人最快，快了 " + seconds(fasterByMillis.getAsLong()) + " 秒"
                    : "首个个人成绩 · 用时 " + RaceTime.format(millis);
            case NONE -> "";
        };
    }

    /** Milliseconds as seconds to the millisecond, {@code 1.250}. */
    static String seconds(long millis) {
        var fraction = Long.toString(millis % 1_000);
        return millis / 1_000 + "." + "0".repeat(3 - fraction.length()) + fraction;
    }
}
