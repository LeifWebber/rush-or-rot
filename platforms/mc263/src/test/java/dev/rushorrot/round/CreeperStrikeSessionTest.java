package dev.rushorrot.round;

import static org.junit.jupiter.api.Assertions.*;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.persistence.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link RoundSession#creeperStruck}: lightning on a deployed paid creeper queues one {@code CREEPER_STRUCK} per sortie
 * however many bolts land, and a recovery that drops the queued strike forgets it with the queue (issue #114).
 */
class CreeperStrikeSessionTest {
    private static final TotemPlace DROPPED = new TotemPlace("minecraft:overworld", 0, 64, 0);
    private static final TotemPlace ARRIVAL = new TotemPlace("minecraft:the_end", 100, 49, 0);

    @TempDir Path temp;
    final UUID round = UUID.randomUUID(), creeper = UUID.randomUUID(), victim = UUID.randomUUID(), token = UUID.randomUUID(),
            quarry = UUID.randomUUID();
    final AtomicLong clock = new AtomicLong();
    final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();
    final List<String> committed = new ArrayList<>();

    @Test void repeatedBoltsOnOneSortieChargeOnce() throws Exception {
        try (var session = open(seed())) {
            for (int i = 0; i < 3; i++) session.creeperStruck(round, creeper, 1, 1);
            pump(() -> !session.mutationPending());
            session.creeperStruck(round, creeper, 1, 1);
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(List.of("CREEPER_STRUCK"), committed, "One upgrade, nothing else");
            assertEquals(CreeperTicket.CHARGED, ticket(session));
            assertTrue(queuedOnce(session).isEmpty(), "Nothing left waiting");
        }
    }

    /**
     * Online recovery rolls the round back to a saved point, so the sortie number a dropped strike was queued for comes
     * round again: the creeper's next outing from that point is the same life and sortie.
     */
    @Test void aStrikeDroppedByRecoveryDoesNotBlockTheSameSortieAfterRollback() throws Exception {
        Path path = seed();
        Path savePoint = path.resolveSibling("save-point.sqlite");
        try (var store = new SqliteRoundStore(path, "test", "test")) { store.exportCheckpoint(savePoint); }
        var saved = SqliteRoundStore.inspectLatest(savePoint).orElseThrow();
        try (var session = open(path)) {
            // A totem move is being written, so the strike waits in the queue behind it when the round fails.
            session.looseTotemMoved(round, token, ARRIVAL);
            assertTrue(session.mutationPending(), "The move is being written");
            session.creeperStruck(round, creeper, 1, 1);
            assertEquals(Set.of("strike/" + creeper + "/1/1"), queuedOnce(session), "The strike waits behind the move");
            session.adapterFailure("测试故障", new IllegalStateException("test"));
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.FAILED, session.state());

            session.suspendForOnlineRecovery();
            for (var suffix : List.of("", "-wal", "-shm")) Files.deleteIfExists(Path.of(path + suffix));
            Files.copy(savePoint, path);
            session.reloadOnlineCheckpoint(saved, "console:test", 1234);
            assertTrue(queuedOnce(session).isEmpty(), "The dropped strike's key goes with it");
            session.adaptersReady(round);
            pump(() -> !session.mutationPending());
            session.onOnline(creeper, "Creeper", true);
            pump(() -> !session.mutationPending());
            session.onOnline(quarry, "Quarry", true);
            pump(() -> !session.mutationPending());
            deploy(session);
            assertEquals(CreeperTicket.PLAIN, ticket(session), "The dropped strike never applied");

            committed.clear();
            session.creeperStruck(round, creeper, 1, 1);
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(List.of("CREEPER_STRUCK"), committed, "The same sortie number is struck again after rollback");
            assertEquals(CreeperTicket.CHARGED, ticket(session));
        }
    }

    void deploy(RoundSession session) throws Exception {
        var reply = TestSessions.deploy(session, this::pump, round, creeper, 1, 0, quarry);
        assertTrue(reply.success(), reply.message());
        var player = session.snapshot().orElseThrow().participants().get(creeper);
        assertEquals(ParticipantRole.MONSTER_DEPLOYED, player.role());
        assertEquals(1, player.monsterDeploymentSequence());
    }

    CreeperTicket ticket(RoundSession session) {
        return session.snapshot().orElseThrow().participants().get(creeper).wallet().creeperTicket();
    }

    @SuppressWarnings("unchecked")
    static Set<String> queuedOnce(RoundSession session) throws Exception {
        var field = RoundSession.class.getDeclaredField("queuedOnce");
        field.setAccessible(true);
        return (Set<String>) field.get(session);
    }

    Path seed() throws Exception {
        Path path = temp.toRealPath().resolve("strike-" + UUID.randomUUID() + ".sqlite");
        var rules = RulesConfig.defaults();
        var wallet = MonsterWallet.EMPTY.credit(50).unlockCreeper(MonsterCoins.creeperUnlockPrice(rules));
        // In the camp with a plain ticket; open() sends it out on sortie 1.
        var player = Participant.of(creeper, "Creeper", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.humanNanos = 100; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            d.monsterRole = MonsterRole.CREEPER; d.wallet = wallet;
        });
        // A paid creeper hunts only three stars and up: nine monster kills are three.
        var human = Participant.of(quarry, "Quarry", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.humanNanos = 100; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            d.threat = new HumanThreat(1, 9, 0, Set.of());
        });
        var players = new LinkedHashMap<UUID, Participant>(Map.of(creeper, player, quarry, human));
        var totems = new LinkedHashMap<UUID, LooseTotem>(Map.of(token,
                new LooseTotem(victim, 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), 0, DROPPED)));
        var snapshot = new RoundSnapshot(round, 1, 9, 0, rules, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null, totems);
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "FIXTURE")));
        }
        return path;
    }

    RoundSession open(Path path) throws Exception {
        var session = TestSessions.open(path, clock::get, callbacks::add);
        pump(() -> session.state() == RoundSession.State.OPEN);
        session.adaptersReady(round);
        pump(() -> !session.mutationPending());
        session.onOnline(creeper, "Creeper", true);
        pump(() -> !session.mutationPending());
        session.onOnline(quarry, "Quarry", true);
        pump(() -> !session.mutationPending());
        deploy(session);
        assertEquals(CreeperTicket.PLAIN, ticket(session));
        session.onCommitted((before, after) -> committed.add(session.committedEventType()));
        return session;
    }

    void pump(BooleanSupplier done) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            var callback = callbacks.poll(100, TimeUnit.MILLISECONDS);
            if (callback != null) callback.run();
        }
        assertTrue(done.getAsBoolean(), "server callback timeout");
    }
}
