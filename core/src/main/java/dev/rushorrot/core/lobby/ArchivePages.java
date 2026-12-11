package dev.rushorrot.core.lobby;

import java.util.Objects;
import java.util.Optional;

/**
 * Which page the camp's archive (档案区) shows, and where its two paging buttons lead. The pages run in one line:
 * the fastest-clear board, then the latest settled round, then each earlier one. {@code 上一轮} walks toward older
 * rounds, {@code 下一轮} toward newer ones and finally back to the board; neither wraps around.
 *
 * <p>Rounds are found by their sequence through a {@link Seek}, since only the records know which sequences settled.
 */
public final class ArchivePages {
    private ArchivePages() {}

    /** A page of the archive. */
    public sealed interface Page permits Fastest, Round {}
    /** The server's fastest-clear board, the archive's default page. */
    public record Fastest() implements Page {}
    /** One settled round, by its sequence. */
    public record Round(long sequence) implements Page {
        public Round { if (sequence < 1) throw new IllegalArgumentException("Invalid sequence"); }
    }
    public static final Page FASTEST = new Fastest();

    /** A paging button: {@code 上一轮} is {@link #OLDER}, {@code 下一轮} is {@link #NEWER}. */
    public enum Direction { OLDER, NEWER }

    /** Which settled round to read: the latest, the one at a sequence, or the nearest before or after one. */
    public record Seek(Kind kind, long sequence) {
        public enum Kind { LATEST, AT, BEFORE, AFTER }
        public Seek {
            Objects.requireNonNull(kind);
            if (kind == Kind.LATEST ? sequence != 0 : sequence < 1) throw new IllegalArgumentException("Invalid seek");
        }
        public static Seek latest() { return new Seek(Kind.LATEST, 0); }
        public static Seek at(long sequence) { return new Seek(Kind.AT, sequence); }
    }

    /** The round to read for a step from {@code page}; empty when the step leads nowhere, as newer than the board. */
    public static Optional<Seek> seek(Page page, Direction direction) {
        return switch (page) {
            case Fastest ignored -> direction == Direction.OLDER ? Optional.of(Seek.latest()) : Optional.empty();
            case Round round -> Optional.of(new Seek(direction == Direction.OLDER ? Seek.Kind.BEFORE : Seek.Kind.AFTER, round.sequence()));
        };
    }

    /**
     * Where a step from {@code page} lands when the round it looked for does not exist: past the newest round is the
     * board again; anywhere else the line has ended and the page stays.
     */
    public static Optional<Page> withoutRound(Page page, Direction direction) {
        return page instanceof Round && direction == Direction.NEWER ? Optional.of(FASTEST) : Optional.empty();
    }

    /** How the shared archive reads again: the page it shows, by the same seek. */
    public static Optional<Seek> reread(Page page) {
        return page instanceof Round round ? Optional.of(Seek.at(round.sequence())) : Optional.empty();
    }
}
