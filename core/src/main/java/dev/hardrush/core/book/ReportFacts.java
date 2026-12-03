package dev.hardrush.core.book;

import dev.hardrush.core.record.Career;
import dev.hardrush.core.record.LeaderboardEntry;
import dev.hardrush.core.record.ParticipantRecord;
import dev.hardrush.core.record.RoundHistory;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Everything one round report shows its reader, read together.
 *
 * @param participants every record of the round
 * @param fastest      the head of the server's fastest-clear board when the report is composed, at most
 *                     {@link HistoryBookComposer#BOARD_SIZE}
 * @param newRecord    the round set a new fastest clear for the server (see {@link dev.hardrush.core.record.RecordBreak#serverRecord})
 * @param reader       the reader's career; empty when they have not finished a round yet
 */
public record ReportFacts(RoundHistory round, List<ParticipantRecord> participants, List<LeaderboardEntry> fastest,
                          boolean newRecord, UUID readerId, Optional<Career> reader) {
    public ReportFacts {
        Objects.requireNonNull(round); Objects.requireNonNull(readerId); Objects.requireNonNull(reader);
        participants = List.copyOf(participants); fastest = List.copyOf(fastest);
        if (fastest.size() > HistoryBookComposer.BOARD_SIZE) throw new IllegalArgumentException("Report board too long");
        var ids = new HashSet<UUID>();
        for (var participant : participants) {
            if (!ids.add(participant.playerId())) throw new IllegalArgumentException("Duplicate report participant");
        }
        if (newRecord && !round.leaderboardEligible()) throw new IllegalArgumentException("Only an eligible clear sets a record");
        if (reader.isPresent() && !reader.get().playerId().equals(readerId)) throw new IllegalArgumentException("Reader mismatch");
    }
}
