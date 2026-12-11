package dev.rushorrot.core.book;

import dev.rushorrot.core.round.PlayerSkin;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One page of a server-composed written book, independent of the platform: rows of styled spans, each row drawn on one
 * line of the vanilla book. The platform renders every {@link Text} as a literal component — never parsing markup,
 * selectors or legacy codes — and maps each {@link Tone} to a colour, so wording stays in core and colours in the
 * platform. Player names must already have passed {@link SafeBookText#literal}.
 *
 * <p>A page holds at most {@link #MAX_LINES} rows, each at most {@link SafeBookText#LINE_WIDTH} wide by the estimate of
 * {@link SafeBookText#width}, so the client never wraps a row onto a fifteenth line.
 */
public record BookPage(List<Line> lines) {
    /** Rows the vanilla book shows: {@code BookViewScreen.TEXT_HEIGHT} 128 over a 9-pixel line. */
    public static final int MAX_LINES = 14;
    /** Lines a hover tooltip may hold. */
    public static final int MAX_HOVER_LINES = 8;
    private static final int MAX_SPANS = 16;
    private static final int MAX_TEXT = 256;

    public BookPage {
        lines = List.copyOf(lines);
        if (lines.isEmpty() || lines.size() > MAX_LINES) throw new IllegalArgumentException("A book page holds 1 to 14 lines");
    }

    public BookPage(Line... lines) { this(List.of(lines)); }

    /** What a span means on the page; the platform picks the colour. */
    public enum Tone {
        /** Ordinary text. */
        PLAIN,
        /** Secondary detail: counts, notes, explanations. */
        ASIDE,
        /** A page or section heading. */
        HEADING,
        /** The round was won. */
        SUCCESS,
        /** The round failed or was aborted. */
        FAILURE,
        /** The round's winner. */
        WINNER,
        /** A record: the server's fastest clear, a first place. */
        RECORD,
        /** Something to click. */
        LINK
    }

    /** One row; no spans is a blank row. */
    public record Line(List<Span> spans) {
        public Line {
            spans = List.copyOf(spans);
            if (spans.size() > MAX_SPANS) throw new IllegalArgumentException("Too many spans on a book line");
        }
        public Line(Span... spans) { this(List.of(spans)); }
        public static final Line BLANK = new Line(List.of());

        /** This row with {@code span} added at its end. */
        public Line append(Span span) {
            var all = new java.util.ArrayList<>(spans);
            all.add(Objects.requireNonNull(span));
            return new Line(all);
        }

        /** Estimated width in pixels, see {@link SafeBookText#width}. */
        public int width() {
            int total = 0;
            for (var span : spans) total += span.width();
            return total;
        }
    }

    public sealed interface Span permits Text, Face {
        /** Estimated width in pixels. */
        int width();
    }

    /**
     * Literal text in one tone. {@code action} is what clicking or hovering it does.
     */
    public record Text(String text, Tone tone, boolean bold, Optional<Action> action) implements Span {
        public Text {
            Objects.requireNonNull(text); Objects.requireNonNull(tone); Objects.requireNonNull(action);
            if (text.isEmpty() || text.length() > MAX_TEXT || !SafeBookText.isLiteral(text)) throw new IllegalArgumentException("Unsafe book text");
        }
        public Text(String text, Tone tone) { this(text, tone, false, Optional.empty()); }
        public Text(String text, Tone tone, boolean bold) { this(text, tone, bold, Optional.empty()); }
        @Override public int width() { return SafeBookText.width(text, bold); }
    }

    /**
     * A player's head in their recorded skin; {@code skin} is null for the default skin the client derives from the ID.
     * {@code name} goes only into the head's profile, never onto the page.
     */
    public record Face(UUID playerId, String name, PlayerSkin skin) implements Span {
        public Face {
            Objects.requireNonNull(playerId); Objects.requireNonNull(name);
            if (name.length() > 64) throw new IllegalArgumentException("Face name too long");
        }
        @Override public int width() { return SafeBookText.HEAD_WIDTH; }
        public Face withoutSkin() { return new Face(playerId, name, null); }
    }

    public sealed interface Action permits TurnTo, Hover {}

    /** Turns the book to {@code page}, counted from 1. */
    public record TurnTo(int page) implements Action {
        public TurnTo {
            if (page < 1 || page > dev.rushorrot.core.api.BookPort.MAX_PAGES) throw new IllegalArgumentException("Invalid book page");
        }
    }

    /** A tooltip of plain lines, shown while the pointer rests on the span. */
    public record Hover(List<String> lines) implements Action {
        public Hover {
            lines = List.copyOf(lines);
            if (lines.isEmpty() || lines.size() > MAX_HOVER_LINES) throw new IllegalArgumentException("Invalid hover");
            for (String line : lines) {
                if (line.isEmpty() || line.length() > MAX_TEXT || !SafeBookText.isLiteral(line)) throw new IllegalArgumentException("Unsafe hover text");
            }
        }
    }

    /**
     * A conservative estimate of this page's length as the flat JSON vanilla stores it (at most 32767 characters,
     * {@code WrittenBookContent.PAGE_LENGTH}): every text character counted as a six-character escape, plus generous
     * structure. A skin is base64, which a JSON writer leaves as it is but for the {@code =} padding it may escape.
     */
    public int estimatedJsonLength() {
        long total = 64;
        for (var line : lines) {
            total += 16;
            for (var span : line.spans()) total += estimate(span);
        }
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    private static long estimate(Span span) {
        return switch (span) {
            case Text text -> 96 + 6L * text.text().length() + text.action().map(action -> switch (action) {
                case TurnTo ignored -> 64L;
                case Hover hover -> 96 + hover.lines().stream().mapToLong(line -> 32 + 6L * line.length()).sum();
            }).orElse(0L);
            // The profile's ID, name and textures property.
            case Face face -> 400 + 6L * face.name().length() + (face.skin() == null ? 0
                    : base64(face.skin().value()) + (face.skin().signature() == null ? 0 : base64(face.skin().signature())));
        };
    }

    /** {@code text} in JSON when it is base64; any other character is counted as a six-character escape. */
    private static long base64(String text) {
        long total = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean plain = c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '+' || c == '/';
            total += plain ? 1 : 6;
        }
        return total;
    }
}
