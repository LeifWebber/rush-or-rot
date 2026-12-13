package dev.rushorrot.gametest;

import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.Sortie;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** Participants a test sets a round up with directly, outside the rules. */
public final class TestParticipants {
    private TestParticipants() {}

    /**
     * A quarry that is none of the round's humans, as when the human hunted has since left the round: no human counts
     * the monster among its hunters, and its fall locks no one.
     */
    public static final UUID ABSENT_QUARRY = new UUID(0x0A85E47L, 0x0A85E47L);

    /**
     * {@code monster} already out on {@code quarry}, landed, every other field kept
     * ({@link Participant#deployedOn}). It runs none of the deployment rules; a test about leaving the camp sends the
     * monster out through the round instead.
     */
    public static Participant deployed(Participant monster, UUID quarry) {
        return monster.deployedOn(new Sortie(Optional.of(quarry), false, Optional.empty()));
    }

    /** {@link #deployed(Participant, UUID)} onto {@link #ABSENT_QUARRY}, for a fixture that only needs a monster out. */
    public static Participant deployed(Participant monster) { return deployed(monster, ABSENT_QUARRY); }

    /**
     * What {@code build} makes in {@code role}. A deployed monster is built in the camp and then sent out with
     * {@link #deployed(Participant)}, as no participant can be built deployed without its sortie: for fixtures that set
     * up a participant per role.
     */
    public static Participant inRole(ParticipantRole role, Function<ParticipantRole, Participant> build) {
        return role == ParticipantRole.MONSTER_DEPLOYED ? deployed(build.apply(ParticipantRole.MONSTER_LOBBY)) : build.apply(role);
    }
}
