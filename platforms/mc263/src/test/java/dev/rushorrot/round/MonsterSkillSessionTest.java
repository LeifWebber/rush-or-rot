package dev.rushorrot.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.persistence.SnapshotWrite;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Real SQLite/main-thread arbitration without Minecraft clients or visual acceptance. */
class MonsterSkillSessionTest {
    @TempDir Path temporary;
    private final UUID round = UUID.randomUUID(), player = UUID.randomUUID(), quarry = UUID.randomUUID();
    private static final long NOW = 1_800_000_000_000L;
    /** What one quiver reserves on an outing onto a one-star human. */
    private static final long QUIVER = MonsterSkill.SKELETON_QUIVER.cooldownMillis(1);
    private final AtomicLong clock = new AtomicLong();
    private final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();

    @Test void effectCallbackFollowsDurableReservationAndRepeatedUseIsRejectedAcrossReopen() throws Exception {
        Path path = seed();
        var effects = new AtomicInteger();
        try (var session = open(path)) {
            deploy(session, 4);
            var answer = new AtomicReference<RoundSession.Reply>();
            session.requestMonsterSkill(round, player, 3, 5, MonsterSkill.SKELETON_QUIVER, NOW, reply -> {
                if (reply.success()) {
                    try (var store = new SqliteRoundStore(path, "test")) {
                        var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
                        assertEquals(NOW + QUIVER, saved.participants().get(player).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
                    } catch (Exception error) { throw new AssertionError(error); }
                    effects.incrementAndGet();
                }
                answer.set(reply);
            });
            assertNull(answer.get());
            assertEquals(0, effects.get());
            assertTrue(session.snapshot().orElseThrow().participants().get(player).monsterSkillReadyAtMillis().isEmpty());
            // A repeat while the first is in flight waits for it, then meets the cooldown it reserved.
            var pending = new AtomicReference<RoundSession.Reply>();
            session.requestMonsterSkill(round, player, 3, 5, MonsterSkill.SKELETON_QUIVER, NOW, pending::set);
            assertNull(pending.get(), "Queued behind the write in flight");
            pump(() -> answer.get() != null && pending.get() != null);
            assertTrue(answer.get().success(), answer.get().message());
            assertEquals(1, effects.get());
            assertEquals(Refusal.SKILL_COOLDOWN, pending.get().refusal(), pending.get().message());
            assertFalse(session.mutationPending(), "The refused repeat writes nothing");
            reject(reply -> session.requestMonsterSkill(round, player, 3, 5, MonsterSkill.SKELETON_QUIVER, NOW, reply));
        }
        try (var session = open(path)) {
            var saved = session.snapshot().orElseThrow().participants().get(player);
            assertEquals(ParticipantRole.MONSTER_LOBBY, saved.role());
            assertEquals(QUIVER - 20_000, saved.monsterSkillRemainingMillis(MonsterSkill.SKELETON_QUIVER, NOW + 20_000));
            clock.addAndGet(45_000_000_000L);
            deploy(session, 5);
            reject(reply -> session.requestMonsterSkill(round, player, 3, 6, MonsterSkill.SKELETON_QUIVER, NOW + QUIVER - 1, reply));
            request(reply -> session.requestMonsterSkill(round, player, 3, 6, MonsterSkill.SKELETON_QUIVER, NOW + QUIVER, reply));
            assertEquals(NOW + 2 * QUIVER, session.snapshot().orElseThrow().participants().get(player).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
        }
    }

    @Test void sqliteSkillWriteFailureCannotEmitSuccessOrChangeTheDurableDeadline() throws Exception {
        Path path = seed();
        try (var session = open(path)) {
            deploy(session, 4);
            long version = session.snapshot().orElseThrow().version();
            try (var raw = DriverManager.getConnection("jdbc:sqlite:" + path); var sql = raw.createStatement()) {
                sql.execute("CREATE TRIGGER fail_skill BEFORE INSERT ON store_events "
                        + "WHEN NEW.event_type='MONSTER_SKILL_SKELETON_QUIVER' "
                        + "BEGIN SELECT RAISE(FAIL, 'fixture skill storage failure'); END");
                var effects = new AtomicInteger();
                var answer = new AtomicReference<RoundSession.Reply>();
                session.requestMonsterSkill(round, player, 3, 5, MonsterSkill.SKELETON_QUIVER, NOW, reply -> {
                    if (reply.success()) effects.incrementAndGet();
                    answer.set(reply);
                });
                assertNull(answer.get());
                pump(() -> answer.get() != null);
                assertFalse(answer.get().success());
                assertEquals(0, effects.get());
                assertEquals(RoundSession.State.FAILED, session.state());
                assertEquals(RoundPhase.RECOVERY_REQUIRED, session.snapshot().orElseThrow().phase());
                assertTrue(session.snapshot().orElseThrow().participants().get(player).monsterSkillReadyAtMillis().isEmpty());
                try (var store = new SqliteRoundStore(path, "test")) {
                    var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
                    assertEquals(version, saved.version());
                    assertTrue(saved.participants().get(player).monsterSkillReadyAtMillis().isEmpty());
                    assertFalse(saved.cleanShutdown());
                }
                sql.execute("DROP TRIGGER fail_skill");
            }
        }
    }

    @Test void failedNativeEffectCanRefundOnlyItsCurrentReservation() throws Exception {
        try (var session = open(seed())) {
            deploy(session, 4);
            request(reply -> session.requestMonsterSkill(round, player, 3, 5, MonsterSkill.SKELETON_QUIVER, NOW, reply));
            request(reply -> session.requestMonsterSkillCancelled(round, player, 3, 5, MonsterSkill.SKELETON_QUIVER,
                    NOW + QUIVER, 0, reply));
            assertEquals(0, session.snapshot().orElseThrow().participants().get(player).monsterSkillRemainingMillis(MonsterSkill.SKELETON_QUIVER, NOW));
            request(reply -> session.requestMonsterSkill(round, player, 3, 5, MonsterSkill.SKELETON_QUIVER, NOW, reply));
            reject(reply -> session.requestMonsterSkillCancelled(round, player, 3, 5, MonsterSkill.SKELETON_QUIVER,
                    NOW + QUIVER, 0, reply));
            assertEquals(NOW + QUIVER + 1, session.snapshot().orElseThrow().participants().get(player).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
        }
    }

    @Test void staleIdentityAndShutdownDoNotReserveCooldownOrCallSuccess() throws Exception {
        try (var session = open(seed())) {
            deploy(session, 4);
            reject(reply -> session.requestMonsterSkill(UUID.randomUUID(), player, 3, 5, MonsterSkill.SKELETON_QUIVER, NOW, reply));
            reject(reply -> session.requestMonsterSkill(round, player, 4, 5, MonsterSkill.SKELETON_QUIVER, NOW, reply));
            reject(reply -> session.requestMonsterSkill(round, player, 3, 4, MonsterSkill.SKELETON_QUIVER, NOW, reply));
            assertTrue(session.snapshot().orElseThrow().participants().get(player).monsterSkillReadyAtMillis().isEmpty());
            session.prepareStop();
            reject(reply -> session.requestMonsterSkill(round, player, 3, 5, MonsterSkill.SKELETON_QUIVER, NOW, reply));
            assertEquals(RoundSession.State.OPEN, session.state());
        }
    }

    private Path seed() throws Exception {
        return seed(MonsterRole.SKELETON, Map.of());
    }
    private Path seed(MonsterRole role, Map<MonsterSkill, Long> cooldowns) throws Exception {
        var path = temporary.toRealPath().resolve("monster-skills.sqlite");
        var base = RulesConfig.defaults();
        // The quiver is earned: assault at its top level (docs/plan/骷髅专武.md §5.1).
        var wallet = MonsterWallet.EMPTY.credit(176).chooseRole(base, MonsterRole.SKELETON);
        for (int level = 1; level < BowArm.MAX_LEVEL; level++)
            wallet = wallet.buy(base, MonsterRole.SKELETON, ShopOffer.ARMS_ASSAULT, wallet.nextPrice(base, ShopOffer.ARMS_ASSAULT));
        var participant = new Participant(player, "Monster", ParticipantRole.MONSTER_LOBBY, false, false,
                123, 0, 3, 0, role, 0, 4, cooldowns, wallet);
        // The one-star human every sortie hunts.
        var human = new Participant(quarry, "Quarry", ParticipantRole.HUMAN_ACTIVE, false, false, 0, 0, 1, false);
        var snapshot = new RoundSnapshot(round, 1, 123, 0, base, RoundPhase.RUNNING,
                PauseReason.SERVER_STOPPED, 123, 0, Map.of(player, participant, quarry, human), true, false, null);
        try (var store = new SqliteRoundStore(path, "test")) {
            store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "FIXTURE"));
        }
        return path;
    }

    private RoundSession open(Path path) throws Exception {
        var session = TestSessions.open(path, clock::get, callbacks::add);
        pump(() -> session.state() == RoundSession.State.OPEN);
        session.adaptersReady(round);
        pump(() -> !session.mutationPending());
        session.onOnline(player, "Monster", true);
        pump(() -> !session.mutationPending());
        session.onOnline(quarry, "Quarry", true);
        pump(() -> !session.mutationPending());
        return session;
    }

    private void deploy(RoundSession session, int sortie) throws Exception {
        var reply = TestSessions.deploy(session, this::pump, round, player, 3, sortie, quarry);
        assertTrue(reply.success(), reply.message());
    }

    private void request(Consumer<Consumer<RoundSession.Reply>> action) throws Exception {
        var answer = new AtomicReference<RoundSession.Reply>();
        action.accept(answer::set);
        pump(() -> answer.get() != null);
        assertTrue(answer.get().success(), answer.get().message());
    }
    private void reject(Consumer<Consumer<RoundSession.Reply>> action) throws Exception {
        var answer = new AtomicReference<RoundSession.Reply>();
        action.accept(answer::set);
        pump(() -> answer.get() != null);
        assertFalse(answer.get().success(), answer.get().message());
    }
    private void pump(BooleanSupplier done) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            var callback = callbacks.poll(100, TimeUnit.MILLISECONDS);
            if (callback != null) callback.run();
        }
        assertTrue(done.getAsBoolean(), "server callback timeout");
    }
}
