package dev.rushorrot.round;

import static org.junit.jupiter.api.Assertions.*;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.persistence.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link RoundSession#totemAttendance}: the once-a-second tick asks the platform which loose totems someone is near and
 * hands that to the engine, which returns an expired totem nobody is near to the witch (issue #110).
 */
class TotemReturnSessionTest {
    private static final TotemPlace PLACE = new TotemPlace("minecraft:overworld", 0, 64, 0);

    @TempDir Path temp;
    final UUID round = UUID.randomUUID(), hunter = UUID.randomUUID(), human = UUID.randomUUID();
    final UUID kept = UUID.randomUUID(), lost = UUID.randomUUID();
    final AtomicLong clock = new AtomicLong();
    final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();
    final List<RoundTransitionSeen> committed = new ArrayList<>();

    record RoundTransitionSeen(String type, RoundSnapshot before, RoundSnapshot after) {}

    @Test void theTickAsksForTheCommittedRoundAndOnlyTheTotemNobodyIsNearReturns() throws Exception {
        try (var session = open(seed())) {
            var asked = new ArrayList<RoundSnapshot>();
            session.totemAttendance(r -> { asked.add(r); return Set.of(kept); });
            var returned = tickUntilReturn(session);
            assertEquals(Set.of(kept, lost), returned.before().looseTotems().keySet(), "Both were registered before the tick");
            assertEquals(Set.of(kept), returned.after().looseTotems().keySet(), "Only the attended one stays");
            assertTrue(returned.after().looseTotems().get(kept).attendedAtChallengeNanos().isPresent(), "It remembers someone was near");
            assertEquals(1, returned.after().witchTotemStock());
            assertEquals(Set.of(lost), dev.rushorrot.revival.TotemDrops.returned(returned.type(), returned.before(), returned.after()).keySet(),
                    "The platform reads the returned totem from the commit");
            assertTrue(dev.rushorrot.revival.TotemDrops.returned("TICK", returned.before(), returned.after()).isEmpty(),
                    "Only a TOTEM_RETURN commit returns anything");
            assertFalse(asked.isEmpty(), "The hook was asked");
            assertTrue(asked.stream().allMatch(r -> r.roundId().equals(round) && r.looseTotems().keySet().containsAll(Set.of(kept, lost))),
                    "With the committed round and its registry");
        }
    }

    @Test void withoutTheHookNobodyIsNearAndEveryExpiredTotemReturns() throws Exception {
        try (var session = open(seed())) {
            var returned = tickUntilReturn(session);
            assertTrue(returned.after().looseTotems().isEmpty());
            assertEquals(2, returned.after().witchTotemStock());
        }
    }

    /** Ticks a second at a time until a {@code TOTEM_RETURN} commits; both totems expire after one second of race time. */
    RoundTransitionSeen tickUntilReturn(RoundSession session) throws Exception {
        for (int i = 0; i < 10; i++) {
            clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            session.tick();
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            var found = committed.stream().filter(seen -> RoundEngine.TOTEM_RETURN.equals(seen.type())).findFirst();
            if (found.isPresent()) return found.get();
        }
        return fail("No totem returned: " + committed.stream().map(RoundTransitionSeen::type).toList());
    }

    Path seed() throws Exception {
        Path path = temp.toRealPath().resolve("return-" + UUID.randomUUID() + ".sqlite");
        var monster = new Participant(hunter, "Hunter", ParticipantRole.MONSTER_LOBBY, false, false, 100, 0, 1, false,
                MonsterRole.CREEPER, MonsterDimension.OVERWORLD, 0, 0);
        var player = new Participant(human, "Human", ParticipantRole.HUMAN_ACTIVE, false, false, 100, 0, 1, 0,
                MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false);
        var players = new LinkedHashMap<UUID, Participant>(Map.of(hunter, monster, human, player));
        var base = RulesConfig.decode(RulesConfig.defaults().encode()
                .replaceAll("(?m)^combat\\.coin\\.creeperUnlock=.*\n", ""));
        var values = new HashMap<>(base.combatValues());
        values.put(TotemExpiry.EXPIRE_KEY, 1_000.0);
        var rules = new RulesConfig(base.schemaVersion(), base.mode(), base.minecraftVersion(), base.difficulty(),
                base.generationRule(), values, base.startCountdownMillis(), base.successCelebrationMillis(), base.failureDisplayMillis());
        assertTrue(TotemExpiry.enabled(rules), "A coin round");
        var totems = new LinkedHashMap<UUID, LooseTotem>();
        for (var token : List.of(kept, lost))
            totems.put(token, new LooseTotem(hunter, 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), 0, PLACE));
        var snapshot = new RoundSnapshot(round, 1, 9, 0, rules, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null, totems);
        try (var store = new SqliteRoundStore(path, "test")) {
            assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "FIXTURE")));
        }
        return path;
    }

    RoundSession open(Path path) throws Exception {
        var session = TestSessions.open(path, clock::get, callbacks::add);
        pump(() -> session.state() == RoundSession.State.OPEN);
        session.adaptersReady(round);
        pump(() -> !session.mutationPending());
        session.onOnline(human, "Human", true);
        pump(() -> !session.mutationPending());
        session.onOnline(hunter, "Hunter", true);
        pump(() -> !session.mutationPending());
        session.onCommitted((before, after) -> committed.add(new RoundTransitionSeen(session.committedEventType(), before, after)));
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
