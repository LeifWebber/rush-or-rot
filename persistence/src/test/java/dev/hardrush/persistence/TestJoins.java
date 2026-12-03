package dev.hardrush.persistence;

import dev.hardrush.core.round.PlayerSkin;
import dev.hardrush.core.round.RoundEngine;
import dev.hardrush.core.round.RoundTransition;
import java.util.UUID;

/** A skinless join with a fresh event id, for tests that do not care about skins. */
final class TestJoins {
    private TestJoins() {}

    static RoundTransition join(RoundEngine engine, UUID playerId, String name) {
        return engine.proposeJoin(UUID.randomUUID(), playerId, name, (PlayerSkin) null);
    }
}
