package dev.rushorrot.core.record;

/**
 * One season of the records: the rounds from {@code firstSequence} up to the next season's first. Boards, titles and
 * careers count one season at a time; round sequences keep counting across seasons.
 *
 * @param number               1 for the first season, which holds every round from before seasons existed
 * @param firstSequence        the sequence of the season's first round
 * @param startedAtEpochMillis when an administrator started the season; 0 for the first
 */
public record Season(int number, long firstSequence, long startedAtEpochMillis) {
    /** The season every round belongs to until an administrator starts a second. */
    public static final Season FIRST = new Season(1, 1, 0);

    public Season {
        if (number < 1 || firstSequence < 1 || startedAtEpochMillis < 0 || (number == 1) != (firstSequence == 1)) {
            throw new IllegalArgumentException("Invalid season");
        }
    }

    /**
     * The first round of a season started while {@code current} is the round in play: that round while it has not begun
     * (preparing, waiting or counting down), otherwise the next one, so a round never changes season once it has begun.
     */
    public static long firstRoundStartedDuring(dev.rushorrot.core.round.RoundSnapshot current) {
        return switch (current.phase()) {
            case PREPARING, WAITING, COUNTDOWN -> current.sequence();
            default -> current.sequence() + 1;
        };
    }

    /** "第 N 赛季". */
    public String title() { return "第 " + number + " 赛季"; }

    /** The season of {@code seasons} (every season in order, the first included) that round {@code sequence} belongs to. */
    public static Season of(java.util.List<Season> seasons, long sequence) {
        if (seasons.isEmpty() || sequence < 1) throw new IllegalArgumentException("No season for round " + sequence);
        Season found = seasons.getFirst();
        for (var season : seasons) if (season.firstSequence() <= sequence) found = season;
        return found;
    }

    /**
     * How players read round {@code sequence}: "第 37 轮" while there has only ever been one season, otherwise with its
     * season, "第 2 赛季 · 第 37 轮". The first season needs no name until a second one exists.
     */
    public static String roundLabel(java.util.List<Season> seasons, long sequence) {
        String round = "第 " + sequence + " 轮";
        return seasons.size() <= 1 ? round : of(seasons, sequence).title() + " · " + round;
    }
}
