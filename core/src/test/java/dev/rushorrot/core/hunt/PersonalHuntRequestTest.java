package dev.rushorrot.core.hunt;

import static org.junit.jupiter.api.Assertions.*;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PersonalHuntRequestTest {
    final UUID round = UUID.randomUUID(), hunter = UUID.randomUUID(), target = UUID.randomUUID(), second = UUID.randomUUID();
    Participant monster(UUID id) { return Participant.of(id, "Hunter", d -> {
        d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 3;
        d.monsterDeploymentSequence = 7;
    }); }
    Participant human() { return Participant.of(target, "Target", d -> {
        d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 4;
    }); }
    PersonalHuntRequest request(UUID owner) { return new PersonalHuntRequest(round, owner, 3, 7, MonsterRole.ZOMBIE, target, 4); }
    RoundSnapshot snapshot(Participant human) {
        var players = new LinkedHashMap<UUID, Participant>(); players.put(hunter, monster(hunter)); players.put(second, monster(second)); players.put(target, human);
        return new RoundSnapshot(round, 1, 99, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                0, 0, players, true, false, null);
    }
    RoundEngine engine(Participant human) {
        var e = RoundEngine.restore(snapshot(human), () -> 0);
        for (var id : new UUID[]{hunter, second}) assertTrue(e.accept(e.proposeOnline(UUID.randomUUID(), id, "Hunter", true)));
        if (human.online()) assertTrue(e.accept(e.proposeOnline(UUID.randomUUID(), target, human.name(), true)));
        return e;
    }
    @Test void exactLifeIsReservedDurablyAndAOneStarHumanTakesOneHunterAtATime() {
        var e = engine(human());
        var first = e.proposePersonalHunt(UUID.randomUUID(), request(hunter), 7);
        assertEquals(ParticipantRole.MONSTER_LOBBY, e.committed().participants().get(hunter).role());
        assertTrue(e.accept(first));
        assertEquals(8, e.committed().participants().get(hunter).monsterDeploymentSequence());
        assertEquals(1, RoundEngine.huntersOn(e.committed(), target));
        var full = assertThrows(Refusal.Exception.class, () -> e.proposePersonalHunt(UUID.randomUUID(), request(second), 7));
        assertEquals(Refusal.HUNT_FULL, full.refusal());
        // The first hunter's return frees the slot at once.
        assertTrue(e.accept(e.proposeMonsterReturn(UUID.randomUUID(), round, hunter, 3, 8)));
        assertEquals(0, RoundEngine.huntersOn(e.committed(), target));
        assertTrue(e.accept(e.proposePersonalHunt(UUID.randomUUID(), request(second), 7)));
        assertEquals(8, e.committed().participants().get(second).monsterDeploymentSequence());
    }
    @Test void replacementLifeOfSameUuidCannotInheritOldRequest() {
        var newer = Participant.of(target, "Renamed", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 5;
        });
        assertFalse(request(hunter).targetMatches(snapshot(newer)));
        assertThrows(IllegalStateException.class, () -> engine(newer).proposePersonalHunt(UUID.randomUUID(), request(hunter), 7));
    }
    @Test void offlineAndDeadTargetsCancelWithoutSelectingAnotherHuman() {
        for (var p : new Participant[]{human().withSession("Away", false), human().withRole(ParticipantRole.MONSTER_LOBBY)}) {
            assertThrows(IllegalStateException.class, () -> engine(p).proposePersonalHunt(UUID.randomUUID(), request(hunter), 7));
        }
    }
    @Test void aLateEntrantsFirstLifeCannotBeChosenUntilItsShelterEnds() {
        var late = Participant.of(target, "Target", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 1; d.lifeSequence = 4;
        });
        var first = Participant.of(target, "Target", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 1; d.lifeSequence = 1;
        });
        var request = new PersonalHuntRequest(round, hunter, 3, 7, MonsterRole.ZOMBIE, target, 1);
        assertTrue(request(hunter).targetMatches(snapshot(late)), "A later life of a late entrant has no shelter");
        assertFalse(request.targetMatches(snapshot(first)));
        assertThrows(IllegalStateException.class, () -> engine(first).proposePersonalHunt(UUID.randomUUID(), request, 7));
        var exposed = Participant.of(target, "Target", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 300_000_000_000L;
            d.joinedAtChallengeNanos = 1; d.lifeSequence = 1; d.lifeHumanNanos = 300_000_000_000L;
        });
        assertTrue(request.targetMatches(snapshot(exposed)));
    }
    @Test void roundHunterLifeSortieAndRoleAreFrozen() {
        var s = snapshot(human());
        assertFalse(new PersonalHuntRequest(UUID.randomUUID(), hunter, 3, 7, MonsterRole.ZOMBIE, target, 4).targetMatches(s));
        assertFalse(new PersonalHuntRequest(round, hunter, 4, 7, MonsterRole.ZOMBIE, target, 4).hunterMatches(s, ParticipantRole.MONSTER_LOBBY, 7));
        assertFalse(new PersonalHuntRequest(round, hunter, 3, 7, MonsterRole.SKELETON, target, 4).hunterMatches(s, ParticipantRole.MONSTER_LOBBY, 7));
        assertFalse(request(hunter).hunterMatches(s, ParticipantRole.MONSTER_LOBBY, 8));
    }
    @Test void compensationRefundsOnlyExactSortieAndKeepsFrozenTarget() {
        var e = engine(human()); var q = request(hunter);
        assertTrue(e.accept(e.proposePersonalHunt(UUID.randomUUID(), q, 7)));
        assertTrue(e.accept(e.proposeMonsterDeployCancelled(UUID.randomUUID(), round, hunter, 3, 8)));
        assertTrue(e.accept(e.proposePersonalHunt(UUID.randomUUID(), q, 8)));
        assertThrows(IllegalStateException.class, () -> e.proposeMonsterDeployCancelled(UUID.randomUUID(), round, hunter, 3, 8));
        assertEquals(9, e.committed().participants().get(hunter).monsterDeploymentSequence());
    }
    @Test void roleChoicePreservesAllCounters() {
        var e = engine(human());
        assertTrue(e.accept(e.proposeMonsterRole(UUID.randomUUID(), round, hunter, 3, 7, MonsterRole.SKELETON)));
        var p = e.committed().participants().get(hunter);
        assertEquals(MonsterRole.SKELETON, p.monsterRole());
        assertEquals(7, p.monsterDeploymentSequence());
    }
}
