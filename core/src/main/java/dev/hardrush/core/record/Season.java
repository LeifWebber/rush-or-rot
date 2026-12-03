package dev.hardrush.core.record;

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
}
