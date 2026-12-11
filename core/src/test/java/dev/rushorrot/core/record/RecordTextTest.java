package dev.rushorrot.core.record;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundResult;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Record wording players read on the record desk's pages. */
class RecordTextTest {
    @Test void rosterLineStatesTimeEndDeathsRevivalsAndRole() {
        var monster = new ParticipantRecord(UUID.randomUUID(), "Alex", 0, 3_723_000_000_000L, 2, 1, 5, 9_000_000_000L,
                ParticipantRole.MONSTER_DEPLOYED, Set.of());
        assertEquals("人类 1:02:03 · 到过末地 · 阵亡 2 · 复生 1 · 最终是怪物", RecordText.rosterStats(monster));
        var stayed = new ParticipantRecord(UUID.randomUUID(), "Steve", 0, 0, 0, 0, 0, null, ParticipantRole.WITHDRAWN, Set.of());
        assertEquals("人类 0:00:00 · 没到末地 · 阵亡 0 · 复生 0 · 最终退出本轮", RecordText.rosterStats(stayed));
    }

    private static RoundHistory round(RoundResult result, boolean voided) {
        return new RoundHistory(UUID.randomUUID(), 4, 1, dev.rushorrot.core.config.RulesConfig.defaults(), result, 1_000_000_000L,
                false, true, voided ? 2 : 1, Set.of(), voided, false);
    }

    @Test void listsOutcomesInOneWord() {
        var won = new RoundResult(RoundResult.Kind.COMPLETED, UUID.randomUUID(), "X");
        assertEquals("成功", RecordText.shortOutcome(round(won, false)));
        assertEquals("失败", RecordText.shortOutcome(round(new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD"), false)));
        assertEquals("中止", RecordText.shortOutcome(round(new RoundResult(RoundResult.Kind.ABORTED, null, "admin"), false)));
        assertEquals("已作废", RecordText.shortOutcome(round(won, true)));
        assertEquals("挑战成功", RecordText.outcome(round(won, false)));
        assertEquals("成绩已作废", RecordText.outcome(round(won, true)));
    }
}
