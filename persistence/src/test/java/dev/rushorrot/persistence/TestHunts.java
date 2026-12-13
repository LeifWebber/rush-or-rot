package dev.rushorrot.persistence;

import dev.rushorrot.core.hunt.PersonalHuntRequest;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.RoundEngine;
import dev.rushorrot.core.round.RoundTransition;
import java.util.Optional;
import java.util.UUID;

/**
 * A camp monster's sortie along the platform's only entry: a personal hunt onto an online active human outside its
 * 初入荒野 shelter ({@link RoundEngine#proposePersonalHunt}), then the landing the platform reports once the body reached
 * its drop point.
 */
final class TestHunts {
    private TestHunts() {}

    /** Hands each transition to the test's own durable commit before the next is proposed. */
    @FunctionalInterface
    interface Commit { void accept(RoundTransition transition) throws Exception; }

    /** The hunt at the stated life and sortie onto {@code target}'s current life, still a proposal. */
    static RoundTransition propose(RoundEngine engine, UUID roundId, UUID monster, int life, int sortie, UUID target) {
        var players = engine.committed().participants();
        var kind = Optional.ofNullable(players.get(monster)).map(Participant::monsterRole).orElse(MonsterRole.ZOMBIE);
        int targetLife = Optional.ofNullable(players.get(target)).map(Participant::lifeSequence).orElse(1);
        return engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(roundId, monster, life, sortie, kind, target, targetLife), sortie);
    }

    /** The platform's confirmation that a committed hunt's body reached its drop point. */
    static RoundTransition landed(RoundEngine engine, UUID roundId, UUID monster) {
        var p = engine.committed().participants().get(monster);
        return engine.proposeMonsterLanded(UUID.randomUUID(), roundId, monster, p.lifeSequence(), p.monsterDeploymentSequence(), 0);
    }

    /** The hunt and its landing, each committed; afterwards the monster is out on {@code target} at sortie {@code sortie + 1}. */
    static void deploy(RoundEngine engine, UUID roundId, UUID monster, int life, int sortie, UUID target, Commit commit)
            throws Exception {
        commit.accept(propose(engine, roundId, monster, life, sortie, target));
        commit.accept(landed(engine, roundId, monster));
    }
}
