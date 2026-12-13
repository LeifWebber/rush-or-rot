package dev.rushorrot.core.round;

import dev.rushorrot.core.hunt.PersonalHuntRequest;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Sends a camp monster out the only way the platform does: a personal hunt onto a human of the round
 * ({@link RoundEngine#proposePersonalHunt}), so every precondition the real entry checks applies. The target has to be
 * an online, active human outside its 初入荒野 shelter; a mid-round entrant's first life is sheltered unless the rules
 * shorten it, so fixtures usually let their quarry in through the assembly circle ({@link TestJoins#ready}).
 *
 * <p>A fixture that builds a round directly instead puts its monster out with {@link #deployed}: every deployed monster
 * hunts a quarry, so none can be built deployed on its own.
 */
public final class TestHunts {
    private TestHunts() {}

    /**
     * A quarry that is none of the round's humans, as when the human hunted has since left the round: no human counts
     * the monster among its hunters, and its fall locks no one.
     */
    public static final UUID ABSENT_QUARRY = new UUID(0x0A85E47L, 0x0A85E47L);

    /**
     * {@code monster} already out on {@code quarry}, landed, every other field kept: a snapshot edit for
     * fixtures that build a round directly ({@link Participant#deployedOn}). It runs none of the deployment rules; a
     * test about leaving the camp goes through {@link #deploy}.
     */
    public static Participant deployed(Participant monster, UUID quarry) {
        return monster.deployedOn(new Sortie(Optional.of(quarry), false, Optional.empty()));
    }

    /** {@link #deployed(Participant, UUID)} onto {@link #ABSENT_QUARRY}, for a fixture that only needs a monster out. */
    public static Participant deployed(Participant monster) { return deployed(monster, ABSENT_QUARRY); }

    /**
     * The personal hunt a camp monster asks for at the stated life and sortie, onto the target's current life. The
     * monster's form is read from the round, as the camp reads it when the request is made; the request stays a
     * proposal, so a stale identity or any refusal still throws here.
     */
    public static RoundTransition propose(RoundEngine engine, UUID roundId, UUID monster, int life, int sortie, UUID target) {
        var players = engine.committed().participants();
        var kind = Optional.ofNullable(players.get(monster)).map(Participant::monsterRole).orElse(MonsterRole.ZOMBIE);
        int targetLife = Optional.ofNullable(players.get(target)).map(Participant::lifeSequence).orElse(1);
        return engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(roundId, monster, life, sortie, kind, target, targetLife), sortie);
    }

    /** The platform's confirmation that a committed hunt's body reached its drop point. */
    public static RoundTransition landed(RoundEngine engine, UUID roundId, UUID monster) {
        var p = engine.committed().participants().get(monster);
        return engine.proposeMonsterLanded(UUID.randomUUID(), roundId, monster, p.lifeSequence(), p.monsterDeploymentSequence(), 0);
    }

    /**
     * A whole sortie as the platform runs it: the hunt, then its landing, each handed to {@code commit} before the
     * next is proposed. Afterwards the monster is out on {@code target} at sortie {@code sortie + 1}.
     */
    public static void deploy(RoundEngine engine, UUID roundId, UUID monster, int life, int sortie, UUID target,
            Consumer<RoundTransition> commit) {
        commit.accept(propose(engine, roundId, monster, life, sortie, target));
        commit.accept(landed(engine, roundId, monster));
    }

    /**
     * What {@code build} makes in {@code role}. A deployed monster is built in the camp and then sent out with
     * {@link #deployed(Participant)}, as no participant can be built deployed without its sortie: for fixtures that set
     * up a participant per role.
     */
    public static Participant inRole(ParticipantRole role, Function<ParticipantRole, Participant> build) {
        return role == ParticipantRole.MONSTER_DEPLOYED ? deployed(build.apply(ParticipantRole.MONSTER_LOBBY)) : build.apply(role);
    }
}
