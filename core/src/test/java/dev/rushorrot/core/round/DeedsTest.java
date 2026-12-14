package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 本轮事迹 (docs/plan/复生补给解锁与商人对话.md 1.1): what is recorded, for whom, and how long it lasts. */
class DeedsTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private static final StructurePlace FIRST = new StructurePlace(1_204, 27, -660);
    private static final StructurePlace SECOND = new StructurePlace(-2_000, 31, 1_500);
    private static final StructurePlace FORTRESS = new StructurePlace(-120, 70, 340);
    private final UUID round = UUID.randomUUID();
    private final UUID finder = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @Test void anActiveHumansDeedIsRecordedOnceAndANewerStructureReplacesItsKind() {
        var engine = engine(human(finder), human(other));
        record(engine, finder, 1, Deeds.Note.reached(Deed.STRONGHOLD, FIRST));
        assertEquals(Optional.of(FIRST), deeds(engine, finder).strongholdReached());
        assertEquals(Deeds.NONE, deeds(engine, other), "Another's deeds are never shared");
        record(engine, finder, 1, Deeds.Note.reached(Deed.NETHER_FORTRESS, FORTRESS));
        record(engine, finder, 1, Deeds.Note.reached(Deed.STRONGHOLD, SECOND));
        assertEquals(Optional.of(SECOND), deeds(engine, finder).strongholdReached(), "One stronghold: the newer replaces it");
        assertEquals(Optional.of(FORTRESS), deeds(engine, finder).fortressReached(), "The fortress is kept beside it");
        record(engine, finder, 1, Deeds.Note.of(Deed.DIAMONDS));
        assertTrue(deeds(engine, finder).has(Deed.DIAMONDS));
        assertTrue(deeds(engine, finder).has(Deed.STRONGHOLD) && deeds(engine, finder).has(Deed.NETHER_FORTRESS));
        assertFalse(deeds(engine, finder).has(Deed.THE_END));
    }

    @Test void aDeedAlreadyRecordedChangesNothingAndIsNeverProposed() {
        var engine = engine(human(finder), human(other));
        var diamonds = Deeds.Note.of(Deed.DIAMONDS);
        assertTrue(RoundEngine.deedChanges(engine.committed(), finder, 1, diamonds));
        record(engine, finder, 1, diamonds);
        var recorded = engine.committed().participants().get(finder);
        assertFalse(RoundEngine.deedChanges(engine.committed(), finder, 1, diamonds), "Nothing new to propose");
        assertSame(recorded.deeds(), recorded.deeds().with(diamonds), "The same deeds, not a copy");
        record(engine, finder, 1, diamonds);
        assertEquals(recorded, engine.committed().participants().get(finder), "Repeating it is harmless");
    }

    @Test void aPiglinBarterIsANetherExplorationToo() {
        var engine = engine(human(finder), human(other));
        record(engine, finder, 1, Deeds.Note.of(Deed.PIGLIN_BARTER));
        assertEquals(Set.of(Deed.PIGLIN_BARTER, Deed.NETHER_EXPLORED), deeds(engine, finder).done());
        assertFalse(RoundEngine.deedChanges(engine.committed(), finder, 1, Deeds.Note.of(Deed.NETHER_EXPLORED)));
    }

    @Test void onlyTheLivingHumanLivingThatLifeRecordsAndAStaleRoundIsRefused() {
        var engine = engine(human(finder), human(other));
        record(engine, finder, 2, Deeds.Note.of(Deed.STONE_AGE));
        record(engine, finder, 0, Deeds.Note.of(Deed.STONE_AGE));
        assertEquals(Deeds.NONE, deeds(engine, finder), "Only the life being lived records a deed");
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(finder, 1, 0, Optional.empty())), null));
        assertEquals(ParticipantRole.MONSTER_LOBBY, engine.committed().participants().get(finder).role());
        assertFalse(RoundEngine.deedChanges(engine.committed(), finder, 1, Deeds.Note.of(Deed.STONE_AGE)));
        record(engine, finder, 1, Deeds.Note.of(Deed.STONE_AGE));
        assertEquals(Deeds.NONE, deeds(engine, finder), "A monster records nothing");
        assertThrows(IllegalStateException.class,
                () -> engine.proposeDeed(UUID.randomUUID(), UUID.randomUUID(), other, 1, Deeds.Note.of(Deed.STONE_AGE)));
    }

    @Test void theDeedsOutliveDeathTheMonsterAndTheRevivalAndARestart() {
        var engine = engine(human(finder), human(other));
        record(engine, finder, 1, Deeds.Note.reached(Deed.STRONGHOLD, FIRST));
        record(engine, finder, 1, Deeds.Note.of(Deed.CRAFTED_IRON_PICKAXE));
        var before = deeds(engine, finder);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(finder, 1, 0, Optional.empty())), null));
        assertEquals(before, deeds(engine, finder), "Still known to the monster");
        var monster = engine.committed().participants().get(finder);
        accept(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, finder, 1, monster.revivalCharges(), 1));
        accept(engine, engine.proposeRevival(UUID.randomUUID(), round, finder, 1, monster.monsterDeploymentSequence()));
        accept(engine, TestJoins.landed(engine, finder, "finder"));
        var revived = engine.committed().participants().get(finder);
        assertEquals(ParticipantRole.HUMAN_ACTIVE, revived.role());
        assertEquals(2, revived.lifeSequence());
        assertEquals(before, revived.deeds(), "The revived human keeps every deed");
        record(engine, finder, 2, Deeds.Note.reached(Deed.STRONGHOLD, SECOND));
        record(engine, finder, 2, Deeds.Note.of(Deed.BLAZE_SLAIN));
        var restored = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed()));
        assertEquals(deeds(engine, finder), restored.participants().get(finder).deeds(), "Kept across a restart");
        assertEquals(Optional.of(SECOND), restored.participants().get(finder).deeds().strongholdReached());
    }

    @Test void aWithdrawalKeepsTheDeedsAndANewRoundStartsWithout() {
        var engine = engine(human(finder), human(other));
        record(engine, finder, 1, Deeds.Note.of(Deed.THE_END));
        var withdrawn = engine.committed().participants().get(finder).exitCompetition(ParticipantRole.WITHDRAWN);
        assertTrue(withdrawn.deeds().has(Deed.THE_END), "The round's record, like the stronghold before it");
        // A new round starts from nobody: whoever joins it is a participant built afresh, with no deeds.
        assertTrue(RoundEngine.create(UUID.randomUUID(), 2, 3, RULES, () -> 0).committed().participants().isEmpty());
        assertEquals(Deeds.NONE, Participant.joining(finder, "finder").deeds());
    }

    @Test void advancementsMapToTheirDeedsAndTheSevenNetherOnesToOne() {
        assertEquals(Optional.of(Deed.STONE_AGE), Deed.forAdvancement("minecraft:story/mine_stone"));
        assertEquals(Optional.of(Deed.ACQUIRE_HARDWARE), Deed.forAdvancement("minecraft:story/smelt_iron"));
        assertEquals(Optional.of(Deed.TAKE_AIM), Deed.forAdvancement("minecraft:adventure/shoot_arrow"));
        assertEquals(Optional.of(Deed.DIAMONDS), Deed.forAdvancement("minecraft:story/mine_diamond"));
        assertEquals(Optional.of(Deed.THE_END), Deed.forAdvancement("minecraft:story/enter_the_end"));
        for (var nether : List.of("find_bastion", "distract_piglin", "find_fortress", "explore_nether", "return_to_sender",
                "ride_strider", "summon_wither"))
            assertEquals(Optional.of(Deed.NETHER_EXPLORED), Deed.forAdvancement("minecraft:nether/" + nether), nether);
        assertEquals(Optional.empty(), Deed.forAdvancement("minecraft:nether/obtain_blaze_rod"));
        for (var deed : Deed.values()) assertEquals(deed, Deed.fromId(deed.id()));
        assertThrows(IllegalArgumentException.class, () -> new Deeds(Set.of(Deed.STRONGHOLD), null, null),
                "A place is held as its point");
        assertThrows(IllegalArgumentException.class, () -> new Deeds.Note(Deed.STRONGHOLD, null));
        assertThrows(IllegalArgumentException.class, () -> new Deeds.Note(Deed.DIAMONDS, FIRST));
    }

    private void record(RoundEngine engine, UUID player, int life, Deeds.Note note) {
        accept(engine, engine.proposeDeed(UUID.randomUUID(), round, player, life, note));
    }

    private static Deeds deeds(RoundEngine engine, UUID id) { return engine.committed().participants().get(id).deeds(); }

    private static Participant human(UUID id) {
        return Participant.of(id, id.toString().substring(0, 8), d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        });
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
