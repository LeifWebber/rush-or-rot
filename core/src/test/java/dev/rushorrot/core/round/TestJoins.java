package dev.rushorrot.core.round;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Entry proposals along the platform's two real entry paths, for tests that do not care about skins: a fresh event id and
 * no skin ({@code null}, as on an offline server). Tests about skins call the engine directly.
 *
 * <ul>
 *   <li>In the lobby a player enters through the assembly circle of the current round: {@link #ready} steps in,
 *       {@link #unready} registers without readiness or steps back out.</li>
 *   <li>After the start a player joins mid-round: {@link #admit} commits the new life while it is still entering, and
 *       {@link #landed} is the platform's later confirmation that it landed safely, from which its time counts.</li>
 * </ul>
 * The round start leaves the ready players it lets in entering in the same way, until {@link #landAll} confirms them, and
 * so does a revival ({@link RoundEngine#proposeRevival}) until {@link #landed} confirms the revived human.
 */
public final class TestJoins {
    private TestJoins() {}

    /** Steps into the current round's assembly circle: registered and ready in one transition. */
    public static RoundTransition ready(RoundEngine engine, UUID playerId, String name) {
        return assemble(engine, engine.committed().roundId(), playerId, name, true);
    }

    /** Registers in the current round's assembly without readiness, or cancels a readiness already given. */
    public static RoundTransition unready(RoundEngine engine, UUID playerId, String name) {
        return assemble(engine, engine.committed().roundId(), playerId, name, false);
    }

    public static RoundTransition assemble(RoundEngine engine, UUID roundId, UUID playerId, String name, boolean ready) {
        return engine.proposeAssembly(UUID.randomUUID(), roundId, playerId, name, (PlayerSkin) null, ready);
    }

    /** A mid-round entry, still waiting for {@link #landed}. */
    public static RoundTransition admit(RoundEngine engine, UUID playerId, String name) {
        return engine.proposeAdmissionJoin(UUID.randomUUID(), playerId, name, (PlayerSkin) null);
    }

    /** The platform confirms an admitted or revived player has safely landed and unlocks its session. */
    public static RoundTransition landed(RoundEngine engine, UUID playerId, String name) {
        return engine.proposeOnline(UUID.randomUUID(), playerId, name, true);
    }

    /**
     * The platform confirms every entering participant landed, as after the round start, handing each confirmation to
     * {@code commit} before proposing the next.
     */
    public static void landAll(RoundEngine engine, Consumer<RoundTransition> commit) {
        for (Participant p : List.copyOf(engine.committed().participants().values())) {
            if (p.entering()) commit.accept(landed(engine, p.id(), p.name()));
        }
    }
}
