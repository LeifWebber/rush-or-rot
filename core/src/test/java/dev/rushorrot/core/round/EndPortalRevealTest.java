package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 末地传送门公布 (docs/plan/末地传送门公布.md): the portals' countdowns, their reveal and when revealed ones show. */
class EndPortalRevealTest {
    private static final long SECOND = 1_000_000_000L;
    private static final long DELAY = 60 * SECOND;
    private static final EndPortalPlace P = new EndPortalPlace(1_204, 27, -660);
    private static final EndPortalPlace Q = new EndPortalPlace(-2_000, 31, 1_500);
    private final UUID round = UUID.randomUUID();
    private final UUID a = new UUID(0, 1);
    private final UUID b = new UUID(0, 2);
    private final UUID c = new UUID(0, 3);
    private long now;

    @Test void theFirstEntryAnnouncesAndAnotherThroughTheSamePortalIsToldWhatRemains() {
        var engine = engine(RulesConfig.defaults());
        var first = enter(engine, a, P);
        assertEquals(EndPortalReveal.Kind.ANNOUNCED, first.kind());
        assertEquals(DELAY, first.remainingNanos());
        var portal = portals(engine).portals().get(P);
        assertFalse(portal.revealed());
        assertEquals(Set.of(a), portal.entrants());
        assertTrue(portals(engine).occupiedSince().isPresent(), "Entering occupies the End");

        seconds(20);
        tick(engine, Set.of(a));
        var second = enter(engine, b, P);
        assertEquals(EndPortalReveal.Kind.PENDING, second.kind());
        assertEquals(40 * SECOND, second.remainingNanos());
        assertEquals(Set.of(a, b), portals(engine).portals().get(P).entrants());
        assertEquals(portal.sinceNanos(), portals(engine).portals().get(P).sinceNanos(), "A later entrant does not restart it");
    }

    @Test void differentPortalsCountDownIndependently() {
        var engine = engine(RulesConfig.defaults());
        enter(engine, a, P);
        seconds(10);
        assertEquals(EndPortalReveal.Kind.ANNOUNCED, enter(engine, b, Q).kind(), "Another portal is announced on its own");
        seconds(50);
        var revealedP = tick(engine, Set.of(a, b));
        assertEquals(List.of(P), EndPortalReveal.newlyRevealed(revealedP.before(), revealedP.after()));
        assertFalse(portals(engine).portals().get(Q).revealed());
        seconds(10);
        var revealedQ = tick(engine, Set.of(a, b));
        assertEquals(List.of(Q), EndPortalReveal.newlyRevealed(revealedQ.before(), revealedQ.after()));
        assertEquals(List.of(Q, P), EndPortalReveal.visible(engine.view()), "Every revealed portal shows, by place");
    }

    @Test void theCountdownIsCancelledOnceEveryEntrantLeftAndARepeatStartsAfresh() {
        var engine = engine(RulesConfig.defaults());
        enter(engine, a, P);
        seconds(10);
        enter(engine, b, P);
        seconds(10);
        tick(engine, Set.of(b));
        assertEquals(Set.of(b), portals(engine).portals().get(P).entrants(), "Only those still in the End count");
        seconds(10);
        tick(engine, Set.of());
        assertEquals(EndPortals.EMPTY, portals(engine), "Unknown again, and the End empty");
        seconds(50);
        var again = enter(engine, a, P);
        assertEquals(EndPortalReveal.Kind.ANNOUNCED, again.kind());
        assertEquals(DELAY, again.remainingNanos(), "The full delay again");
        seconds(59);
        tick(engine, Set.of(a));
        assertFalse(portals(engine).portals().get(P).revealed());
        seconds(1);
        tick(engine, Set.of(a));
        assertTrue(portals(engine).portals().get(P).revealed());
    }

    @Test void anEntrantsDeathOrDisconnectCancelsTheCountdown() {
        var engine = engine(RulesConfig.defaults());
        enter(engine, a, P);
        seconds(5);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(new RoundDeath(a, 1, 0, Optional.empty())), null));
        tick(engine, Set.of(a));
        assertFalse(portals(engine).portals().containsKey(P), "A dead entrant no longer holds it, even reported in the End");

        enter(engine, b, Q);
        seconds(5);
        accept(engine, engine.proposeOnline(UUID.randomUUID(), b, "p2", false));
        tick(engine, Set.of(b));
        assertEquals(EndPortals.EMPTY, portals(engine), "An offline entrant neither holds it nor occupies the End");
    }

    @Test void anEntryRightAfterTheLoneEntrantDiedStartsAfresh() {
        var engine = engine(RulesConfig.defaults());
        enter(engine, a, P);
        seconds(30);
        tick(engine, Set.of(a));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(new RoundDeath(a, 1, 0, Optional.empty())), null));
        // No report since: the dead entrant still stands in the state, but no longer counts.
        var entry = enter(engine, b, P);
        assertEquals(EndPortalReveal.Kind.ANNOUNCED, entry.kind(), "Not the dead entrant's countdown inherited");
        assertEquals(DELAY, entry.remainingNanos());
        assertEquals(Set.of(b), portals(engine).portals().get(P).entrants());
        assertEquals(OptionalLong.of(engine.committed().challengeNanos()), portals(engine).occupiedSince(), "The End was empty");
        assertEquals(Set.of(b), portals(engine).occupants());
    }

    @Test void anEntryRightAfterTheEndEmptiedAnnouncesARevealedPortalAgain() {
        var engine = revealed(RulesConfig.defaults());
        seconds(5);
        accept(engine, engine.proposeOnline(UUID.randomUUID(), a, "p1", false));
        var entry = enter(engine, b, P);
        assertEquals(EndPortalReveal.Kind.ANNOUNCED, entry.kind(), "The lone occupant left before the report: the End was empty");
        assertEquals(DELAY, entry.remainingNanos());
        assertEquals(List.of(), EndPortalReveal.visible(engine.view()), "Not shown again at once");
        assertEquals(OptionalLong.of(DELAY), EndPortalReveal.remainingNanos(engine.view(), P));
        seconds(DELAY / SECOND);
        tick(engine, Set.of(b));
        assertEquals(List.of(P), EndPortalReveal.visible(engine.view()));
        assertEquals(OptionalLong.empty(), EndPortalReveal.remainingNanos(engine.view(), P), "Showing: nothing remains");
    }

    @Test void remainingNanosFollowsTheCountdown() {
        var engine = engine(RulesConfig.defaults());
        assertEquals(OptionalLong.empty(), EndPortalReveal.remainingNanos(engine.view(), P), "Unknown");
        enter(engine, a, P);
        seconds(25);
        assertEquals(OptionalLong.of(35 * SECOND), EndPortalReveal.remainingNanos(engine.view(), P), "The live view's time");
        seconds(35);
        tick(engine, Set.of(a));
        tick(engine, Set.of());
        assertEquals(OptionalLong.empty(), EndPortalReveal.remainingNanos(engine.view(), P), "Revealed, the End empty: no wait under way");
    }

    @Test void aRestartKeepsTheCountdownUntilTheEntrantIsBack() {
        var engine = engine(RulesConfig.defaults());
        enter(engine, a, P);
        seconds(20);
        tick(engine, Set.of(a));
        var stop = engine.proposeCheckpoint(UUID.randomUUID(), true);
        accept(engine, stop);
        var restored = RoundEngine.restore(RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed())), () -> now);
        assertEquals(Set.of(a), restored.committed().commons().endPortals().unconfirmed(), "The entrant is awaited back");
        // The first report comes before anybody could reconnect: it cancels nothing and keeps the End occupied.
        seconds(5);
        tick(restored, Set.of());
        var state = portals(restored);
        assertEquals(Set.of(a), state.portals().get(P).entrants());
        assertTrue(state.occupiedSince().isPresent());
        accept(restored, restored.proposeOnline(UUID.randomUUID(), b, "p2", true));
        assertEquals(EndPortalReveal.Kind.PENDING, EndPortalReveal.enter(restored.view(), b, P).kind(),
                "Another human back first still finds it counting");
        // Back online and in the End: an ordinary entrant again, and the countdown runs on to its reveal.
        accept(restored, restored.proposeOnline(UUID.randomUUID(), a, "p1", true));
        tick(restored, Set.of(a));
        assertEquals(Set.of(), portals(restored).unconfirmed());
        seconds(40);
        tick(restored, Set.of(a));
        assertTrue(portals(restored).portals().get(P).revealed(), "Twenty seconds before, forty after: revealed");
    }

    @Test void anEntrantBackElsewhereAfterARestartCancelsAsUsual() {
        var engine = engine(RulesConfig.defaults());
        enter(engine, a, P);
        seconds(20);
        accept(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
        var restored = RoundEngine.restore(engine.committed(), () -> now);
        tick(restored, Set.of());
        assertTrue(portals(restored).portals().containsKey(P));
        accept(restored, restored.proposeOnline(UUID.randomUUID(), a, "p1", true));
        tick(restored, Set.of());
        assertEquals(EndPortals.EMPTY, portals(restored), "Back, but not in the End: cancelled and empty");
    }

    @Test void aPortalIsRevealedWhenItsDelayRunsOutAndShowsAtOnce() {
        var engine = engine(RulesConfig.defaults());
        enter(engine, a, P);
        seconds(59);
        var early = tick(engine, Set.of(a));
        assertEquals(List.of(), EndPortalReveal.newlyRevealed(early.before(), early.after()));
        assertEquals(List.of(), EndPortalReveal.visible(engine.view()));
        seconds(1);
        var due = tick(engine, Set.of(a));
        assertEquals(List.of(P), EndPortalReveal.newlyRevealed(due.before(), due.after()));
        var portal = portals(engine).portals().get(P);
        assertTrue(portal.revealed());
        assertEquals(Set.of(), portal.entrants());
        // The End has been occupied since no later than the countdown started, so the reveal shows in the same instant.
        assertTrue(portals(engine).occupiedSince().getAsLong() <= portal.sinceNanos());
        assertEquals(List.of(P), EndPortalReveal.visible(due.after()));
        assertEquals(List.of(P), EndPortalReveal.visible(engine.view()));
        var later = tick(engine, Set.of(a));
        assertEquals(List.of(), EndPortalReveal.newlyRevealed(later.before(), later.after()), "Revealed once only");
        assertEquals(EndPortalReveal.Kind.VISIBLE, enter(engine, b, P).kind(), "Nothing to say while it shows");
    }

    @Test void anEmptyEndHidesRevealedPortalsUntilItHasBeenOccupiedForTheDelayAgain() {
        var engine = revealed(RulesConfig.defaults());
        tick(engine, Set.of());
        assertEquals(OptionalLong.empty(), portals(engine).occupiedSince());
        assertEquals(List.of(), EndPortalReveal.visible(engine.view()));
        assertTrue(portals(engine).portals().get(P).revealed(), "Hidden, still revealed");

        seconds(5);
        var back = enter(engine, b, P);
        assertEquals(EndPortalReveal.Kind.ANNOUNCED, back.kind(), "Showing again is announced like a new countdown");
        assertEquals(DELAY, back.remainingNanos());
        seconds(30);
        tick(engine, Set.of(b));
        var pending = enter(engine, c, P);
        assertEquals(EndPortalReveal.Kind.PENDING, pending.kind());
        assertEquals(30 * SECOND, pending.remainingNanos());
        assertEquals(List.of(), EndPortalReveal.visible(engine.view()));
        seconds(29);
        tick(engine, Set.of(b, c));
        assertEquals(List.of(), EndPortalReveal.visible(engine.view()));
        seconds(1);
        var shown = tick(engine, Set.of(b, c));
        assertEquals(List.of(P), EndPortalReveal.visible(engine.view()));
        assertEquals(List.of(), EndPortalReveal.newlyRevealed(shown.before(), shown.after()), "Showing again is no new reveal");
    }

    @Test void aHumanBackInTheEndWithoutAnEntryStartsTheWaitSilently() {
        var engine = revealed(RulesConfig.defaults());
        tick(engine, Set.of());
        seconds(5);
        var reconnected = tick(engine, Set.of(a));
        assertEquals(OptionalLong.of(engine.committed().challengeNanos()), portals(engine).occupiedSince());
        assertEquals(List.of(), EndPortalReveal.newlyRevealed(reconnected.before(), reconnected.after()));
        assertEquals(List.of(), EndPortalReveal.visible(engine.view()));
        var pending = enter(engine, b, P);
        assertEquals(EndPortalReveal.Kind.PENDING, pending.kind(), "Already waiting: the entrant is only told what remains");
        seconds(60);
        assertEquals(List.of(P), EndPortalReveal.visible(engine.view()), "The live view shows it before the next tick");
    }

    @Test void anUnchangedReportChangesNothing() {
        var engine = engine(RulesConfig.defaults());
        enter(engine, a, P);
        seconds(1);
        tick(engine, Set.of(a, c));
        seconds(1);
        var quiet = tick(engine, Set.of(a, c));
        assertSame(quiet.before().commons().endPortals(), quiet.after().commons().endPortals());
    }

    @Test void anAdministratorsPauseFreezesTheCountdown() {
        var engine = engine(RulesConfig.defaults());
        enter(engine, a, P);
        seconds(30);
        accept(engine, engine.proposeAdminPause(UUID.randomUUID(), round, true));
        seconds(600);
        tick(engine, Set.of(a));
        assertFalse(portals(engine).portals().get(P).revealed());
        var pending = enter(engine, b, P);
        assertEquals(30 * SECOND, pending.remainingNanos(), "Paused time does not count");
        accept(engine, engine.proposeAdminPause(UUID.randomUUID(), round, false));
        seconds(29);
        tick(engine, Set.of(a, b));
        assertFalse(portals(engine).portals().get(P).revealed());
        seconds(1);
        tick(engine, Set.of(a, b));
        assertTrue(portals(engine).portals().get(P).revealed());
    }

    @Test void onlyAValidHumanEntersAndOnlyInALiveRound() {
        var engine = engine(RulesConfig.defaults());
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(new RoundDeath(a, 1, 0, Optional.empty())), null));
        var monster = enter(engine, a, P);
        assertEquals(EndPortalReveal.Kind.IGNORED, monster.kind());
        assertEquals(EndPortals.EMPTY, portals(engine));
        assertEquals(EndPortalReveal.Kind.IGNORED, enter(engine, UUID.randomUUID(), P).kind(), "Not a participant");
        assertThrows(IllegalStateException.class, () -> engine.proposeEndPortalEntry(UUID.randomUUID(), UUID.randomUUID(), b, P));
        accept(engine, engine.proposeAbort(UUID.randomUUID(), "test"));
        assertEquals(EndPortalReveal.Kind.IGNORED, enter(engine, b, P).kind(), "A settled round takes no entry");
    }

    @Test void theConfiguredDelayApplies() {
        var values = new TreeMap<>(RulesConfig.defaults().combatValues());
        values.put(EndPortalReveal.KEY, 10_000.0);
        var base = RulesConfig.defaults();
        var rules = new RulesConfig(base.schemaVersion(), base.mode(), base.minecraftVersion(), base.difficulty(),
                base.generationRule(), values, base.startCountdownMillis(), base.successCelebrationMillis(), base.failureDisplayMillis());
        var engine = engine(rules);
        assertEquals(10 * SECOND, enter(engine, a, P).remainingNanos());
        seconds(10);
        tick(engine, Set.of(a));
        assertTrue(portals(engine).portals().get(P).revealed());
        assertEquals(List.of(P), EndPortalReveal.visible(engine.view()));
        assertEquals(10, EndPortalReveal.delaySeconds(rules));
    }

    @Test void theRoundsEndForgetsEveryPortal() {
        var engine = revealed(RulesConfig.defaults());
        enter(engine, b, Q);
        var abort = engine.proposeAbort(UUID.randomUUID(), "test");
        accept(engine, abort);
        assertEquals(EndPortals.EMPTY, portals(engine));
        assertEquals(List.of(), EndPortalReveal.newlyRevealed(abort.before(), abort.after()));
    }

    @Test void aFullTableTakesNoFurtherPortal() {
        var engine = engine(RulesConfig.defaults());
        for (int i = 0; i < EndPortals.MAX_PORTALS; i++) enter(engine, a, new EndPortalPlace(i, 0, 0));
        var full = enter(engine, b, new EndPortalPlace(-1, 0, 0));
        assertEquals(EndPortalReveal.Kind.IGNORED, full.kind());
        assertEquals(EndPortals.MAX_PORTALS, portals(engine).portals().size());
        assertEquals(EndPortalReveal.Kind.PENDING, enter(engine, b, new EndPortalPlace(0, 0, 0)).kind(), "A known one still takes entrants");
    }

    @Test void portalsSurviveARestartAndOlderSchemasKnowNone() {
        var engine = engine(RulesConfig.defaults());
        enter(engine, a, P);
        seconds(60);
        tick(engine, Set.of(a));
        enter(engine, b, Q);
        enter(engine, c, Q);
        var saved = engine.committed();
        byte[] bytes = RoundSnapshotCodec.encode(saved);
        assertEquals(RoundSnapshotCodec.SCHEMA, java.nio.ByteBuffer.wrap(bytes).getInt(4));
        var restored = RoundSnapshotCodec.decode(bytes);
        assertEquals(saved, restored);
        assertEquals(Set.of(b, c), restored.commons().endPortals().portals().get(Q).entrants());
        // Deterministic whatever order the portals were met in.
        var reordered = new LinkedHashMap<EndPortalPlace, EndPortals.Portal>();
        reordered.put(Q, saved.commons().endPortals().portals().get(Q));
        reordered.put(P, saved.commons().endPortals().portals().get(P));
        var state = saved.commons().endPortals();
        var same = withPortals(saved, new EndPortals(reordered, state.occupiedSince(), state.occupants(), state.unconfirmed()));
        assertArrayEquals(bytes, RoundSnapshotCodec.encode(same));

        var empty = withPortals(saved, EndPortals.EMPTY);
        byte[] v30 = RoundSnapshotCodecMigrationTest.asSchemaThirty(RoundSnapshotCodecMigrationTest.asSchemaThirtyOne(RoundSnapshotCodec.encode(empty)));
        assertEquals(30, java.nio.ByteBuffer.wrap(v30).getInt(4));
        assertEquals(empty, RoundSnapshotCodec.decode(v30));
    }

    @Test void corruptPortalsAreRefused() {
        var players = new LinkedHashMap<UUID, Participant>();
        players.put(a, new Participant(a, "p1", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 1, false));
        var portals = new EndPortals(Map.of(P, EndPortals.Portal.counting(5, a)), OptionalLong.of(5));
        var snapshot = new RoundSnapshot(round, 1, 2, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 100, 0,
                players, false, false, null, new RoundCommons(Map.of(), 0, portals), false, List.of());
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        // The section before the heads' two empty counts: occupancy, no occupant, nobody awaited, a count, then one
        // portal with one entrant.
        int sectionAt = bytes.length - 8 - (1 + 8 + 4 + 4 + 4 + (4 * 3 + 1 + 8 + 4 + 16));
        int countAt = sectionAt + 1 + 8 + 4 + 4;
        assertEquals(1, java.nio.ByteBuffer.wrap(bytes).getInt(countAt));
        int entrantAt = countAt + 4 + 4 * 3 + 1 + 8 + 4;
        byte[] unknown = bytes.clone();
        java.nio.ByteBuffer.wrap(unknown).putLong(entrantAt, 99);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(unknown), "An entrant who is no participant");
        byte[] revealedWithEntrant = bytes.clone();
        revealedWithEntrant[countAt + 4 + 4 * 3] = 1;
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(revealedWithEntrant));
        for (int count : new int[] {-1, EndPortals.MAX_PORTALS + 1, 2}) {
            byte[] corrupt = bytes.clone();
            java.nio.ByteBuffer.wrap(corrupt).putInt(countAt, count);
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt), String.valueOf(count));
        }
        byte[] overcrowded = bytes.clone();
        java.nio.ByteBuffer.wrap(overcrowded).putInt(entrantAt - 4, 2);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(overcrowded), "More entrants than participants");
        byte[] negative = bytes.clone();
        java.nio.ByteBuffer.wrap(negative).putLong(sectionAt + 1, -1);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(negative));
    }

    /** An engine whose P was revealed through {@code a}, who is still in the End. */
    private RoundEngine revealed(RulesConfig rules) {
        var engine = engine(rules);
        enter(engine, a, P);
        seconds(60);
        tick(engine, Set.of(a));
        assertEquals(List.of(P), EndPortalReveal.visible(engine.view()));
        return engine;
    }

    /**
     * Commits an entry and returns what the platform recomputes from the committed transition, which must be exactly
     * what the engine applied.
     */
    private EndPortalReveal.Entry enter(RoundEngine engine, UUID player, EndPortalPlace place) {
        var transition = engine.proposeEndPortalEntry(UUID.randomUUID(), round, player, place);
        assertEquals(RoundEngine.END_PORTAL_ENTRY, transition.eventType());
        accept(engine, transition);
        var entry = EndPortalReveal.enter(transition.before(), player, place);
        assertEquals(entry.next(), transition.after().commons().endPortals());
        return entry;
    }

    private RoundTransition tick(RoundEngine engine, Set<UUID> inEnd) {
        var transition = engine.proposeTick(UUID.randomUUID(), null, Set.of(), inEnd);
        accept(engine, transition);
        return transition;
    }

    private static EndPortals portals(RoundEngine engine) { return engine.committed().commons().endPortals(); }

    private static RoundSnapshot withPortals(RoundSnapshot s, EndPortals portals) {
        return new RoundSnapshot(s.roundId(), s.sequence(), s.seed(), s.version(), s.rules(), s.phase(), s.pauseReason(),
                s.challengeNanos(), s.remainingPhaseNanos(), s.participants(), s.cleanShutdown(), s.timingUncertain(),
                s.result(), s.commons().withEndPortals(portals), s.adminPaused(), s.joinOrder());
    }

    private void seconds(long value) { now += value * SECOND; }

    private static Participant human(UUID id) {
        return new Participant(id, "p" + id.getLeastSignificantBits(), ParticipantRole.HUMAN_ACTIVE, false, false, 0, 0, 1, 0,
                MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false);
    }

    private RoundEngine engine(RulesConfig rules) {
        var players = new LinkedHashMap<UUID, Participant>();
        for (var id : List.of(a, b, c)) players.put(id, human(id));
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, rules, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), () -> now);
        for (var id : List.of(a, b, c)) accept(engine, engine.proposeOnline(UUID.randomUUID(), id, players.get(id).name(), true));
        return engine;
    }

    private static void accept(RoundEngine engine, RoundTransition transition) { assertTrue(engine.accept(transition)); }
}
