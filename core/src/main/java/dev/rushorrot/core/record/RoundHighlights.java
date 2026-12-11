package dev.rushorrot.core.record;

import java.util.Collection;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The round's standout players, judged from its settled records whatever the result: computed on every read, so an
 * administrator's correction of the winner is always reflected. A title nobody qualifies for is empty. Equal scores go to
 * whoever last added to theirs earlier (reached it first), then to the lexically smaller player ID.
 *
 * @param endPioneer   末地先锋: the human who first entered the End
 * @param dragonSlayer 屠龙功臣: the human who dealt the first dragon the most damage, unless that is the round's winner
 * @param topHunter    头号猎手: the most humans killed while a monster, at least one
 * @param mostRevived  九死一生: the most revivals, at least one
 */
public record RoundHighlights(Optional<ParticipantRecord> endPioneer, Optional<ParticipantRecord> dragonSlayer,
                              Optional<ParticipantRecord> topHunter, Optional<ParticipantRecord> mostRevived) {
    public static final RoundHighlights NONE = new RoundHighlights(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());

    public RoundHighlights {
        Objects.requireNonNull(endPioneer); Objects.requireNonNull(dragonSlayer);
        Objects.requireNonNull(topHunter); Objects.requireNonNull(mostRevived);
    }

    /** {@code participants} is every record of {@code round}; the winner is its current, revised one. */
    public static RoundHighlights of(RoundHistory round, Collection<ParticipantRecord> participants) {
        Objects.requireNonNull(round); Objects.requireNonNull(participants);
        var pioneer = best(participants, ParticipantRecord::reachedEnd,
                Comparator.comparing(ParticipantRecord::firstEndNanos));
        var slayer = best(participants, record -> record.firstDragonDamage() > 0,
                Comparator.comparingDouble(ParticipantRecord::firstDragonDamage).reversed()
                        .thenComparing(earliest(ParticipantRecord::lastDragonDamageSequence)))
                .filter(record -> !round.effectiveWinner().map(record.playerId()::equals).orElse(false));
        var hunter = best(participants, record -> record.monsterKills() > 0,
                Comparator.comparingInt(ParticipantRecord::monsterKills).reversed()
                        .thenComparing(earliest(ParticipantRecord::lastMonsterKillNanos)));
        var revived = best(participants, record -> record.revivalCount() > 0,
                Comparator.comparingInt(ParticipantRecord::revivalCount).reversed()
                        .thenComparing(earliest(ParticipantRecord::lastRevivalNanos)));
        return new RoundHighlights(pioneer, slayer, hunter, revived);
    }

    private static Optional<ParticipantRecord> best(Collection<ParticipantRecord> participants,
            Predicate<ParticipantRecord> qualifies, Comparator<ParticipantRecord> order) {
        return participants.stream().filter(qualifies)
                .min(order.thenComparing(record -> record.playerId().toString()));
    }

    /** Earlier first; an unknown time (an old round's) after every known one. */
    private static Comparator<ParticipantRecord> earliest(Function<ParticipantRecord, Long> time) {
        return Comparator.comparing(time, Comparator.nullsLast(Comparator.naturalOrder()));
    }
}
