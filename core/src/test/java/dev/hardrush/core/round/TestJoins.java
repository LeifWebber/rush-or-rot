package dev.hardrush.core.round;

import java.util.UUID;

/**
 * Entry proposals for tests that do not care about skins: a fresh event id and no skin
 * ({@code null}, as on an offline server). Tests about skins call the engine directly.
 */
public final class TestJoins {
    private TestJoins() {}

    public static RoundTransition join(RoundEngine engine, UUID playerId, String name) {
        return engine.proposeJoin(UUID.randomUUID(), playerId, name, (PlayerSkin) null);
    }

    public static RoundTransition admit(RoundEngine engine, UUID playerId, String name) {
        return engine.proposeAdmissionJoin(UUID.randomUUID(), playerId, name, (PlayerSkin) null);
    }

    public static RoundTransition assemble(RoundEngine engine, UUID roundId, UUID playerId, String name, boolean ready) {
        return engine.proposeAssembly(UUID.randomUUID(), roundId, playerId, name, (PlayerSkin) null, ready);
    }
}
