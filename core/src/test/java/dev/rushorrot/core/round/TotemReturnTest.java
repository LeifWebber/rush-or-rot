package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Loose totems nobody takes return to the witch's stock (issue #110, {@link TotemExpiry}). */
class TotemReturnTest {
    private static final long START = 100;
    private static final long EXPIRE_SECONDS = 900, EXTEND_SECONDS = 300, QUIET_SECONDS = 30;
    private final UUID round = UUID.randomUUID();
    private final UUID human = UUID.randomUUID();
    private final UUID victim = UUID.randomUUID();
    private final UUID token = UUID.randomUUID();
    private final Clock clock = new Clock();

    private static final class Clock implements MonotonicClock {
        long now;
        public long nanoTime() { return now; }
        void seconds(long value) { now += value * 1_000_000_000L; }
    }

    private static void apply(RoundEngine engine, RoundTransition event) { assertTrue(engine.accept(event)); }

    private static Participant human(UUID id) {
        return Participant.of(id, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 50;
            d.lifeSequence = 1;
        });
    }

    private Participant camp(UUID id) {
        return Participant.of(id, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.monsterDeploymentSequence = 3;
        });
    }

    private LooseTotem dropped(LooseTotem.Source source) {
        return new LooseTotem(victim, 1, source, source == LooseTotem.Source.HUMAN ? Optional.of(human) : Optional.empty(),
                START, LooseTotemTest.PLACE);
    }

    private RoundEngine engine(Map<UUID, LooseTotem> totems) {
        var players = new LinkedHashMap<UUID, Participant>();
        for (var p : new Participant[] {human(human), camp(victim)}) players.put(p.id(), p);
        var stored = new RoundSnapshot(round, 1, 123, 0, RulesConfig.defaults(), RoundPhase.RUNNING,
                PauseReason.SERVER_STOPPED, START, 0, players, true, false, null, totems);
        var engine = RoundEngine.restore(stored, clock);
        for (var p : players.values()) apply(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        assertEquals(START, engine.view().challengeNanos(), "No time has passed yet");
        return engine;
    }

    private RoundEngine engine() { return engine(Map.of(token, dropped(LooseTotem.Source.HUMAN))); }

    private RoundTransition tick(RoundEngine engine, Set<UUID> attended) {
        var transition = engine.proposeTick(UUID.randomUUID(), null, attended);
        apply(engine, transition);
        return transition;
    }

    private RoundTransition tick(RoundEngine engine) { return tick(engine, Set.of()); }

    @Test void anExpiredTotemNobodyIsNearReturnsToTheWitchAndTheLedgerHolds() {
        var engine = engine();
        long total = TotemLedger.total(engine.view());
        clock.seconds(EXPIRE_SECONDS - 1);
        assertEquals("TICK", tick(engine).eventType());
        assertTrue(engine.view().looseTotems().containsKey(token), "Not yet expired");
        clock.seconds(1);
        var returned = tick(engine);
        assertEquals(RoundEngine.TOTEM_RETURN, returned.eventType());
        assertTrue(returned.before().looseTotems().containsKey(token), "The platform reads the returned token from the registries");
        assertFalse(returned.after().looseTotems().containsKey(token));
        assertEquals(1, engine.view().traderTotemStock());
        assertEquals(total, TotemLedger.total(engine.view()));
        assertEquals("TICK", tick(engine).eventType(), "Returned once");
        assertEquals(1, engine.view().traderTotemStock());
    }

    @Test void everySourceReturnsAlike() {
        var unclaimed = UUID.randomUUID();
        var engine = engine(Map.of(token, dropped(LooseTotem.Source.HUMAN), unclaimed, dropped(LooseTotem.Source.UNCLAIMED)));
        clock.seconds(EXPIRE_SECONDS);
        tick(engine);
        assertTrue(engine.view().looseTotems().isEmpty());
        assertEquals(2, engine.view().traderTotemStock());
    }

    @Test void someoneNearAtExpiryExtendsItUntilThirtySecondsWithoutAnyone() {
        var engine = engine();
        long total = TotemLedger.total(engine.view());
        clock.seconds(EXPIRE_SECONDS);
        assertEquals("TICK", tick(engine, Set.of(token, UUID.randomUUID())).eventType(), "An unregistered token is ignored");
        long attendedAt = engine.view().challengeNanos();
        assertEquals(OptionalLong.of(attendedAt), engine.view().looseTotems().get(token).attendedAtChallengeNanos());
        clock.seconds(QUIET_SECONDS - 1);
        tick(engine);
        assertTrue(engine.view().looseTotems().containsKey(token), "Nobody near for less than the quiet time");
        assertEquals(OptionalLong.of(attendedAt), engine.view().looseTotems().get(token).attendedAtChallengeNanos());
        clock.seconds(1);
        tick(engine, Set.of(token));
        assertTrue(engine.view().looseTotems().containsKey(token), "Someone came back: the quiet time starts again");
        clock.seconds(QUIET_SECONDS - 1);
        tick(engine);
        assertTrue(engine.view().looseTotems().containsKey(token));
        clock.seconds(1);
        assertEquals(RoundEngine.TOTEM_RETURN, tick(engine).eventType());
        assertEquals(1, engine.view().traderTotemStock());
        assertEquals(total, TotemLedger.total(engine.view()));
    }

    @Test void beforeItExpiresNobodyBeingNearRecordsNothing() {
        var engine = engine();
        clock.seconds(EXPIRE_SECONDS - 1);
        tick(engine, Set.of(token));
        assertEquals(OptionalLong.empty(), engine.view().looseTotems().get(token).attendedAtChallengeNanos());
        clock.seconds(1);
        tick(engine);
        assertEquals(1, engine.view().traderTotemStock(), "Expired with nobody near: no extension");
    }

    @Test void someoneAlwaysNearOnlyDelaysItToTheExtensionsCap() {
        var engine = engine();
        clock.seconds(EXPIRE_SECONDS);
        // Someone near on every tick from the expiry (age 900 s) to age 1160 s.
        for (int step = 0; step < 14; step++) {
            tick(engine, Set.of(token));
            assertTrue(engine.view().looseTotems().containsKey(token), String.valueOf(step));
            clock.seconds(20);
        }
        clock.seconds(19);
        tick(engine, Set.of(token));
        assertTrue(engine.view().looseTotems().containsKey(token), "One second short of the cap");
        clock.seconds(1);
        assertEquals(RoundEngine.TOTEM_RETURN, tick(engine, Set.of(token)).eventType());
        assertEquals(1, engine.view().traderTotemStock());
    }

    @Test void frozenChallengeTimeDoesNotAgeTheTotem() {
        var engine = engine();
        clock.seconds(EXPIRE_SECONDS - 10);
        apply(engine, engine.proposeAdminPause(UUID.randomUUID(), round, true));
        clock.seconds(3 * 3_600);
        tick(engine);
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        assertTrue(engine.view().looseTotems().containsKey(token), "An administrator's pause stops the clock");
        apply(engine, engine.proposeAdminPause(UUID.randomUUID(), round, false));
        clock.seconds(10);
        tick(engine);
        assertEquals(1, engine.view().traderTotemStock());
    }

    @Test void aRestartKeepsTheStockAndTheRoundsEndEmptiesIt() {
        var engine = engine();
        clock.seconds(EXPIRE_SECONDS);
        tick(engine);
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
        var stored = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed()));
        assertEquals(1, RoundEngine.restore(stored, clock).view().traderTotemStock());
        assertEquals(1, RoundEngine.restoreVerifiedCheckpoint(stored, clock).view().traderTotemStock());
        assertEquals(1, RoundEngine.restoreForRecovery(stored, clock).view().traderTotemStock());

        var finished = engine();
        clock.seconds(EXPIRE_SECONDS);
        tick(finished);
        assertEquals(1, finished.view().traderTotemStock());
        apply(finished, finished.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.FAILED, null, "test")));
        assertEquals(0, finished.view().traderTotemStock());
    }

    @Test void theVerdictFollowsTheRuleTable() {
        var rules = RulesConfig.defaults();
        var totem = dropped(LooseTotem.Source.UNCLAIMED);
        long expire = START + EXPIRE_SECONDS * 1_000_000_000L;
        long cap = expire + EXTEND_SECONDS * 1_000_000_000L;
        assertEquals(TotemExpiry.Verdict.KEEP, TotemExpiry.judge(rules, totem, expire - 1, false));
        assertEquals(TotemExpiry.Verdict.KEEP, TotemExpiry.judge(rules, totem, expire - 1, true));
        assertEquals(TotemExpiry.Verdict.RETURN, TotemExpiry.judge(rules, totem, expire, false));
        assertEquals(TotemExpiry.Verdict.ATTENDED, TotemExpiry.judge(rules, totem, expire, true));
        var attended = totem.attendedAt(expire);
        assertEquals(TotemExpiry.Verdict.KEEP, TotemExpiry.judge(rules, attended, expire + TotemExpiry.QUIET_NANOS - 1, false));
        assertEquals(TotemExpiry.Verdict.RETURN, TotemExpiry.judge(rules, attended, expire + TotemExpiry.QUIET_NANOS, false));
        assertEquals(TotemExpiry.Verdict.ATTENDED, TotemExpiry.judge(rules, attended, cap - 1, true));
        assertEquals(TotemExpiry.Verdict.RETURN, TotemExpiry.judge(rules, attended, cap, true));
    }
}
