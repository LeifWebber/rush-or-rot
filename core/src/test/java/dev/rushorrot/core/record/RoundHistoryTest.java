package dev.rushorrot.core.record;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.RoundResult;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RoundHistoryTest {
    private static final UUID WINNER = UUID.randomUUID();

    private static RoundHistory clear(RoundResult result, long edition, boolean voided) {
        return new RoundHistory(UUID.randomUUID(), 3, 1, RulesConfig.defaults(), result, 1_000_000_000L, false, true, edition,
                Set.of(), voided, false);
    }

    @Test void aVoidedClearCrownsNobodyAndStaysOffTheBoardWhileItsResultStaysOnRecord() {
        var result = new RoundResult(RoundResult.Kind.COMPLETED, WINNER, "dragon");
        var standing = clear(result, 2, false);
        assertEquals(Optional.of(WINNER), standing.effectiveWinner()); assertTrue(standing.leaderboardEligible());
        var voided = clear(result, 2, true);
        assertTrue(voided.effectiveWinner().isEmpty()); assertFalse(voided.leaderboardEligible());
        assertEquals(WINNER, voided.result().winner());
    }

    @Test void onlyARevisionOfACompletedRoundVoidsIt() {
        assertThrows(IllegalArgumentException.class, () -> clear(new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD"), 2, true));
        assertThrows(IllegalArgumentException.class, () -> clear(new RoundResult(RoundResult.Kind.COMPLETED, WINNER, "dragon"), 1, true));
        assertFalse(new RoundHistory(UUID.randomUUID(), 1, 1, RulesConfig.defaults(), new RoundResult(RoundResult.Kind.COMPLETED, WINNER, "dragon"),
                1, false, true, 1, Set.of()).voided(), "The short form is neither voided nor corrected");
    }

    @Test void theFirstSeasonStartsAtTheFirstRoundAndNoOtherDoes() {
        assertEquals(new Season(1, 1, 0), Season.FIRST);
        assertDoesNotThrow(() -> new Season(2, 40, 1_000));
        assertThrows(IllegalArgumentException.class, () -> new Season(1, 5, 0));
        assertThrows(IllegalArgumentException.class, () -> new Season(2, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new Season(0, 1, 0));
    }
}
