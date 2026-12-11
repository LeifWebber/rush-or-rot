package dev.rushorrot.core.round;

import java.util.Set;
import java.util.UUID;

/** The platform's tick for tests that guard no assembly circle and attend no loose totem. */
public final class TestTicks {
    private TestTicks() {}

    /**
     * A tick with a fresh event id. A countdown that runs out here leaves its entrants entering, like on the server:
     * follow it with {@link TestJoins#landAll} where their time should count.
     */
    public static RoundTransition tick(RoundEngine engine) {
        return engine.proposeTick(UUID.randomUUID(), null, Set.of());
    }
}
