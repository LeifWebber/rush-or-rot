package dev.rushorrot.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.*;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.persistence.SnapshotWrite;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Ordering of buffered damage coins against terminal, death and disconnect commits; real SQLite, no client. */
class MonsterCoinTimingSessionTest {
    @TempDir Path temporary;
    private final UUID round = UUID.randomUUID(), human = UUID.randomUUID(), other = UUID.randomUUID(),
            monster = UUID.randomUUID(), dragon = UUID.randomUUID();
    private final AtomicLong clock = new AtomicLong();
    private final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();

    @Test void pendingDamageBeforeTheDragonIsCreditedOnTheTerminalTimeAndTheWinnerStands() throws Exception {
        try (var session = open(seed())) {
            clock.set(seconds(5));
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 4_000);
            var lethal = dragonKill(seconds(7));
            session.terminal().captureDragonDeath(lethal, dragon, null);
            // The batch closes later than the lethal hit; a flush on this later time used to run first.
            clock.set(seconds(9));
            session.terminal().finishDamageBatch(round, lethal.batchId());
            pump(() -> session.state() == RoundSession.State.FAILED
                    || session.snapshot().orElseThrow().result() != null && !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            var settled = session.snapshot().orElseThrow();
            assertEquals(RoundResult.Kind.COMPLETED, settled.result().kind());
            assertEquals(human, settled.result().winner());
            assertEquals(seconds(7), settled.challengeNanos(), "The race stops at the dragon, not at the coin flush");
            assertEquals(4, settled.participants().get(monster).wallet().coins(), "Damage before the dragon is paid once");
        }
    }

    @Test void aTerminalWithoutPendingDamageStillSettles() throws Exception {
        try (var session = open(seed())) {
            clock.set(seconds(7));
            var lethal = dragonKill(clock.get());
            session.terminal().captureDragonDeath(lethal, dragon, null);
            clock.set(seconds(9));
            session.terminal().finishDamageBatch(round, lethal.batchId());
            pump(() -> session.snapshot().orElseThrow().result() != null && !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(human, session.snapshot().orElseThrow().result().winner());
            assertEquals(0, session.snapshot().orElseThrow().participants().get(monster).wallet().coins());
        }
    }

    @Test void aSecondBatchKillingTheRecalledHunterIsSettledNotFatal() throws Exception {
        Path path = seed();
        try (var session = open(path)) {
            clock.set(seconds(5));
            var first = UUID.randomUUID();
            session.terminal().captureDeath(round, human, 1, 0, first, lethal(first, human, new CombatActor(monster, ParticipantRole.MONSTER_DEPLOYED, 1, 3)).origin(), false);
            session.terminal().captureLethalEvidence(lethal(first, human, new CombatActor(monster, ParticipantRole.MONSTER_DEPLOYED, 1, 3)));
            session.terminal().finishDamageBatch(round, first);
            assertTrue(session.mutationPending(), "The kill's batch is still being written");
            // Before that write completes, another human kills the still-deployed hunter in a separate batch.
            var second = UUID.randomUUID();
            session.terminal().captureDeath(round, monster, 1, 3, second, Optional.empty(), true);
            session.terminal().captureLethalEvidence(lethal(second, monster, new CombatActor(other, ParticipantRole.HUMAN_ACTIVE, 1, 0)));
            session.terminal().finishDamageBatch(round, second);
            clock.set(seconds(6));
            settle(session);
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            var hunter = session.snapshot().orElseThrow().participants().get(monster);
            assertEquals(ParticipantRole.MONSTER_LOBBY, hunter.role());
            assertEquals(3, hunter.monsterDeploymentSequence(), "The recalled sortie is not ended twice");
            assertEquals(1, hunter.revivalCharges());
            // A kill pays no head bounty, and the already-ended sortie earns nothing from its later death.
            assertEquals(0, hunter.wallet().coins(), "The already-ended sortie earns nothing from its later death");
            var victim = session.snapshot().orElseThrow().participants().get(human);
            assertEquals(ParticipantRole.MONSTER_LOBBY, victim.role());
            assertEquals(0, victim.wallet().coins(), "The slain human's coin fund is not paid on arrival");
            assertEquals(8, victim.wallet().dues().starterCoins(), "It waits at the witch, by the stars the human died with");
            assertEquals(RoundPhase.RUNNING, session.snapshot().orElseThrow().phase(), "Another human is still racing");
        }
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload()).participants().get(monster);
            assertEquals(1, saved.revivalCharges());
            assertEquals(ParticipantRole.MONSTER_LOBBY, saved.role());
        }
    }

    @Test void ownArrowHitsOfOneFlushAreGatheredBesideTheirDamage() throws Exception {
        try (var session = open(seed(HumanThreat.NONE, MonsterRole.SKELETON, gatherer()))) {
            clock.set(seconds(5));
            session.tick();
            pump(() -> !session.mutationPending());
            int before = coins(session);
            // Two of the sortie's own arrows and one other hit on the same human, all inside one flush.
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 2_000, true);
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 1_500, true);
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 1_500, false);
            clock.addAndGet(seconds(1));
            session.tick();
            pump(() -> !session.mutationPending());
            assertEquals(before + 5 + 2, coins(session), "Five points of damage, and one more coin for each arrow that landed");
            var gathered = session.snapshot().orElseThrow().participants().get(monster).wallet().sortieGather().get(human);
            assertEquals(2_000, gathered.countedMilli(), "The buffer adds the hits up rather than keeping the last one");
            clock.addAndGet(seconds(1));
            session.tick();
            pump(() -> !session.mutationPending());
            assertEquals(before + 5 + 2, coins(session), "A later flush never pays them again");
        }
    }

    @Test void damageBufferedBeforeADisconnectIsPaidOnceAndNeverToTheNextSortie() throws Exception {
        Path path = seed();
        try (var session = open(path)) {
            clock.set(seconds(5));
            session.tick();
            pump(() -> !session.mutationPending());
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 2_500);
            session.onOnline(monster, "Monster", false);
            pump(() -> !session.mutationPending());
            assertEquals(ParticipantRole.MONSTER_LOBBY, session.snapshot().orElseThrow().participants().get(monster).role(),
                    "The disconnect ends the sortie before the next one-second flush");
            clock.addAndGet(seconds(1));
            session.tick();
            pump(() -> !session.mutationPending());
            assertEquals(2, coins(session), "The late flush still belongs to the ended sortie");
            clock.addAndGet(seconds(1));
            session.tick();
            pump(() -> !session.mutationPending());
            assertEquals(2, coins(session), "A later flush never pays it again");

            session.onOnline(monster, "Monster", true);
            pump(() -> !session.mutationPending());
            clock.addAndGet(seconds(46));
            deploy(session, 3);
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 9_000);
            session.damageCredit().recordMonsterDamage(round, monster, 1, 4, human, 1_000);
            clock.addAndGet(seconds(1));
            session.tick();
            pump(() -> !session.mutationPending());
            assertEquals(3, coins(session), "Only the new sortie's damage counts; the old sortie's late entry is refused");
            // A normal stop credits what is still buffered inside the stop boundary.
            session.damageCredit().recordMonsterDamage(round, monster, 1, 4, human, 1_500);
        }
        try (var session = open(path)) {
            assertEquals(4, coins(session), "Buffered damage survives a normal stop exactly once");
        }
    }

    /** Online recovery rewinds to a save point: hits buffered in the rewound stretch are never paid (issue #114). */
    @Test void damageBufferedWhenTheRoundFailsIsForgottenByARollback() throws Exception {
        Path path = seed();
        Path savePoint = path.resolveSibling("save-point.sqlite");
        try (var session = open(path)) {
            clock.set(seconds(5));
            session.tick();
            pump(() -> !session.mutationPending());
            assertTrue(session.beginFullCheckpoint());
            var saved = session.exportFullCheckpoint(savePoint);
            session.endFullCheckpoint();
            int before = coins(session);

            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 4_000);
            session.adapterFailure("测试故障", new IllegalStateException("test"));
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.FAILED, session.state());

            session.suspendForOnlineRecovery();
            for (var suffix : List.of("", "-wal", "-shm")) java.nio.file.Files.deleteIfExists(Path.of(path + suffix));
            java.nio.file.Files.copy(savePoint, path);
            session.reloadOnlineCheckpoint(saved, "console:test", 1234);
            session.adaptersReady(round);
            pump(() -> !session.mutationPending());
            clock.addAndGet(seconds(1));
            session.tick();
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(3, session.snapshot().orElseThrow().participants().get(monster).monsterDeploymentSequence(),
                    "The save point is inside the same sortie the hits were for");
            assertEquals(before, coins(session), "The rewound hits are not credited");
        }
    }

    @Test void recentPlayerDamageSurvivesEnvironmentalEvidenceAndDuplicateDeathCallbacks() throws Exception {
        Path path = seed();
        try (var session = open(path)) {
            var batch = UUID.randomUUID();
            session.terminal().captureDeath(round, monster, 1, 3, batch, Optional.empty(), true);
            // AFTER_DEATH is followed by the final environmental hit's evidence, with no player origin.
            session.terminal().captureLethalEvidence(new CombatEvent(round, UUID.randomUUID(), batch, 1, monster,
                    Optional.empty(), CombatEvent.Attribution.PENDING_VERIFICATION, "minecraft:fall",
                    Optional.empty(), Optional.empty(), 20, true, clock.get()));
            session.terminal().captureDeath(round, monster, 1, 3, batch, Optional.empty(), false);
            session.terminal().finishDamageBatch(round, batch);
            settle(session);
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(12, coins(session), "Later evidence must preserve the native memory captured at death");
            session.terminal().captureDeath(round, monster, 1, 3, UUID.randomUUID(), Optional.empty(), true);
            session.terminal().finishDamageBatch(round, batch);
            settle(session);
            assertEquals(12, coins(session), "Repeated callbacks cannot award the death twice");
        }
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload()).participants().get(monster);
            assertEquals(12, saved.wallet().coins(), "The environmental death reward is durable");
        }
    }

    @Test void recentPlayerDamageRewardsADeathWithoutACombatBatch() throws Exception {
        try (var session = open(seed())) {
            session.terminal().captureDeath(round, monster, 1, 3, null, Optional.empty(), true);
            settle(session);
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(12, coins(session));
        }
    }

    @Test void worthCountsBufferedQueuedPendingAndCommittedDamageExactlyOnce() throws Exception {
        try (var session = open(seed())) {
            assertEquals(OptionalInt.of(10_000), session.monsterWorth(monster), "A fresh sortie is worth the base");
            clock.set(seconds(5));
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 4_000);
            assertEquals(OptionalInt.of(14_000), session.monsterWorth(monster), "A buffered hit counts before any flush");
            clock.set(seconds(6));
            session.tick();
            assertTrue(session.mutationPending(), "The first flush is being written");
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 2_000);
            clock.set(seconds(7));
            session.tick();
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 1_000);
            assertEquals(OptionalInt.of(17_000), session.monsterWorth(monster),
                    "The pending write, the queued flush behind it and the buffer each count once");
            clock.set(seconds(8));
            settle(session);
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(7, coins(session));
            assertEquals(OptionalInt.of(17_000), session.monsterWorth(monster));
            assertTrue(session.monsterWorth(human).isEmpty(), "Only a deployed monster body has worth");
            session.terminal().captureDeath(round, monster, 1, 3, null, Optional.empty(), true);
            settle(session);
            assertTrue(session.monsterWorth(monster).isEmpty(), "A body back in the camp has no worth");
        }
    }

    @Test void theBountyWeightIsFixedWhenTheHitLandsEvenIfTheVictimThenDies() throws Exception {
        // 43 points: on its way through the End, five stars.
        var strong = new HumanThreat(1, 0, 0, Set.of("minecraft:story/enter_the_end", "minecraft:story/follow_ender_eye",
                "minecraft:story/shiny_gear", "minecraft:nether/obtain_blaze_rod", "minecraft:story/enter_the_nether",
                "minecraft:story/mine_diamond", "minecraft:nether/find_fortress"));
        try (var session = open(seed(strong))) {
            clock.set(seconds(5));
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 4_000);
            assertEquals(OptionalInt.of(20_000), session.monsterWorth(monster), "Four points at five stars weigh ten");
            // The human dies before the buffered hit is written; the blow keeps the stars it landed with.
            session.terminal().captureDeath(round, human, 1, 0, null, Optional.empty(), false);
            settle(session);
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(0, dev.rushorrot.core.round.Bounty.threat(session.snapshot().orElseThrow().rules(),
                    session.snapshot().orElseThrow().participants().get(human)), "The dead life's threat is gone");
            assertEquals(20_000, committedWorth(session));
            assertEquals(10, coins(session));
        }
    }

    @Test void theCapCountsHitsInTheOrderTheyLandedAcrossChangingStars() throws Exception {
        // 31 points: blaze rods and diamond gear, four stars.
        var strong = new HumanThreat(1, 0, 0, Set.of("minecraft:story/enter_the_nether", "minecraft:story/mine_diamond",
                "minecraft:nether/find_fortress", "minecraft:nether/obtain_blaze_rod", "minecraft:story/shiny_gear",
                "minecraft:story/smelt_iron", "minecraft:story/obtain_armor", "minecraft:story/iron_tools"));
        try (var session = open(seed(strong))) {
            clock.set(seconds(5));
            // A first flush at this time, so the hits below share one buffer.
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, other, 1);
            session.tick();
            settle(session);
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 6_000);           // four stars
            session.threatMilestone(round, human, 1, "minecraft:story/enter_the_end");
            settle(session);
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 10_000);          // still four: 41 points
            session.threatMilestone(round, human, 1, "minecraft:story/follow_ender_eye");
            settle(session);
            session.damageCredit().recordMonsterDamage(round, monster, 1, 3, human, 6_000);           // five stars: 49 points
            clock.set(seconds(7));
            settle(session);
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            // The 20-point cap leaves 4 of the last hit: 6 × 2 + 10 × 2 + 4 × 2.5.
            assertEquals(42, coins(session));
        }
    }

    private int committedWorth(RoundSession session) {
        var round = session.snapshot().orElseThrow();
        return dev.rushorrot.core.round.MonsterWorth.milliLevels(round.rules(), round.participants().get(monster).wallet());
    }

    private int coins(RoundSession session) { return session.snapshot().orElseThrow().participants().get(monster).wallet().coins(); }

    private static long seconds(long value) { return TimeUnit.SECONDS.toNanos(value); }

    private CombatEvent dragonKill(long time) {
        var actor = new CombatActor(human, ParticipantRole.HUMAN_ACTIVE, 1, 0);
        var origin = new CombatOrigin(round, UUID.randomUUID(), actor, AttackKind.ARROW, Optional.of(UUID.randomUUID()), List.of());
        return new CombatEvent(round, UUID.randomUUID(), UUID.randomUUID(), 1, dragon, Optional.of(origin),
                CombatEvent.Attribution.HUMAN, "minecraft:arrow", origin.directEntityId(), Optional.of(human), 1, true, time);
    }

    private CombatEvent lethal(UUID batch, UUID victim, CombatActor actor) {
        var origin = Optional.of(new CombatOrigin(round, UUID.randomUUID(), actor, AttackKind.MELEE, Optional.empty(), List.of()));
        return new CombatEvent(round, UUID.randomUUID(), batch, 1, victim, origin, CombatEvent.classify(round, origin),
                "minecraft:mob_attack", Optional.empty(), Optional.of(actor.playerId()), 20, true, clock.get());
    }

    private Path seed() throws Exception { return seed(HumanThreat.NONE); }

    private Path seed(HumanThreat humanThreat) throws Exception { return seed(humanThreat, MonsterRole.ZOMBIE, MonsterWallet.EMPTY); }

    /** A skeleton's wallet with the steady upgrade at its top level, which earns the gathering skill, and nothing left to spend. */
    private static MonsterWallet gatherer() {
        var rules = RulesConfig.defaults();
        var wallet = MonsterWallet.EMPTY.credit(176).chooseRole();
        for (int level = 1; level < BowArm.MAX_LEVEL; level++)
            wallet = wallet.buy(rules, MonsterRole.SKELETON, ShopOffer.ARMS_STEADY, wallet.nextPrice(rules, ShopOffer.ARMS_STEADY));
        assertTrue(wallet.bowArms().has(BowSkill.GATHER));
        assertEquals(0, wallet.coins());
        return wallet;
    }

    private Path seed(HumanThreat humanThreat, MonsterRole monsterRole, MonsterWallet monsterWallet) throws Exception {
        var path = temporary.toRealPath().resolve("coins.sqlite");
        var players = new LinkedHashMap<UUID, Participant>();
        players.put(human, Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.humanNanos = 100; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            d.threat = humanThreat;
        }));
        players.put(other, Participant.of(other, "Other", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.humanNanos = 100; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        }));
        players.put(monster, Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.humanNanos = 100; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            d.monsterRole = monsterRole; d.monsterDeploymentSequence = 2; d.wallet = monsterWallet;
        }));
        var snapshot = new RoundSnapshot(round, 1, 123, 0, RulesConfig.defaults(), RoundPhase.RUNNING,
                PauseReason.SERVER_STOPPED, 0, 0, players, true, false, null);
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "FIXTURE"));
        }
        return path;
    }

    /** Opens the round with every participant online and the hunter deployed onto {@link #other} as sortie 3. */
    private RoundSession open(Path path) throws Exception {
        var session = TestSessions.open(path, clock::get, callbacks::add);
        pump(() -> session.state() == RoundSession.State.OPEN);
        session.adaptersReady(round);
        pump(() -> !session.mutationPending());
        for (var id : List.of(human, other, monster)) {
            session.onOnline(id, id == human ? "Human" : id == other ? "Other" : "Monster", true);
            pump(() -> !session.mutationPending());
        }
        var hunter = session.snapshot().orElseThrow().participants().get(monster);
        if (hunter.monsterDeploymentSequence() == 2) deploy(session, 2);
        return session;
    }

    /** Hunts the plain one-star human, so the quarry's stars never depend on the threat a test gives {@link #human}. */
    private void deploy(RoundSession session, int sortie) throws Exception {
        var reply = TestSessions.deploy(session, this::pump, round, monster, 1, sortie, other);
        assertTrue(reply.success(), reply.message());
    }

    private void request(java.util.function.Consumer<java.util.function.Consumer<RoundSession.Reply>> action) throws Exception {
        var answer = new AtomicReference<RoundSession.Reply>();
        action.accept(answer::set);
        pump(() -> answer.get() != null);
        assertTrue(answer.get().success(), answer.get().message());
    }

    /** Commits every queued event, including ones waiting behind an in-flight write. */
    private void settle(RoundSession session) throws Exception {
        for (int i = 0; i < 6; i++) {
            pump(() -> !session.mutationPending());
            session.tick();
        }
        pump(() -> !session.mutationPending());
    }

    private void pump(BooleanSupplier done) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            var callback = callbacks.poll(50, TimeUnit.MILLISECONDS);
            if (callback != null) callback.run();
        }
        assertTrue(done.getAsBoolean(), "server callback timeout");
    }
}
