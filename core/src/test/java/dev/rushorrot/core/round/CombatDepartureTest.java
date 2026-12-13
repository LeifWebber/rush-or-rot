package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CombatDepartureTest {
    final UUID round = UUID.randomUUID(), human = UUID.randomUUID(), attacker = UUID.randomUUID(), monster = UUID.randomUUID();

    RoundSnapshot snapshot(RoundPhase phase, ParticipantRole role) {
        var players = new LinkedHashMap<UUID, Participant>();
        players.put(human, TestHunts.inRole(role, r -> Participant.of(human, "Alice", d -> {
            d.role = r; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        })));
        players.put(attacker, Participant.of(attacker, "Bob", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        }));
        players.put(monster, TestHunts.deployed(Participant.of(monster, "Carol", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            d.monsterRole = MonsterRole.SKELETON; d.monsterDeploymentSequence = 1;
        })));
        return new RoundSnapshot(round, 1, 99, 0, RulesConfig.defaults(), phase,
                phase == RoundPhase.RUNNING || phase == RoundPhase.RESCUE ? PauseReason.NONE : PauseReason.NOT_RUNNING,
                0, 0, players, true, false, null);
    }

    RoundSnapshot playing() { return snapshot(RoundPhase.RUNNING, ParticipantRole.HUMAN_ACTIVE); }

    Optional<CombatOrigin> by(UUID player, ParticipantRole role, UUID roundId) {
        var actor = new CombatActor(player, role, 1, role == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0);
        return Optional.of(new CombatOrigin(roundId, UUID.randomUUID(), actor, AttackKind.MELEE, Optional.empty(), List.of()));
    }

    @Test void aHumanOrMonsterCreditMakesLeavingLethal() {
        assertTrue(CombatDeparture.countsAsLethal(playing(), human, by(attacker, ParticipantRole.HUMAN_ACTIVE, round)));
        assertTrue(CombatDeparture.countsAsLethal(playing(), human, by(monster, ParticipantRole.MONSTER_DEPLOYED, round)));
        assertTrue(CombatDeparture.countsAsLethal(snapshot(RoundPhase.RESCUE, ParticipantRole.HUMAN_ACTIVE),
                human, by(attacker, ParticipantRole.HUMAN_ACTIVE, round)));
    }

    @Test void noCreditSelfHarmOrAnotherRoundLeavesAsBefore() {
        assertFalse(CombatDeparture.countsAsLethal(playing(), human, Optional.empty()));
        assertFalse(CombatDeparture.countsAsLethal(playing(), human, by(human, ParticipantRole.HUMAN_ACTIVE, round)));
        assertFalse(CombatDeparture.countsAsLethal(playing(), human, by(attacker, ParticipantRole.HUMAN_ACTIVE, UUID.randomUUID())));
    }

    @Test void onlyAHumanInPlayIsCovered() {
        var credit = by(attacker, ParticipantRole.HUMAN_ACTIVE, round);
        assertFalse(CombatDeparture.countsAsLethal(snapshot(RoundPhase.WAITING, ParticipantRole.HUMAN_ACTIVE), human, credit));
        assertFalse(CombatDeparture.countsAsLethal(snapshot(RoundPhase.RUNNING, ParticipantRole.MONSTER_DEPLOYED), human, credit));
        assertFalse(CombatDeparture.countsAsLethal(playing(), UUID.randomUUID(), credit));
    }

    @Test void theRuleBookWindowIsVanillasFiveSeconds() { assertEquals(5, CombatDeparture.windowSeconds()); }
}
