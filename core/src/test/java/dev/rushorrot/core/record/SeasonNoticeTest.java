package dev.rushorrot.core.record;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SeasonNoticeTest {
    private static final Season SECOND = new Season(2, 10, 1_000), THIRD = new Season(3, 20, 2_000);
    private static final SeasonEdition FIRST_BY_HAND = new SeasonEdition(1, "0.1.0+mc26.3", "0.1.0", false);
    private static final SeasonEdition SECOND_BY_HAND = new SeasonEdition(2, "0.1.0+mc26.3", "0.1.0", false);
    private static final SeasonEdition THIRD_BY_RULES = new SeasonEdition(3, "0.2.0+mc26.3", "0.2.0", true);

    @Test void onlyTheLatestSeasonOpenedByTheRulesIsTold() {
        assertEquals(Optional.of(THIRD_BY_RULES), SeasonNotice.due(THIRD, List.of(FIRST_BY_HAND, THIRD_BY_RULES)));
        assertEquals(Optional.empty(), SeasonNotice.due(SECOND, List.of(FIRST_BY_HAND, SECOND_BY_HAND)),
                "A season an administrator started, or the first, is not");
        assertEquals(Optional.empty(), SeasonNotice.due(THIRD, List.of(FIRST_BY_HAND)), "Nor one without an edition");
        var second = new SeasonEdition(2, "0.2.0+mc26.3", "0.2.0", true);
        assertEquals(Optional.empty(), SeasonNotice.due(THIRD, List.of(second)), "Nor an older season the rules opened");
    }
}
