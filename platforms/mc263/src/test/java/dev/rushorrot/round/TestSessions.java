package dev.rushorrot.round;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.Difficulty;
import dev.rushorrot.core.round.PlayerSkin;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Test defaults for {@link RoundSession}: silent diagnostics, no restored checkpoint, no server difficulty, unknown skins. */
public final class TestSessions {
    public static final String TEST_MOD_VERSION = "test";
    private TestSessions() {}

    public static RoundSession open(Path database, MonotonicClock clock, Executor callbacks) {
        return open(database, clock, callbacks, (message, error) -> {}, false, "");
    }

    public static RoundSession open(Path database, MonotonicClock clock, Executor callbacks,
            BiConsumer<String, Throwable> diagnostics, boolean restoredFullCheckpoint, String startupRecoveryMessage) {
        return new RoundSession(database, clock, callbacks, diagnostics, restoredFullCheckpoint, startupRecoveryMessage,
                () -> null, TEST_MOD_VERSION);
    }

    public static RoundSession open(Path database, MonotonicClock clock, Executor callbacks, Supplier<Difficulty> serverDifficulty) {
        return new RoundSession(database, clock, callbacks, (message, error) -> {}, false, "", serverDifficulty, TEST_MOD_VERSION);
    }

    /**
     * A mid-round entry (RUNNING/RESCUE only) with an unknown skin. The new life stays entering until the landing is
     * confirmed with {@link RoundSession#onOnline}; lobby entry is {@link #assemble}.
     */
    public static void join(RoundSession session, UUID playerId, String name, Consumer<RoundSession.Reply> reply) {
        session.requestJoin(playerId, name, (PlayerSkin) null, reply);
    }

    /** Registers or cancels assembly with an unknown skin. */
    public static void assemble(RoundSession session, UUID roundId, UUID playerId, String name, boolean ready,
            Consumer<RoundSession.Reply> reply) {
        session.requestAssembly(roundId, playerId, name, (PlayerSkin) null, ready, reply);
    }
}
