package dev.rushorrot.round;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.Difficulty;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.hunt.PersonalHuntRequest;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.PlayerSkin;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Test defaults for {@link RoundSession}: silent diagnostics, no restored checkpoint, no server difficulty, unknown skins. */
public final class TestSessions {
    public static final String TEST_MOD_VERSION = "test";
    public static final String TEST_RULES_VERSION = "test-rules";
    private TestSessions() {}

    public static RoundSession open(Path database, MonotonicClock clock, Executor callbacks) {
        return open(database, clock, callbacks, (message, error) -> {}, false, "");
    }

    public static RoundSession open(Path database, MonotonicClock clock, Executor callbacks,
            BiConsumer<String, Throwable> diagnostics, boolean restoredFullCheckpoint, String startupRecoveryMessage) {
        return new RoundSession(database, clock, callbacks, diagnostics, restoredFullCheckpoint, startupRecoveryMessage,
                () -> null, TEST_MOD_VERSION, TEST_RULES_VERSION);
    }

    /**
     * A session on variant base rules: a test that seeds a round on {@code baseRules} (at any difficulty) reads it back
     * with them, where production always reads saved rounds onto {@link RulesConfig#defaults()}.
     */
    public static RoundSession open(Path database, MonotonicClock clock, Executor callbacks, RulesConfig baseRules) {
        return new RoundSession(database, clock, callbacks, (message, error) -> {}, false, "", () -> null,
                TEST_MOD_VERSION, TEST_RULES_VERSION, baseRules);
    }

    public static RoundSession open(Path database, MonotonicClock clock, Executor callbacks, Supplier<Difficulty> serverDifficulty) {
        return new RoundSession(database, clock, callbacks, (message, error) -> {}, false, "", serverDifficulty, TEST_MOD_VERSION, TEST_RULES_VERSION);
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

    /** Runs the test's main-thread callbacks until {@code done} holds, failing the test on timeout. */
    @FunctionalInterface
    public interface Pump { void until(BooleanSupplier done) throws Exception; }

    /**
     * Sends a camp monster out the only way the camp does: a personal hunt onto {@code target}'s current life
     * ({@link RoundSession#requestPersonalHunt}) at the stated life and sortie. Returns its reply once handled; a
     * committed hunt is still landing, as before the platform finds the drop point. The target must be an online active
     * human outside its 初入荒野 shelter.
     */
    public static RoundSession.Reply hunt(RoundSession session, Pump pump, UUID roundId, UUID monster, int life, int sortie,
            UUID target) throws Exception {
        var players = session.snapshot().orElseThrow().participants();
        var kind = Optional.ofNullable(players.get(monster)).map(Participant::monsterRole).orElse(MonsterRole.ZOMBIE);
        int targetLife = Optional.ofNullable(players.get(target)).map(Participant::lifeSequence).orElse(1);
        var reply = new AtomicReference<RoundSession.Reply>();
        session.requestPersonalHunt(new PersonalHuntRequest(roundId, monster, life, sortie, kind, target, targetLife),
                sortie, reply::set);
        pump.until(() -> reply.get() != null);
        return reply.get();
    }

    /**
     * A whole sortie as the platform runs it: {@link #hunt}, then the landing reported once the body reached its drop
     * point ({@link RoundSession#monsterLanded}). Returns the hunt's reply after both committed; a refused hunt is not
     * landed.
     */
    public static RoundSession.Reply deploy(RoundSession session, Pump pump, UUID roundId, UUID monster, int life,
            int sortie, UUID target) throws Exception {
        var reply = hunt(session, pump, roundId, monster, life, sortie, target);
        if (reply.success()) {
            session.monsterLanded(roundId, monster, life, sortie + 1);
            pump.until(() -> !session.mutationPending());
        }
        return reply;
    }
}
