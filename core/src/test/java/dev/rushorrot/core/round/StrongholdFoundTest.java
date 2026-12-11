package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StrongholdFoundTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private static final StrongholdPlace FIRST = new StrongholdPlace(1_204, 27, -660);
    private static final StrongholdPlace SECOND = new StrongholdPlace(-2_000, 31, 1_500);
    private final UUID round = UUID.randomUUID();
    private final UUID finder = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @Test void anActiveHumansFindIsRecordedAndANewerOneReplacesIt() {
        var engine = engine(human(finder), human(other));
        accept(engine, engine.proposeStrongholdFound(UUID.randomUUID(), round, finder, 1, FIRST));
        assertEquals(Optional.of(FIRST), found(engine, finder));
        assertEquals(Optional.empty(), found(engine, other), "Another's find is never shared");
        // The same find again changes nothing, and is no error.
        accept(engine, engine.proposeStrongholdFound(UUID.randomUUID(), round, finder, 1, FIRST));
        assertEquals(Optional.of(FIRST), found(engine, finder));
        accept(engine, engine.proposeStrongholdFound(UUID.randomUUID(), round, finder, 1, SECOND));
        assertEquals(Optional.of(SECOND), found(engine, finder), "One find per participant: the newer replaces it");
    }

    @Test void anotherLifesOrAMonstersReportIsIgnoredAndAStaleRoundRefused() {
        var engine = engine(human(finder), human(other));
        accept(engine, engine.proposeStrongholdFound(UUID.randomUUID(), round, finder, 2, FIRST));
        accept(engine, engine.proposeStrongholdFound(UUID.randomUUID(), round, finder, 0, FIRST));
        assertEquals(Optional.empty(), found(engine, finder), "Only the life being lived records a find");
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(finder, 1, 0, Optional.empty())), null));
        assertEquals(ParticipantRole.MONSTER_LOBBY, engine.committed().participants().get(finder).role());
        accept(engine, engine.proposeStrongholdFound(UUID.randomUUID(), round, finder, 1, FIRST));
        assertEquals(Optional.empty(), found(engine, finder), "A monster entering a stronghold records nothing");
        assertThrows(IllegalStateException.class,
                () -> engine.proposeStrongholdFound(UUID.randomUUID(), UUID.randomUUID(), other, 1, FIRST));
    }

    @Test void theFindOutlivesDeathTheMonsterAndTheRevival() {
        var engine = engine(human(finder), human(other));
        accept(engine, engine.proposeStrongholdFound(UUID.randomUUID(), round, finder, 1, FIRST));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(finder, 1, 0, Optional.empty())), null));
        assertEquals(Optional.of(FIRST), found(engine, finder), "Still known to the monster");
        var monster = engine.committed().participants().get(finder);
        accept(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, finder, 1, monster.revivalCharges(), 1));
        accept(engine, engine.proposeRevival(UUID.randomUUID(), round, finder, 1, monster.monsterDeploymentSequence()));
        accept(engine, TestJoins.landed(engine, finder, "finder"));
        var revived = engine.committed().participants().get(finder);
        assertEquals(ParticipantRole.HUMAN_ACTIVE, revived.role());
        assertEquals(2, revived.lifeSequence());
        assertEquals(Optional.of(FIRST), revived.strongholdFound(), "The revived human still points at it");
        accept(engine, engine.proposeStrongholdFound(UUID.randomUUID(), round, finder, 2, SECOND));
        assertEquals(Optional.of(SECOND), found(engine, finder));
        var restored = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed()));
        assertEquals(Optional.of(SECOND), restored.participants().get(finder).strongholdFound(), "Kept across a restart");
    }

    private Optional<StrongholdPlace> found(RoundEngine engine, UUID id) {
        return engine.committed().participants().get(id).strongholdFound();
    }

    private static Participant human(UUID id) {
        return new Participant(id, id.toString().substring(0, 8), ParticipantRole.HUMAN_ACTIVE, false, false, 0, 0, 1, 0,
                MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false);
    }

    private RoundEngine engine(Participant... participants) {
        var players = new LinkedHashMap<UUID, Participant>();
        for (var p : participants) players.put(p.id(), p);
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, RULES, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), () -> 0);
        for (var p : participants) accept(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        return engine;
    }

    private static void accept(RoundEngine engine, RoundTransition transition) { assertTrue(engine.accept(transition)); }
}
