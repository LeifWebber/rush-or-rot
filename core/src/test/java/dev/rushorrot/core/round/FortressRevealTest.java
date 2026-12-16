package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 下界要塞的发现与公布 (docs/plan/命运图腾与下界要塞.md §3): each fortress's discovery, countdown and reveal, and broken spawners. */
class FortressRevealTest {
    private static final long SECOND = 1_000_000_000L;
    private static final long DELAY = 180 * SECOND;
    private static final NetherFortresses.Start F = new NetherFortresses.Start(12, -40);
    private static final NetherFortresses.Start G = new NetherFortresses.Start(-30, 7);
    private static final StructurePlace AT_F = new StructurePlace(200, 70, -632);
    private static final StructurePlace AT_G = new StructurePlace(-472, 55, 120);
    private static final StructurePlace SPAWNER = new StructurePlace(210, 76, -620);
    private final UUID round = UUID.randomUUID();
    private final UUID a = new UUID(0, 1);
    private final UUID b = new UUID(0, 2);
    private final UUID monster = new UUID(0, 3);
    private final UUID withdrawn = new UUID(0, 4);
    private long now;

    @Test void eachFortressCountsDownOnItsOwn() {
        var engine = engine(RulesConfig.defaults());
        assertEquals(FortressReveal.Kind.DISCOVERED, discover(engine, a, F, AT_F).kind());
        seconds(60);
        assertEquals(FortressReveal.Kind.DISCOVERED, discover(engine, b, G, AT_G).kind());
        seconds(120);
        var revealedF = tick(engine);
        assertEquals(List.of(new FortressReveal.Reveal(F, a, AT_F)), FortressReveal.newlyRevealed(revealedF.before(), revealedF.after()));
        assertFalse(fortresses(engine).fortresses().get(G).revealed());
        seconds(59);
        assertEquals(List.of(), revealed(tick(engine)));
        seconds(1);
        assertEquals(List.of(new FortressReveal.Reveal(G, b, AT_G)), revealed(tick(engine)));
        assertEquals(List.of(F, G), List.copyOf(fortresses(engine).fortresses().keySet()), "In discovery order");
    }

    @Test void onlyTheFirstReporterDiscoversAndLaterReportsChangeNothing() {
        var engine = engine(RulesConfig.defaults());
        discover(engine, a, F, AT_F);
        var first = fortresses(engine).fortresses().get(F);
        assertEquals(new NetherFortresses.Fortress(AT_F, a, 100, false), first);
        seconds(100);
        var later = engine.proposeFortressDiscovery(UUID.randomUUID(), round, b, 1, F, AT_G);
        assertEquals(RoundEngine.FORTRESS_DISCOVERY, later.eventType());
        accept(engine, later);
        assertEquals(FortressReveal.Kind.KNOWN, FortressReveal.discover(later.before(), b, 1, F, AT_G).kind());
        assertSame(later.before().commons().netherFortresses(), later.after().commons().netherFortresses());
        assertEquals(FortressReveal.Kind.KNOWN, discover(engine, a, F, AT_F).kind(), "Nor does the discoverer's own repeat");
        assertEquals(first, fortresses(engine).fortresses().get(F), "Same discoverer, time and anchor");
        seconds(80);
        assertEquals(List.of(new FortressReveal.Reveal(F, a, AT_F)), revealed(tick(engine)), "Counted from the first discovery");
    }

    @Test void theDiscoverersFateDoesNotCancelTheCountdown() {
        var engine = engine(RulesConfig.defaults());
        discover(engine, a, F, AT_F);
        seconds(60);
        accept(engine, engine.proposeOnline(UUID.randomUUID(), a, "p1", false));
        seconds(60);
        tick(engine);
        // The discoverer becomes a monster across a restart; b keeps the race running.
        accept(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
        var saved = engine.committed();
        var players = new LinkedHashMap<>(saved.participants());
        players.put(a, players.get(a).withRole(ParticipantRole.MONSTER_LOBBY));
        var edited = new RoundSnapshot(saved.roundId(), saved.sequence(), saved.seed(), saved.version(), saved.rules(), saved.phase(),
                saved.pauseReason(), saved.challengeNanos(), saved.remainingPhaseNanos(), players, saved.cleanShutdown(),
                saved.timingUncertain(), saved.result(), saved.commons(), saved.adminPaused(), saved.joinOrder());
        var restored = RoundEngine.restore(RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(edited)), () -> now);
        assertEquals(saved.commons().netherFortresses(), restored.committed().commons().netherFortresses());
        seconds(100);
        accept(restored, restored.proposeOnline(UUID.randomUUID(), b, "p2", true));
        seconds(59);
        assertEquals(List.of(), revealed(tick(restored)), "Frozen while the server was down");
        seconds(1);
        assertEquals(List.of(new FortressReveal.Reveal(F, a, AT_F)), revealed(tick(restored)));
    }

    @Test void frozenChallengeTimeFreezesTheCountdownAndItResumes() {
        var engine = engine(RulesConfig.defaults());
        discover(engine, a, F, AT_F);
        seconds(100);
        accept(engine, engine.proposeAdminPause(UUID.randomUUID(), round, true));
        seconds(1_000);
        assertEquals(List.of(), revealed(tick(engine)), "An administrator's pause");
        accept(engine, engine.proposeAdminPause(UUID.randomUUID(), round, false));
        accept(engine, engine.proposeOnline(UUID.randomUUID(), a, "p1", false));
        accept(engine, engine.proposeOnline(UUID.randomUUID(), b, "p2", false));
        seconds(100);
        assertEquals(List.of(), revealed(tick(engine)), "Nobody online");
        accept(engine, engine.proposeOnline(UUID.randomUUID(), b, "p2", true));
        seconds(79);
        assertEquals(List.of(), revealed(tick(engine)));
        seconds(1);
        assertEquals(List.of(new FortressReveal.Reveal(F, a, AT_F)), revealed(tick(engine)));
    }

    @Test void revealedExactlyOnTheDelayAndKeptForTheRound() {
        var engine = engine(RulesConfig.defaults());
        discover(engine, a, F, AT_F);
        now += DELAY - 1;
        assertEquals(List.of(), revealed(tick(engine)), "A nanosecond short");
        now += 1;
        assertEquals(List.of(new FortressReveal.Reveal(F, a, AT_F)), revealed(tick(engine)));
        for (int i = 0; i < 3; i++) {
            seconds(500);
            var again = tick(engine);
            assertEquals(List.of(), revealed(again), "Reported once");
            assertTrue(fortresses(engine).fortresses().get(F).revealed());
            assertSame(again.before().commons().netherFortresses(), again.after().commons().netherFortresses());
        }
        var discovery = engine.proposeFortressDiscovery(UUID.randomUUID(), round, b, 1, G, AT_G);
        accept(engine, discovery);
        assertEquals(List.of(), revealed(discovery), "A discovery reveals nothing");
    }

    @Test void onlyThatLifeOfAnActiveHumanDiscovers() {
        var engine = engine(RulesConfig.defaults());
        for (var reporter : List.of(monster, withdrawn, UUID.randomUUID())) {
            var transition = engine.proposeFortressDiscovery(UUID.randomUUID(), round, reporter, 1, F, AT_F);
            accept(engine, transition);
            assertEquals(FortressReveal.Kind.IGNORED, FortressReveal.discover(transition.before(), reporter, 1, F, AT_F).kind());
            assertEquals(NetherFortresses.EMPTY, fortresses(engine), reporter.toString());
        }
        var stale = engine.proposeFortressDiscovery(UUID.randomUUID(), round, a, 2, F, AT_F);
        accept(engine, stale);
        assertEquals(NetherFortresses.EMPTY, fortresses(engine), "Another life's report");
        assertThrows(IllegalStateException.class, () -> engine.proposeFortressDiscovery(UUID.randomUUID(), UUID.randomUUID(), a, 1, F, AT_F));
        assertEquals(FortressReveal.Kind.DISCOVERED, discover(engine, a, F, AT_F).kind(), "Still undiscovered for a human");
        accept(engine, engine.proposeAbort(UUID.randomUUID(), "test"));
        assertEquals(FortressReveal.Kind.IGNORED, discover(engine, b, G, AT_G).kind(), "A settled round takes no discovery");
    }

    @Test void theConfiguredDelayApplies() {
        var rules = RulesConfig.defaults().with(FortressReveal.KEY, 30.0);
        assertEquals(30, FortressReveal.revealSeconds(rules));
        var engine = engine(rules);
        discover(engine, a, F, AT_F);
        seconds(30);
        assertEquals(List.of(new FortressReveal.Reveal(F, a, AT_F)), revealed(tick(engine)));
    }

    @Test void brokenSpawnersAreRecordedOnceWhoeverBreaksThem() {
        var engine = engine(RulesConfig.defaults());
        assertFalse(FortressReveal.spawnerBroken(engine.committed(), SPAWNER));
        var first = engine.proposeSpawnerBroken(UUID.randomUUID(), round, SPAWNER);
        assertEquals(RoundEngine.SPAWNER_BROKEN, first.eventType());
        accept(engine, first);
        assertTrue(FortressReveal.spawnerBroken(engine.committed(), SPAWNER));
        assertFalse(FortressReveal.spawnerBroken(engine.committed(), AT_F));
        var repeat = engine.proposeSpawnerBroken(UUID.randomUUID(), round, new StructurePlace(210, 76, -620));
        accept(engine, repeat);
        assertSame(repeat.before().commons().netherFortresses(), repeat.after().commons().netherFortresses());
        accept(engine, engine.proposeSpawnerBroken(UUID.randomUUID(), round, AT_G));
        assertEquals(Set.of(SPAWNER, AT_G), fortresses(engine).brokenSpawners());
        assertThrows(IllegalStateException.class, () -> engine.proposeSpawnerBroken(UUID.randomUUID(), UUID.randomUUID(), AT_F));
        accept(engine, engine.proposeAbort(UUID.randomUUID(), "test"));
        accept(engine, engine.proposeSpawnerBroken(UUID.randomUUID(), round, AT_F));
        assertEquals(NetherFortresses.EMPTY, fortresses(engine), "A settled round's world is gone");
    }

    @Test void fullTablesTakeNothingFurther() {
        var engine = engine(RulesConfig.defaults());
        var many = new LinkedHashMap<NetherFortresses.Start, NetherFortresses.Fortress>();
        for (int i = 0; i < NetherFortresses.MAX_FORTRESSES; i++)
            many.put(new NetherFortresses.Start(i, 0), new NetherFortresses.Fortress(AT_F, a, 0, false));
        var spawners = new java.util.HashSet<StructurePlace>();
        for (int i = 0; i < NetherFortresses.MAX_BROKEN_SPAWNERS; i++) spawners.add(new StructurePlace(i, 0, 0));
        var full = withFortresses(engine.view(), new NetherFortresses(many, spawners));
        var refused = FortressReveal.discover(full, b, 1, F, AT_F);
        assertEquals(FortressReveal.Kind.IGNORED, refused.kind());
        assertSame(full.commons().netherFortresses(), refused.next());
        assertEquals(FortressReveal.Kind.KNOWN, FortressReveal.discover(full, b, 1, new NetherFortresses.Start(0, 0), AT_F).kind());
        assertSame(full.commons().netherFortresses(), FortressReveal.recordBrokenSpawner(full, SPAWNER));
        many.put(F, new NetherFortresses.Fortress(AT_F, a, 0, false));
        assertThrows(IllegalArgumentException.class, () -> new NetherFortresses(many, Set.of()));
        spawners.add(SPAWNER);
        assertThrows(IllegalArgumentException.class, () -> new NetherFortresses(Map.of(), spawners));
        assertThrows(IllegalArgumentException.class, () -> new NetherFortresses.Fortress(AT_F, a, -1, false));
    }

    @Test void theRoundsEndForgetsEveryFortressAndSpawner() {
        var engine = engine(RulesConfig.defaults());
        discover(engine, a, F, AT_F);
        seconds(180);
        tick(engine);
        discover(engine, b, G, AT_G);
        accept(engine, engine.proposeSpawnerBroken(UUID.randomUUID(), round, SPAWNER));
        var abort = engine.proposeAbort(UUID.randomUUID(), "test");
        accept(engine, abort);
        assertEquals(NetherFortresses.EMPTY, fortresses(engine));
        assertEquals(List.of(), revealed(abort));
    }

    @Test void fortressesSurviveTheCodecInDiscoveryOrder() {
        var engine = engine(RulesConfig.defaults());
        discover(engine, a, G, AT_G);
        seconds(10);
        discover(engine, b, F, AT_F);
        seconds(170);
        tick(engine);
        accept(engine, engine.proposeSpawnerBroken(UUID.randomUUID(), round, SPAWNER));
        accept(engine, engine.proposeSpawnerBroken(UUID.randomUUID(), round, AT_F));
        var saved = engine.committed();
        byte[] bytes = RoundSnapshotCodec.encode(saved);
        var restored = RoundSnapshotCodec.decode(bytes);
        assertEquals(saved, restored);
        assertEquals(List.of(G, F), List.copyOf(restored.commons().netherFortresses().fortresses().keySet()));
        assertTrue(restored.commons().netherFortresses().fortresses().get(G).revealed());
        assertFalse(restored.commons().netherFortresses().fortresses().get(F).revealed());
        // Spawners are written sorted, whatever order they broke in.
        var state = saved.commons().netherFortresses();
        var same = withFortresses(saved, new NetherFortresses(state.fortresses(), Set.of(AT_F, SPAWNER)));
        assertArrayEquals(bytes, RoundSnapshotCodec.encode(same));
        var empty = withFortresses(saved, NetherFortresses.EMPTY);
        assertEquals(empty, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(empty)));
    }

    @Test void corruptFortressesAreRefused() {
        var players = new LinkedHashMap<UUID, Participant>();
        players.put(a, human(a));
        var state = new NetherFortresses(Map.of(F, new NetherFortresses.Fortress(AT_F, a, 5, false)), Set.of(SPAWNER));
        var snapshot = new RoundSnapshot(round, 1, 2, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 100, 0,
                players, false, false, null, new RoundCommons(Map.of(), 0, EndPortals.EMPTY, state), false, List.of());
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        // The section before the End portals' (an empty one: no occupancy, no occupant, nobody awaited, no portal) and the
        // heads nobody owns: a count, one fortress, a count, one spawner.
        int endPortals = 1 + 4 + 4 + 4;
        int fortress = 4 + 4 + 12 + 16 + 8 + 1;
        int sectionAt = bytes.length - RoundSnapshotCodecTest.headsTail(snapshot) - endPortals - (4 + fortress + 4 + 12);
        var buffer = java.nio.ByteBuffer.wrap(bytes);
        assertEquals(1, buffer.getInt(sectionAt));
        assertEquals(1, buffer.getInt(sectionAt + 4 + fortress));
        byte[] unknown = bytes.clone();
        java.nio.ByteBuffer.wrap(unknown).putLong(sectionAt + 4 + 4 + 4 + 12, 99);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(unknown), "A discoverer who is no participant");
        byte[] early = bytes.clone();
        java.nio.ByteBuffer.wrap(early).putLong(sectionAt + 4 + 4 + 4 + 12 + 16, -1);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(early), "A negative discovery time");
        for (int count : new int[] {-1, NetherFortresses.MAX_FORTRESSES + 1, 2}) {
            byte[] corrupt = bytes.clone();
            java.nio.ByteBuffer.wrap(corrupt).putInt(sectionAt, count);
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt), String.valueOf(count));
        }
        for (int count : new int[] {-1, NetherFortresses.MAX_BROKEN_SPAWNERS + 1, 2}) {
            byte[] corrupt = bytes.clone();
            java.nio.ByteBuffer.wrap(corrupt).putInt(sectionAt + 4 + fortress, count);
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt), "spawners " + count);
        }
    }

    private static List<FortressReveal.Reveal> revealed(RoundTransition transition) {
        return FortressReveal.newlyRevealed(transition.before(), transition.after());
    }

    /**
     * Commits a discovery by life 1 and returns what the platform recomputes from the committed transition, which must be
     * exactly what the engine applied.
     */
    private FortressReveal.Discovery discover(RoundEngine engine, UUID player, NetherFortresses.Start start, StructurePlace anchor) {
        var transition = engine.proposeFortressDiscovery(UUID.randomUUID(), round, player, 1, start, anchor);
        assertEquals(RoundEngine.FORTRESS_DISCOVERY, transition.eventType());
        accept(engine, transition);
        var discovery = FortressReveal.discover(transition.before(), player, 1, start, anchor);
        assertEquals(discovery.next(), transition.after().commons().netherFortresses());
        return discovery;
    }

    private RoundTransition tick(RoundEngine engine) {
        var transition = engine.proposeTick(UUID.randomUUID(), null, Set.of());
        accept(engine, transition);
        return transition;
    }

    private static NetherFortresses fortresses(RoundEngine engine) { return engine.committed().commons().netherFortresses(); }

    private static RoundSnapshot withFortresses(RoundSnapshot s, NetherFortresses fortresses) {
        return new RoundSnapshot(s.roundId(), s.sequence(), s.seed(), s.version(), s.rules(), s.phase(), s.pauseReason(),
                s.challengeNanos(), s.remainingPhaseNanos(), s.participants(), s.cleanShutdown(), s.timingUncertain(),
                s.result(), s.commons().withNetherFortresses(fortresses), s.adminPaused(), s.joinOrder());
    }

    private void seconds(long value) { now += value * SECOND; }

    private static Participant human(UUID id) {
        return Participant.of(id, "p" + id.getLeastSignificantBits(), d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        });
    }

    private RoundEngine engine(RulesConfig rules) {
        var players = new LinkedHashMap<UUID, Participant>();
        for (var id : List.of(a, b)) players.put(id, human(id));
        players.put(monster, Participant.of(monster, "p3", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        }));
        players.put(withdrawn, Participant.of(withdrawn, "p4", d -> {
            d.role = ParticipantRole.WITHDRAWN; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        }));
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, rules, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), () -> now);
        for (var id : List.of(a, b, monster)) accept(engine, engine.proposeOnline(UUID.randomUUID(), id, players.get(id).name(), true));
        return engine;
    }

    private static void accept(RoundEngine engine, RoundTransition transition) { assertTrue(engine.accept(transition)); }
}
