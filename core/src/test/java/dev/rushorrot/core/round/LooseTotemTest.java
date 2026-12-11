package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.config.GameMode;
import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Released revival totems and in-place saves (docs/plan/复生图腾掉落.md 1.5, docs/plan/复生图腾守恒.md 1.1 to 1.4). */
class LooseTotemTest {
    private final UUID round = UUID.randomUUID();
    private final UUID killer = UUID.randomUUID();
    private final UUID victim = UUID.randomUUID();
    private final UUID bystander = UUID.randomUUID();
    private final UUID monster = UUID.randomUUID();
    private final UUID batch = UUID.randomUUID();
    private final Clock clock = new Clock();

    private static final class Clock implements MonotonicClock {
        long now;
        public long nanoTime() { return now; }
        void seconds(long value) { now += value * 1_000_000_000L; }
    }

    private static void apply(RoundEngine engine, RoundTransition event) { assertTrue(engine.accept(event)); }

    private static Participant human(UUID id) {
        return new Participant(id, "Human", ParticipantRole.HUMAN_ACTIVE, true, false, 100, 50, 1, false);
    }

    private Participant monster(int charges) {
        return new Participant(monster, "Monster", ParticipantRole.MONSTER_LOBBY, true, false,
                70, 20, 1, charges, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 3, Map.of());
    }

    private RoundEngine fixture(GameMode mode, Participant... participants) {
        return fixture(mode, Map.of(), participants);
    }

    private RoundEngine fixture(GameMode mode, Map<UUID, LooseTotem> totems, Participant... participants) {
        Map<UUID, Participant> players = new LinkedHashMap<>();
        for (var p : participants) players.put(p.id(), p);
        var stored = new RoundSnapshot(round, 1, 123, 0, RulesConfig.defaults().withMode(mode),
                RoundPhase.RUNNING, PauseReason.SERVER_STOPPED, 100, 0, players, true, false, null, totems);
        var engine = RoundEngine.restore(stored, clock);
        for (var p : participants) if (p.online()) apply(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        return engine;
    }

    private CombatOrigin origin(UUID owner, ParticipantRole role, int life, int sortie, AttackKind kind) {
        return new CombatOrigin(round, UUID.randomUUID(), new CombatActor(owner, role, life, sortie), kind,
                switch (kind) {
                    case ARROW, TNT, END_CRYSTAL -> Optional.of(UUID.randomUUID());
                    default -> Optional.empty();
                }, List.of());
    }

    private CombatOrigin humanHit(UUID owner) { return origin(owner, ParticipantRole.HUMAN_ACTIVE, 1, 0, AttackKind.MELEE); }

    private CombatOrigin monsterHit() { return origin(monster, ParticipantRole.MONSTER_DEPLOYED, 1, 4, AttackKind.MELEE); }

    private RoundDeath death(RoundEngine engine, UUID id, CombatOrigin credit, UUID token) {
        var p = engine.view().participants().get(id);
        var source = Optional.ofNullable(credit);
        var lethal = new CombatEvent(round, UUID.randomUUID(), batch, 1, id, source, CombatEvent.classify(round, source),
                "test:actual_lethal", Optional.empty(), Optional.empty(), 20, true, clock.now);
        return new RoundDeath(id, p.lifeSequence(), p.monsterDeploymentSequence(), Optional.of(lethal), source, false,
                Optional.ofNullable(token).map(t -> new TotemDropSpot(t, PLACE)));
    }

    /** Where every drop of these tests lies; the engine keeps it as given. */
    static final TotemPlace PLACE = new TotemPlace("minecraft:overworld", 10, 64, -20);

    private static Optional<TotemDropSpot> spot(UUID token) { return Optional.of(new TotemDropSpot(token, PLACE)); }

    private RoundTransition batch(RoundEngine engine, RoundDeath... deaths) {
        return engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(deaths), null);
    }

    /** {@code killer} kills {@code victim}; the bystander keeps the round going. */
    private RoundEngine dropped(UUID token) {
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim), human(bystander));
        apply(engine, batch(engine, death(engine, victim, humanHit(killer), token)));
        assertTrue(engine.view().looseTotems().containsKey(token));
        return engine;
    }

    private Participant player(RoundEngine engine, UUID id) { return engine.view().participants().get(id); }

    private LooseTotem byHuman(long at) { return new LooseTotem(victim, 1, LooseTotem.Source.HUMAN, Optional.of(killer), at, PLACE); }

    private static Optional<TotemDrop.Release> dropped(LooseTotem.Source source, UUID killer) {
        return Optional.of(new TotemDrop.Release.Dropped(source, Optional.ofNullable(killer)));
    }

    private static final Optional<TotemDrop.Release> UNCLAIMED = dropped(LooseTotem.Source.UNCLAIMED, null);

    private RoundTransition pickup(RoundEngine engine, UUID token, UUID player) {
        var p = player(engine, player);
        return engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, player,
                p == null ? 1 : p.lifeSequence(), p == null ? 0 : p.monsterDeploymentSequence());
    }

    // ---- Registration (plan 1.1) ----

    @Test void aHumanKillRegistersTheDropAtItsChallengeTimeAndPaysTheKillerNothing() {
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim));
        var token = UUID.randomUUID();
        clock.seconds(7);
        var death = death(engine, victim, humanHit(killer), token);
        assertEquals(dropped(LooseTotem.Source.HUMAN, killer), TotemDrop.release(engine.view(), death),
                "The platform's prediction at the moment of death");
        long challenge = engine.view().challengeNanos();
        apply(engine, batch(engine, death));
        assertEquals(Map.of(token, byHuman(challenge)), engine.view().looseTotems());
        assertEquals(0, player(engine, killer).revivalCharges());
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(engine, victim).role());
    }

    @Test void aMonsterKillStillPaysOneChargeRecallsTheHunterAndDropsNothing() {
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim), monster(0));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        var death = death(engine, victim, monsterHit(), UUID.randomUUID());
        assertEquals(Optional.of(new TotemDrop.Release.ToMonster(monster)), TotemDrop.release(engine.view(), death));
        apply(engine, batch(engine, death));
        assertEquals(1, player(engine, monster).revivalCharges());
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(engine, monster).role(), "revivalFirst recalls the hunter");
        assertTrue(engine.view().looseTotems().isEmpty());
    }

    @Test void mutualKillsAndAKillerWhoAlreadyDiedStillDrop() {
        // Both humans die in one batch, each credited to the other.
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim), human(bystander));
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        apply(engine, batch(engine, death(engine, victim, humanHit(killer), a), death(engine, killer, humanHit(victim), b)));
        assertEquals(Set.of(a, b), engine.view().looseTotems().keySet());
        assertEquals(Optional.of(killer), engine.view().looseTotems().get(a).killer());
        assertEquals(Optional.of(victim), engine.view().looseTotems().get(b).killer());
        // The archer died earlier; their arrow, launched as a human, lands afterwards.
        var late = fixture(GameMode.HARDCORE, human(killer), human(victim), human(bystander));
        var arrow = origin(killer, ParticipantRole.HUMAN_ACTIVE, 1, 0, AttackKind.ARROW);
        apply(late, batch(late, death(late, killer, null, null)));
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(late, killer).role());
        var token = UUID.randomUUID();
        apply(late, batch(late, death(late, victim, arrow, token)));
        assertEquals(Optional.of(killer), late.view().looseTotems().get(token).killer());
        assertEquals(0, player(late, killer).revivalCharges());
    }

    @Test void anAccidentOrASuicideDropsAnUnclaimedTotemWithoutAKiller() {
        for (var credit : java.util.Arrays.asList(null, humanHit(victim))) {
            var engine = fixture(GameMode.HARDCORE, human(killer), human(victim));
            var token = UUID.randomUUID();
            var death = death(engine, victim, credit, token);
            assertEquals(UNCLAIMED, TotemDrop.release(engine.view(), death), String.valueOf(credit));
            long at = engine.view().challengeNanos();
            apply(engine, batch(engine, death));
            assertEquals(Map.of(token, new LooseTotem(victim, 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), at, PLACE)),
                    engine.view().looseTotems());
            assertEquals(0, player(engine, killer).revivalCharges());
        }
    }

    @Test void normalRoundsAndDeathsWithoutATokenRegisterNothing() {
        var normal = fixture(GameMode.NORMAL, human(killer), human(victim));
        var normalDeath = death(normal, victim, humanHit(killer), UUID.randomUUID());
        assertEquals(Optional.empty(), TotemDrop.release(normal.view(), normalDeath));
        apply(normal, batch(normal, normalDeath));
        assertTrue(normal.view().looseTotems().isEmpty());

        var untokened = fixture(GameMode.HARDCORE, human(killer), human(victim));
        var plain = death(untokened, victim, humanHit(killer), null);
        assertTrue(TotemDrop.release(untokened.view(), plain).isPresent(), "Released, but the platform dropped nothing");
        apply(untokened, batch(untokened, plain));
        assertTrue(untokened.view().looseTotems().isEmpty());
        assertEquals(0, player(untokened, killer).revivalCharges());
    }

    @Test void aStaleRoundOriginAnOutsiderOrAnIndirectAttackDropsUnclaimed() {
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim));
        var view = engine.view();
        var stale = humanHit(killer);
        stale = new CombatOrigin(UUID.randomUUID(), stale.originId(), stale.actor(), stale.kind(), stale.directEntityId(), List.of());
        for (var credit : java.util.Arrays.asList(stale, humanHit(UUID.randomUUID()),
                origin(killer, ParticipantRole.HUMAN_ACTIVE, 1, 0, AttackKind.SUMMON),
                origin(killer, ParticipantRole.HUMAN_ACTIVE, 1, 0, AttackKind.CREEPER),
                origin(killer, ParticipantRole.MONSTER_DEPLOYED, 1, 1, AttackKind.MELEE))) {
            var death = death(engine, victim, credit, UUID.randomUUID());
            assertFalse(TotemDrop.qualifies(view, victim, death.killCredit()), String.valueOf(credit));
            assertEquals(UNCLAIMED, TotemDrop.release(view, death), String.valueOf(credit));
        }
        // A monster's body is not a human life: nothing is released.
        var hunting = fixture(GameMode.HARDCORE, human(killer), monster(0));
        apply(hunting, hunting.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        assertEquals(Optional.empty(), TotemDrop.release(hunting.view(), death(hunting, monster, humanHit(killer), UUID.randomUUID())));
    }

    @Test void aMonsterThatLeftTheRoundEarnsNothingAndTheTotemDropsUnclaimed() {
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim), monster(0));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        var hit = monsterHit();
        apply(engine, engine.proposeParticipationExit(UUID.randomUUID(), round, monster, ParticipantRole.MONSTER_DEPLOYED, 1, 4,
                ParticipantRole.WITHDRAWN));
        var token = UUID.randomUUID();
        apply(engine, batch(engine, death(engine, victim, hit, token)));
        assertEquals(LooseTotem.Source.UNCLAIMED, engine.view().looseTotems().get(token).source());
        assertEquals(0, player(engine, monster).revivalCharges());
    }

    @Test void aKillerRevivedBeforeTheBatchCommitsLeavesTheTotemOnTheFloorWhereThePlatformPreparedIt() {
        // Issue #113: its zombie, left behind, kills while the monster is already reviving at the altar.
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim), monster(1));
        var summoned = origin(monster, ParticipantRole.MONSTER_DEPLOYED, 1, 3, AttackKind.SUMMON);
        var token = UUID.randomUUID();
        var death = death(engine, victim, summoned, token);
        assertEquals(Optional.of(new TotemDrop.Release.ToMonster(monster)), TotemDrop.release(engine.view(), death),
                "The platform's judgement at the death: the monster's kill, so it prepared the drop without spawning it");
        apply(engine, engine.proposeRevival(UUID.randomUUID(), round, monster, 1, 3));
        long at = engine.view().challengeNanos();
        apply(engine, batch(engine, death));
        assertEquals(Map.of(token, new LooseTotem(victim, 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), at, PLACE)),
                engine.view().looseTotems(), "The engine's judgement on commit drops it, at the prepared place");
        assertEquals(ParticipantRole.HUMAN_ACTIVE, player(engine, monster).role());
        assertEquals(0, player(engine, monster).revivalCharges(), "The revived human is not paid");
    }

    @Test void aCompletionOrAFailingBatchLeavesNoRegistration() {
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim));
        var token = UUID.randomUUID();
        var completed = new RoundResult(RoundResult.Kind.COMPLETED, killer, "dragon");
        apply(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(death(engine, victim, humanHit(killer), token)), completed));
        assertEquals(RoundPhase.SETTLING, engine.view().phase());
        assertTrue(engine.view().looseTotems().isEmpty());

        var failing = fixture(GameMode.HARDCORE, human(killer), human(victim));
        apply(failing, batch(failing, death(failing, victim, humanHit(killer), UUID.randomUUID()),
                death(failing, killer, humanHit(victim), UUID.randomUUID())));
        assertEquals(RoundPhase.SETTLING, failing.view().phase());
        assertEquals(RoundResult.Kind.FAILED, failing.view().result().kind());
        assertTrue(failing.view().looseTotems().isEmpty());
    }

    // ---- A totem on the ground keeps the rescue open (plan 3.3, revised 2026-12-03) ----

    /** One human and one monster out on a sortie; the human then dies with nobody to credit, dropping {@code token}. */
    private RoundEngine lastHumanFallsNearAHunter(UUID token) {
        var engine = fixture(GameMode.HARDCORE, human(victim), monster(0));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        apply(engine, batch(engine, death(engine, victim, null, token)));
        return engine;
    }

    @Test void theLastHumansDropOpensARescueForAMonsterAlreadyOut() {
        var token = UUID.randomUUID();
        var engine = lastHumanFallsNearAHunter(token);
        assertEquals(RoundPhase.RESCUE, engine.view().phase());
        assertEquals(RoundEngine.rescueMillis(engine.view().rules()), engine.view().remainingPhaseMillis());
        assertTrue(engine.view().looseTotems().containsKey(token), "The drop that opened the rescue stays to be taken");

        apply(engine, pickup(engine, token, monster));
        assertEquals(RoundPhase.RESCUE, engine.view().phase(), "Taking it neither ends nor extends the rescue");
        var holder = player(engine, monster);
        assertEquals(ParticipantRole.MONSTER_LOBBY, holder.role(), "A coin round recalls it to the altar");
        apply(engine, engine.proposeRevival(UUID.randomUUID(), round, monster, holder.lifeSequence(),
                holder.monsterDeploymentSequence()));
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        assertEquals(1, TotemLedger.total(engine.view()), "The totem became the one human of the round");
    }

    @Test void anEarlierDropCountsAsMuchAsTheOneOfTheLastDeath() {
        var engine = fixture(GameMode.HARDCORE, Map.of(UUID.randomUUID(), byHuman(0)), human(victim), monster(0));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        apply(engine, batch(engine, death(engine, victim, null, null)));
        assertEquals(RoundPhase.RESCUE, engine.view().phase());
    }

    @Test void aDropNobodyIsOutToFetchStillFailsTheRound() {
        var inCamp = fixture(GameMode.HARDCORE, human(victim), monster(0));
        apply(inCamp, batch(inCamp, death(inCamp, victim, null, UUID.randomUUID())));
        assertEquals(RoundResult.Kind.FAILED, inCamp.view().result().kind(), "A camp monster cannot set out without a human");
        assertTrue(inCamp.view().looseTotems().isEmpty());

        var offline = fixture(GameMode.HARDCORE, human(victim), monster(0));
        apply(offline, offline.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        apply(offline, offline.proposeOnline(UUID.randomUUID(), monster, "Monster", false));
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(offline, monster).role(), "A disconnect ends the sortie");
        apply(offline, batch(offline, death(offline, victim, null, UUID.randomUUID())));
        assertEquals(RoundResult.Kind.FAILED, offline.view().result().kind(), "An absent hunter fetches nothing");

        var nothingDropped = fixture(GameMode.HARDCORE, human(victim), monster(0));
        apply(nothingDropped, nothingDropped.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        apply(nothingDropped, batch(nothingDropped, death(nothingDropped, victim, null, null)));
        assertEquals(RoundResult.Kind.FAILED, nothingDropped.view().result().kind());
    }

    @Test void theRescueEndsWithTheLastHunterThatCouldFetchIt() {
        var engine = lastHumanFallsNearAHunter(UUID.randomUUID());
        apply(engine, batch(engine, death(engine, monster, null, null)));
        assertEquals(RoundPhase.SETTLING, engine.view().phase());
        assertEquals(RoundResult.Kind.FAILED, engine.view().result().kind());
    }

    @Test void aRescueOverADropRunsOutLikeAnyOther() {
        var engine = lastHumanFallsNearAHunter(UUID.randomUUID());
        clock.now += RoundEngine.rescueMillis(engine.view().rules()) * 1_000_000;
        apply(engine, engine.proposeTick(UUID.randomUUID(), null, java.util.Set.of()));
        assertEquals(RoundResult.Kind.FAILED, engine.view().result().kind());
        assertEquals("RESCUE_EXPIRED", engine.view().result().reason());
    }

    @Test void anAlreadyRegisteredTokenIsKeptAndNeverFailsTheBatch() {
        var token = UUID.randomUUID();
        var engine = dropped(token);
        var original = engine.view().looseTotems().get(token);
        clock.seconds(3);
        apply(engine, batch(engine, death(engine, bystander, humanHit(killer), token)));
        assertEquals(Map.of(token, original), engine.view().looseTotems());
    }

    // ---- Bound (守恒 1.3) ----

    @Test void withoutCoinsARegisteredDropNeverExpiresWithinTheRound() {
        var token = UUID.randomUUID();
        var values = new java.util.TreeMap<>(RulesConfig.defaults().combatValues());
        values.keySet().removeIf(key -> key.startsWith("coin."));
        var base = RulesConfig.defaults();
        var noCoins = new RulesConfig(base.schemaVersion(), GameMode.HARDCORE, base.minecraftVersion(), base.difficulty(),
                base.generationRule(), values, base.startCountdownMillis(), base.successCelebrationMillis(), base.failureDisplayMillis());
        assertFalse(MonsterCoins.enabled(noCoins));
        var players = new LinkedHashMap<UUID, Participant>();
        for (var p : List.of(human(killer), human(victim), human(bystander))) players.put(p.id(), p);
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 123, 0, noCoins, RoundPhase.RUNNING,
                PauseReason.SERVER_STOPPED, 100, 0, players, true, false, null, Map.of(token, byHuman(100))), clock);
        for (var p : players.values()) apply(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        clock.seconds(3 * 3_600);
        var tick = TestTicks.tick(engine);
        assertEquals("TICK", tick.eventType());
        apply(engine, tick);
        assertTrue(engine.view().looseTotem(token).isPresent(), "Still lying there hours later");
        assertEquals(0, engine.view().witchTotemStock());
        apply(engine, pickup(engine, token, bystander));
        assertEquals(1, player(engine, bystander).revivalCharges());
    }

    @Test void theBoundEvictsTheEarliestDropsLowestTokenFirstAndNeverFails() {
        var totems = new LinkedHashMap<UUID, LooseTotem>();
        for (int i = 0; i < LooseTotem.MAX_REGISTERED; i++) {
            totems.put(new UUID(1, i), byHuman(i < 2 ? 50 : 60));
        }
        var engine = fixture(GameMode.HARDCORE, totems, human(killer), human(victim), human(bystander));
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        apply(engine, batch(engine, death(engine, victim, humanHit(killer), first)));
        var registry = engine.view().looseTotems();
        assertEquals(LooseTotem.MAX_REGISTERED, registry.size());
        assertTrue(registry.containsKey(first));
        assertFalse(registry.containsKey(new UUID(1, 0)), "The earliest drop with the lowest token goes first");
        assertTrue(registry.containsKey(new UUID(1, 1)));
        apply(engine, batch(engine, death(engine, bystander, humanHit(killer), second)));
        assertEquals(LooseTotem.MAX_REGISTERED, engine.view().looseTotems().size());
        assertFalse(engine.view().looseTotems().containsKey(new UUID(1, 1)));
        assertTrue(engine.view().looseTotems().containsKey(second));
        assertEquals(LooseTotem.MAX_REGISTERED, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.view())).looseTotems().size());
    }

    @Test void settlingAbortingAndANewRoundClearTheRegistryWhileRestartsAndRecoveryKeepIt() {
        var token = UUID.randomUUID();
        var finished = dropped(token);
        apply(finished, finished.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.FAILED, null, "test")));
        assertTrue(finished.view().looseTotems().isEmpty());

        var aborted = dropped(token);
        apply(aborted, aborted.proposeAbort(UUID.randomUUID(), "test"));
        assertTrue(aborted.view().looseTotems().isEmpty());

        assertTrue(RoundEngine.create(UUID.randomUUID(), 2, 1, RulesConfig.defaults(), clock).view().looseTotems().isEmpty());

        var restarted = dropped(token);
        apply(restarted, restarted.proposeCheckpoint(UUID.randomUUID(), true));
        var stored = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(restarted.committed()));
        assertTrue(RoundEngine.restore(stored, clock).view().looseTotems().containsKey(token), "Clean restart");
        assertTrue(RoundEngine.restoreVerifiedCheckpoint(stored, clock).view().looseTotems().containsKey(token), "Full checkpoint");
        assertTrue(RoundEngine.restoreForRecovery(stored, clock).view().looseTotems().containsKey(token));

        var rejected = dropped(token);
        assertTrue(rejected.reject(rejected.proposeCheckpoint(UUID.randomUUID(), false), "injected"));
        assertTrue(rejected.view().looseTotems().containsKey(token), "Recovery keeps the durable registry");
    }

    // ---- Moved by the void (issue #110 §4) ----

    @Test void aVoidReturnMovesTheRegistrationAndNothingElse() {
        var token = UUID.randomUUID();
        var engine = dropped(token);
        var before = engine.view();
        long total = TotemLedger.total(before);
        var arrival = new TotemPlace("minecraft:the_end", 0, 49, 0);
        var moved = engine.proposeLooseTotemMoved(UUID.randomUUID(), round, token, arrival);
        assertEquals(RoundEngine.TOTEM_MOVED, moved.eventType());
        apply(engine, moved);
        var after = engine.view();
        assertEquals(before.looseTotem(token).orElseThrow().movedTo(arrival), after.looseTotem(token).orElseThrow());
        assertEquals(arrival, after.looseTotem(token).orElseThrow().place());
        assertEquals(before.looseTotem(token).orElseThrow().droppedAtChallengeNanos(),
                after.looseTotem(token).orElseThrow().droppedAtChallengeNanos(), "Its age is unchanged");
        assertEquals(before.participants(), after.participants());
        assertEquals(total, TotemLedger.total(after), "Moving a totem keeps the ledger");
        var stored = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed()));
        assertEquals(arrival, stored.looseTotem(token).orElseThrow().place(), "The new place survives a restart");
        apply(engine, pickup(engine, token, bystander));
        assertEquals(1, player(engine, bystander).revivalCharges(), "A moved totem is taken as any other");
    }

    @Test void aMoveOfAnUnregisteredTokenAnotherRoundOrASettledRoundIsRefused() {
        var token = UUID.randomUUID();
        var place = new TotemPlace("minecraft:overworld", 0, 70, 0);
        var engine = dropped(token);
        assertThrows(IllegalStateException.class,
                () -> engine.proposeLooseTotemMoved(UUID.randomUUID(), round, UUID.randomUUID(), place), "Never registered");
        assertThrows(IllegalStateException.class,
                () -> engine.proposeLooseTotemMoved(UUID.randomUUID(), UUID.randomUUID(), token, place), "Another round");
        apply(engine, pickup(engine, token, bystander));
        assertThrows(IllegalStateException.class,
                () -> engine.proposeLooseTotemMoved(UUID.randomUUID(), round, token, place), "Taken already");
        var settled = dropped(token);
        apply(settled, settled.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.FAILED, null, "test")));
        assertThrows(IllegalStateException.class,
                () -> settled.proposeLooseTotemMoved(UUID.randomUUID(), round, token, place), "The round is over");
    }

    @Test void aMoveStillAppliesOnceTheRescueDeadlinePassed() {
        // The platform queues the move against the committed round; the deadline may pass before the event's time,
        // and the queue fails the whole round on a refusal, so the move never checks the deadline.
        var token = UUID.randomUUID();
        var engine = dropped(token);
        apply(engine, engine.proposeOnline(UUID.randomUUID(), killer, "Human", false));
        apply(engine, engine.proposeOnline(UUID.randomUUID(), bystander, "Human", false));
        assertEquals(RoundPhase.RESCUE, engine.view().phase());
        clock.seconds(RoundEngine.reconnectMillis(engine.view().rules()) / 1000);
        assertEquals(0, engine.view().remainingPhaseNanos());
        var arrival = new TotemPlace("minecraft:the_end", 0, 49, 0);
        var moved = assertDoesNotThrow(() -> engine.proposeLooseTotemMoved(UUID.randomUUID(), round, token, arrival));
        apply(engine, moved);
        assertEquals(arrival, engine.view().looseTotem(token).orElseThrow().place());
    }

    // ---- Pickup (守恒 1.4) ----

    @Test void anOnlineHumanOfThisLifeTakesTheTotemOnce() {
        var token = UUID.randomUUID();
        var engine = dropped(token);
        var pickup = engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, bystander, 1, 0);
        assertEquals("TOTEM_PICKUP", pickup.eventType());
        apply(engine, pickup);
        assertEquals(1, player(engine, bystander).revivalCharges());
        assertTrue(engine.view().looseTotems().isEmpty());
        assertThrows(IllegalStateException.class,
                () -> engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, killer, 1, 0), "Claimed already");
        assertEquals(0, player(engine, killer).revivalCharges());
        assertFalse(engine.pending());
    }

    @Test void pickupRejectsStaleLivesRoundsMonstersOfflineHumansUnknownTokensAndPendingWrites() {
        var token = UUID.randomUUID();
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim), human(bystander), monster(0));
        apply(engine, batch(engine, death(engine, victim, humanHit(killer), token)));
        assertThrows(IllegalStateException.class, () -> engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, killer, 2, 0));
        assertThrows(IllegalStateException.class,
                () -> engine.proposeLooseTotemPickup(UUID.randomUUID(), UUID.randomUUID(), token, killer, 1, 0));
        assertThrows(IllegalStateException.class, () -> engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, monster, 1, 3),
                "A camp monster is not out hunting");
        assertThrows(IllegalStateException.class, () -> engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, victim, 1, 0),
                "The dead victim is a camp monster now");
        assertThrows(IllegalStateException.class,
                () -> engine.proposeLooseTotemPickup(UUID.randomUUID(), round, UUID.randomUUID(), killer, 1, 0));
        assertThrows(IllegalStateException.class,
                () -> engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, UUID.randomUUID(), 1, 0));
        apply(engine, engine.proposeOnline(UUID.randomUUID(), bystander, "Human", false));
        assertThrows(IllegalStateException.class, () -> engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, bystander, 1, 0));
        var first = engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, killer, 1, 0);
        assertThrows(IllegalStateException.class, () -> engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, killer, 1, 0),
                "A second claim while the first is being written");
        apply(engine, first);
        assertEquals(1, player(engine, killer).revivalCharges());
        assertEquals(0, player(engine, bystander).revivalCharges());
        assertTrue(engine.view().looseTotems().isEmpty());
    }

    @Test void pickupAtTheChargeLimitStillTakesTheTotem() {
        var token = UUID.randomUUID();
        var engine = fixture(GameMode.HARDCORE, human(killer).addRevivalCharges(Integer.MAX_VALUE), human(victim), human(bystander));
        apply(engine, batch(engine, death(engine, victim, humanHit(bystander), token)));
        apply(engine, engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, killer, 1, 0));
        assertEquals(Integer.MAX_VALUE, player(engine, killer).revivalCharges());
        assertTrue(engine.view().looseTotems().isEmpty());
    }

    @Test void pickupIsClosedInNormalRoundsAndAfterTheRoundSettled() {
        var token = UUID.randomUUID();
        var normal = fixture(GameMode.NORMAL, Map.of(token, byHuman(100)), human(killer), human(victim));
        assertThrows(IllegalStateException.class, () -> normal.proposeLooseTotemPickup(UUID.randomUUID(), round, token, killer, 1, 0));
        var settled = dropped(token);
        apply(settled, settled.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.FAILED, null, "test")));
        assertThrows(IllegalStateException.class, () -> settled.proposeLooseTotemPickup(UUID.randomUUID(), round, token, killer, 1, 0));
    }

    @Test void aHuntingMonsterTakesTheTotemAndIsPaidAndRecalledLikeAKill() {
        var token = UUID.randomUUID();
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim), human(bystander), monster(0));
        apply(engine, batch(engine, death(engine, victim, humanHit(killer), token)));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        assertThrows(IllegalStateException.class,
                () -> engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, monster, 1, 3), "A stale sortie");
        apply(engine, pickup(engine, token, monster));
        assertEquals(1, player(engine, monster).revivalCharges());
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(engine, monster).role(), "revivalFirst recalls the hunter");
        assertTrue(engine.view().looseTotems().isEmpty());
    }

    @Test void anOfflineHuntingMonsterCannotTakeIt() {
        var token = UUID.randomUUID();
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim), human(bystander), monster(0));
        apply(engine, batch(engine, death(engine, victim, humanHit(killer), token)));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        var sortie = player(engine, monster).monsterDeploymentSequence();
        apply(engine, engine.proposeOnline(UUID.randomUUID(), monster, "Monster", false));
        assertThrows(IllegalStateException.class,
                () -> engine.proposeLooseTotemPickup(UUID.randomUUID(), round, token, monster, 1, sortie));
    }

    // ---- In-place save (掉落 1.5, 守恒 1.1 and 1.4) ----

    @Test void aSaveSpendsOneChargeAndKeepsTheLife() {
        var engine = fixture(GameMode.HARDCORE, human(killer).addRevivalCharges(2), human(victim));
        var save = engine.proposeTotemSave(UUID.randomUUID(), round, killer, 1, Optional.empty(), Optional.empty());
        assertEquals("TOTEM_SAVE", save.eventType());
        apply(engine, save);
        var saved = player(engine, killer);
        assertEquals(1, saved.revivalCharges());
        assertEquals(ParticipantRole.HUMAN_ACTIVE, saved.role());
        assertEquals(1, saved.lifeSequence(), "Not a death");
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        assertTrue(engine.view().looseTotems().isEmpty(), "A save drops nothing");
    }

    @Test void aMonsterForcingOutATotemIsPaidAndRecalledLikeAKill() {
        var engine = fixture(GameMode.HARDCORE, human(killer).addRevivalCharges(1), human(victim), monster(0));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        assertEquals(Optional.of(monster), TotemDrop.monsterKiller(engine.view(), killer, Optional.of(monsterHit())));
        apply(engine, engine.proposeTotemSave(UUID.randomUUID(), round, killer, 1, Optional.of(monsterHit()), spot(UUID.randomUUID())));
        assertEquals(0, player(engine, killer).revivalCharges());
        assertEquals(ParticipantRole.HUMAN_ACTIVE, player(engine, killer).role());
        assertEquals(1, player(engine, monster).revivalCharges());
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(engine, monster).role(), "revivalFirst recalls the hunter");
        assertTrue(engine.view().looseTotems().isEmpty(), "A monster's forced-out totem is paid, never dropped");
    }

    @Test void aSaveForcedOutByAnUnqualifiedMonsterAttackPaysNoOne() {
        var engine = fixture(GameMode.HARDCORE, human(killer).addRevivalCharges(1), human(victim), monster(0));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        // A later sortie than the monster ever had, and a non-monster attack kind.
        for (var credit : List.of(origin(monster, ParticipantRole.MONSTER_DEPLOYED, 1, 9, AttackKind.MELEE),
                origin(monster, ParticipantRole.MONSTER_DEPLOYED, 1, 4, AttackKind.BED))) {
            assertEquals(Optional.empty(), TotemDrop.monsterKiller(engine.view(), killer, Optional.of(credit)));
        }
        apply(engine, engine.proposeTotemSave(UUID.randomUUID(), round, killer, 1,
                Optional.of(origin(monster, ParticipantRole.MONSTER_DEPLOYED, 1, 4, AttackKind.BED)), Optional.empty()));
        assertEquals(0, player(engine, monster).revivalCharges());
        assertEquals(ParticipantRole.MONSTER_DEPLOYED, player(engine, monster).role());
    }

    @Test void aHumanForcingOutATotemDropsOneAtTheSavedHumanForAnyoneToTake() {
        var token = UUID.randomUUID();
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim).addRevivalCharges(2), human(bystander));
        clock.seconds(7);
        long at = engine.view().challengeNanos();
        apply(engine, engine.proposeTotemSave(UUID.randomUUID(), round, victim, 1, Optional.of(humanHit(killer)), spot(token)));
        assertEquals(1, player(engine, victim).revivalCharges());
        assertEquals(ParticipantRole.HUMAN_ACTIVE, player(engine, victim).role());
        assertEquals(0, player(engine, killer).revivalCharges(), "The attacker earns nothing by itself");
        assertEquals(Map.of(token, byHuman(at)), engine.view().looseTotems());
        // The saved human is still the same life: it never takes its own totem back, however close it lies.
        assertTrue(engine.view().looseTotems().get(token).ownedBy(player(engine, victim)));
        assertThrows(IllegalStateException.class, () -> pickup(engine, token, victim));
        assertFalse(engine.pending());
        apply(engine, pickup(engine, token, bystander));
        assertEquals(1, player(engine, bystander).revivalCharges());
        assertEquals(1, player(engine, victim).revivalCharges());
        assertTrue(engine.view().looseTotems().isEmpty());
    }

    @Test void onceTheSavedLifeEndsItsOwnerMayTakeTheTotem() {
        var token = UUID.randomUUID();
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim).addRevivalCharges(1), human(bystander));
        apply(engine, engine.proposeTotemSave(UUID.randomUUID(), round, victim, 1, Optional.empty(), spot(token)));
        assertEquals(LooseTotem.Source.UNCLAIMED, engine.view().looseTotems().get(token).source(), "The environment forced it out");
        apply(engine, batch(engine, death(engine, victim, null, UUID.randomUUID())));
        clock.seconds(RoundEngine.deployCooldownNanos(engine.view().rules()) / 1_000_000_000L + 1);
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, victim, 1, 0));
        assertFalse(engine.view().looseTotems().get(token).ownedBy(player(engine, victim)), "A monster now, not that human life");
        apply(engine, pickup(engine, token, victim));
        assertEquals(1, player(engine, victim).revivalCharges());
    }

    @Test void aForcedOutTotemDropsUnderTheSameRulesAsADeath() {
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim).addRevivalCharges(12));
        // Every direct human attack kind qualifies, whoever the attacker is now.
        for (var kind : List.of(AttackKind.MELEE, AttackKind.ARROW, AttackKind.BED, AttackKind.RESPAWN_ANCHOR,
                AttackKind.TNT, AttackKind.END_CRYSTAL)) {
            var token = UUID.randomUUID();
            apply(engine, engine.proposeTotemSave(UUID.randomUUID(), round, victim, 1,
                    Optional.of(origin(killer, ParticipantRole.HUMAN_ACTIVE, 1, 0, kind)), spot(token)));
            assertTrue(engine.view().looseTotems().containsKey(token), kind.name());
        }
        int registered = engine.view().looseTotems().size();
        // No credit, an indirect kind, a self hit, a monster's kind from a human, another round, a stranger: the save
        // happens and the totem drops unclaimed.
        for (var credit : List.of(Optional.<CombatOrigin>empty(),
                Optional.of(origin(killer, ParticipantRole.HUMAN_ACTIVE, 1, 0, AttackKind.SUMMON)),
                Optional.of(humanHit(victim)),
                Optional.of(origin(killer, ParticipantRole.MONSTER_DEPLOYED, 1, 1, AttackKind.MELEE)),
                Optional.of(new CombatOrigin(UUID.randomUUID(), UUID.randomUUID(),
                        new CombatActor(killer, ParticipantRole.HUMAN_ACTIVE, 1, 0), AttackKind.MELEE, Optional.empty(), List.of())),
                Optional.of(humanHit(UUID.randomUUID())))) {
            var save = engine.proposeTotemSave(UUID.randomUUID(), round, victim, 1, credit, spot(UUID.randomUUID()));
            assertEquals("TOTEM_SAVE", save.eventType(), credit.toString());
            apply(engine, save);
            registered++;
            assertEquals(registered, engine.view().looseTotems().size(), credit.toString());
            assertEquals(registered - 6, engine.view().looseTotems().values().stream()
                    .filter(t -> t.source() == LooseTotem.Source.UNCLAIMED).count(), credit.toString());
        }
        assertEquals(0, player(engine, victim).revivalCharges());
        // The adapter dropped nothing at the save: nothing to register either.
        var none = fixture(GameMode.HARDCORE, human(killer), human(victim).addRevivalCharges(1));
        apply(none, none.proposeTotemSave(UUID.randomUUID(), round, victim, 1, Optional.of(humanHit(killer)), Optional.empty()));
        assertTrue(none.view().looseTotems().isEmpty());
    }

    @Test void aVoidSaveRegistersNoDrop() {
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim));
        var save = engine.proposeTotemSave(UUID.randomUUID(), round, victim, 1, Optional.of(humanHit(killer)), spot(UUID.randomUUID()));
        assertEquals("TOTEM_SAVE_VOID", save.eventType(), "No charge to spend");
        apply(engine, save);
        assertTrue(engine.view().looseTotems().isEmpty());
    }

    @Test void staleOrUnqualifiedSavesCommitAVoidThatChangesNoParticipantAndNeverThrow() {
        // No charge, a changed life, another round, a missing player, a monster, a normal round.
        var engine = fixture(GameMode.HARDCORE, human(killer), human(victim).addRevivalCharges(1), monster(0));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 3));
        var credit = Optional.of(monsterHit());
        assertVoid(engine, round, killer, 1, credit);
        assertVoid(engine, round, victim, 2, credit);
        assertVoid(engine, UUID.randomUUID(), victim, 1, credit);
        assertVoid(engine, round, UUID.randomUUID(), 1, credit);
        assertVoid(engine, round, monster, 1, credit);
        var normal = fixture(GameMode.NORMAL, human(killer).addRevivalCharges(1), human(victim));
        assertVoid(normal, round, killer, 1, Optional.empty());
        // The saved human died after the save was captured.
        apply(engine, batch(engine, death(engine, victim, monsterHit(), null)));
        assertVoid(engine, round, victim, 1, credit);
        assertEquals(1, player(engine, monster).revivalCharges(), "Only the actual death paid the monster");
    }

    @Test void savesOutsideAnOpenRaceCommitAVoid() {
        var settled = fixture(GameMode.HARDCORE, human(killer).addRevivalCharges(1), human(victim));
        apply(settled, settled.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.FAILED, null, "test")));
        assertVoid(settled, round, killer, 1, Optional.empty());
        clock.seconds(3_600);
        apply(settled, TestTicks.tick(settled));
        assertEquals(RoundPhase.ROTATING, settled.view().phase());
        assertVoid(settled, round, killer, 1, Optional.empty());

        var recovery = fixture(GameMode.HARDCORE, human(killer).addRevivalCharges(1), human(victim));
        assertTrue(recovery.reject(recovery.proposeCheckpoint(UUID.randomUUID(), false), "injected"));
        assertEquals(RoundPhase.RECOVERY_REQUIRED, recovery.view().phase());
        assertVoid(recovery, round, killer, 1, Optional.empty());

        var waiting = RoundEngine.create(round, 1, 1, RulesConfig.defaults().withMode(GameMode.HARDCORE), clock);
        assertVoid(waiting, round, killer, 1, Optional.empty());

    }

    @Test void anExpiredRescueVoidsTheSave() {
        var engine = fixture(GameMode.HARDCORE, human(victim), human(killer), monster(1));
        // Both humans go offline: the round waits for a reconnect on a deadline.
        apply(engine, engine.proposeOnline(UUID.randomUUID(), victim, "Human", false));
        apply(engine, engine.proposeOnline(UUID.randomUUID(), killer, "Human", false));
        assertEquals(RoundPhase.RESCUE, engine.view().phase());
        clock.seconds(RoundEngine.reconnectMillis(engine.view().rules()) / 1000);
        assertEquals(0, engine.view().remainingPhaseNanos());
        assertVoid(engine, round, victim, 1, Optional.empty());
    }

    private void assertVoid(RoundEngine engine, UUID roundId, UUID playerId, int life, Optional<CombatOrigin> credit) {
        var before = engine.view();
        var transition = assertDoesNotThrow(() -> engine.proposeTotemSave(UUID.randomUUID(), roundId, playerId, life, credit, spot(UUID.randomUUID())));
        assertEquals("TOTEM_SAVE_VOID", transition.eventType());
        assertEquals(before.participants(), transition.after().participants());
        apply(engine, transition);
    }
}
