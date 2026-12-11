package dev.rushorrot.persistence;

import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.core.round.RoundEngine;
import dev.rushorrot.core.round.RoundTransition;
import java.util.UUID;

/**
 * Skinless entry proposals with a fresh event id along the platform's real entry paths: the lobby's assembly circle
 * ({@link #ready}) and a mid-round admission ({@link #admit}) the platform later confirms as {@link #landed}.
 */
final class TestJoins {
    private TestJoins() {}

    /** Steps into the current round's assembly circle: registered and ready in one transition. */
    static RoundTransition ready(RoundEngine engine, UUID playerId, String name) {
        return engine.proposeAssembly(UUID.randomUUID(), engine.committed().roundId(), playerId, name, (PlayerSkin) null, true);
    }

    /** A mid-round entry, still waiting for {@link #landed}. */
    static RoundTransition admit(RoundEngine engine, UUID playerId, String name) {
        return engine.proposeAdmissionJoin(UUID.randomUUID(), playerId, name, (PlayerSkin) null);
    }

    /** The platform confirms an admitted or revived player has safely landed and unlocks its session. */
    static RoundTransition landed(RoundEngine engine, UUID playerId, String name) {
        return engine.proposeOnline(UUID.randomUUID(), playerId, name, true);
    }
}
