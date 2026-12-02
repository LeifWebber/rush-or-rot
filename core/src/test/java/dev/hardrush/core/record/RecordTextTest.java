package dev.hardrush.core.record;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.RoundResult;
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

    @Test void listsOutcomesInOneWord() {
        assertEquals("成功", RecordText.shortOutcome(new RoundResult(RoundResult.Kind.COMPLETED, null, "X")));
        assertEquals("失败", RecordText.shortOutcome(new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD")));
        assertEquals("中止", RecordText.shortOutcome(new RoundResult(RoundResult.Kind.ABORTED, null, "admin")));
    }
}
