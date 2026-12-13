package dev.rushorrot.record;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.record.RoundCard;
import dev.rushorrot.core.record.RoundHighlights;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.round.RoundResult;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class HistoryQueriesTest {
    @Test void detailsNameTheModVersionThatSettledTheRound() {
        var lines = HistoryQueries.details(card("1.4.0"));
        assertTrue(lines.stream().anyMatch(line -> line.startsWith("难度 ") && line.endsWith(" · 怪猎速通 1.4.0")), lines.toString());
    }

    @Test void aStoredVersionIsShownAsLiteralText() {
        // A formatting code or line break from the database must not restyle or split the administrator's output.
        var lines = HistoryQueries.details(card("§c1.4.0\n/ror admin void 1"));
        var line = lines.stream().filter(text -> text.contains("怪猎速通 ")).findFirst().orElseThrow();
        assertTrue(line.endsWith(" · 怪猎速通 c1.4.0 /ror admin void 1"), line);
    }

    private static RoundCard card(String version) {
        var round = new RoundHistory(UUID.randomUUID(), 1, 42, RulesConfig.defaults(),
                new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_LOST"), 60_000_000_000L, false, false, 1, Set.of());
        return new RoundCard(round, version, 0, Optional.empty(), RoundHighlights.NONE, Optional.empty());
    }
}
