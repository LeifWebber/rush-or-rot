package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.GameMode;
import dev.rushorrot.core.config.RulesConfig;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** {@link RoundSnapshot#joinOrder}: the order participants entered play, kept for the round and across a restart. */
class JoinOrderTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID C = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    private static final UUID D = UUID.fromString("00000000-0000-0000-0000-00000000000d");

    private static final class Clock implements MonotonicClock {
        long now;
        public long nanoTime() { return now; }
        void millis(long value) { now += value * 1_000_000; }
    }

    private final Clock clock = new Clock();

    private static void apply(RoundEngine engine, RoundTransition event) { assertTrue(engine.accept(event)); }

    @Test void startersByIdThenLateJoinersAsTheyCome() {
        var engine = RoundEngine.create(UUID.randomUUID(), 1, 1, RulesConfig.defaults().withMode(GameMode.NORMAL), clock);
        apply(engine, engine.proposeWorldReady(UUID.randomUUID()));
        // C assembled first, but A and C start together: by id. B registers but stays in the lobby, unready.
        apply(engine, TestJoins.ready(engine, C, "Cleo"));
        apply(engine, TestJoins.unready(engine, B, "Bea"));
        apply(engine, TestJoins.ready(engine, A, "Ada"));
        assertEquals(List.of(), engine.view().joinOrder(), "Nobody has entered play in the lobby");
        clock.millis(30_000);
        apply(engine, TestTicks.tick(engine));
        TestJoins.landAll(engine, t -> apply(engine, t));
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        assertEquals(List.of(A, C), engine.view().joinOrder(), "An unready lobby player has not entered");

        // D joins mid-round, then B leaves the lobby for the race: each after everyone before, whatever its id.
        apply(engine, TestJoins.admit(engine, D, "Dan"));
        apply(engine, TestJoins.admit(engine, B, "Bea"));
        assertEquals(List.of(A, C, D, B), engine.view().joinOrder());

        // Disconnecting and reconnecting, or a restart from the stored snapshot, changes nothing.
        apply(engine, engine.proposeOnline(UUID.randomUUID(), A, "Ada", false));
        apply(engine, engine.proposeOnline(UUID.randomUUID(), A, "Ada", true));
        assertEquals(List.of(A, C, D, B), engine.view().joinOrder());
        var stored = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.view()));
        assertEquals(List.of(A, C, D, B), stored.joinOrder());
        assertEquals(List.of(A, C, D, B), RoundEngine.restore(stored, clock).view().joinOrder());
        assertEquals(List.of(A, C, D, B), RoundEngine.restoreForRecovery(stored, clock).view().joinOrder());
    }

    @Test void theConstructorKeepsTheGivenOrderAndAppendsTheRestById() {
        var players = players(Map.of(A, ParticipantRole.HUMAN_ACTIVE, B, ParticipantRole.LOBBY,
                C, ParticipantRole.MONSTER_LOBBY, D, ParticipantRole.WITHDRAWN));
        assertEquals(List.of(D, A, C), snapshot(players, List.of(D)).joinOrder());
        assertEquals(List.of(A, C, D), snapshot(players, List.of()).joinOrder(), "Built without one: by id");
        for (var invalid : List.of(List.of(B), List.of(A, A), List.of(new UUID(9, 9)))) {
            assertThrows(IllegalArgumentException.class, () -> snapshot(players, invalid), invalid.toString());
        }
    }

    @Test void schemaTwentyThreeRoundTripsAndOlderSchemasDeriveTheOrderById() {
        var players = players(Map.of(A, ParticipantRole.HUMAN_ACTIVE, C, ParticipantRole.MONSTER_DEPLOYED, D, ParticipantRole.HUMAN_ACTIVE));
        var current = snapshot(players, List.of(D, A, C));
        byte[] bytes = RoundSnapshotCodec.encode(current);
        assertEquals(RoundSnapshotCodec.SCHEMA, ByteBuffer.wrap(bytes).getInt(4));
        assertEquals(current, RoundSnapshotCodec.decode(bytes));
        assertEquals(List.of(D, A, C), RoundSnapshotCodec.decode(bytes).joinOrder());

        var migrated = RoundSnapshotCodec.decode(RoundSnapshotCodecMigrationTest.currentAsV22(bytes, 3));
        assertEquals(List.of(A, C, D), migrated.joinOrder());

        // The order sits just before the two empty v24 counts, the empty v25, v26, v28 and v29 ones, the empty v31 End portals and the heads' two: a count, then the ids.
        int countAt = bytes.length - 8 - RoundSnapshotCodecMigrationTest.END_PORTALS - RoundSnapshotCodecMigrationTest.BANKED_SPENDING - RoundSnapshotCodecMigrationTest.STRONGHOLDS
                - RoundSnapshotCodecMigrationTest.BOUNTY_LOCKS - RoundSnapshotCodecMigrationTest.HUMAN_KILLS
                - RoundSnapshotCodecMigrationTest.HONOURS - (4 + 3 * 16);
        assertEquals(3, ByteBuffer.wrap(bytes).getInt(countAt));
        for (int count : new int[] {-1, 4}) {
            byte[] corrupt = bytes.clone();
            ByteBuffer.wrap(corrupt).putInt(countAt, count);
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt), String.valueOf(count));
        }
        byte[] repeated = bytes.clone();
        ByteBuffer.wrap(repeated).putLong(countAt + 4 + 16, D.getMostSignificantBits()).putLong(countAt + 4 + 24, D.getLeastSignificantBits());
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(repeated));
        byte[] unknown = bytes.clone();
        ByteBuffer.wrap(unknown).putLong(countAt + 4, 99);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(unknown));
    }

    private static Map<UUID, Participant> players(Map<UUID, ParticipantRole> roles) {
        var players = new LinkedHashMap<UUID, Participant>();
        roles.forEach((id, role) -> players.put(id, new Participant(id, "P" + id.getLeastSignificantBits(), role, true, false,
                0, role == ParticipantRole.LOBBY ? -1 : 0, role == ParticipantRole.LOBBY ? 0 : 1, 0,
                MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, role == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0,
                Map.of(), MonsterWallet.EMPTY, 0, false)));
        return players;
    }

    private static RoundSnapshot snapshot(Map<UUID, Participant> players, List<UUID> joinOrder) {
        return new RoundSnapshot(UUID.fromString("10000000-0000-0000-0000-000000000001"), 1, 1, 3, RulesConfig.defaults(),
                RoundPhase.RUNNING, PauseReason.NONE, 0, 0, players, false, false, null, RoundCommons.EMPTY, false, joinOrder);
    }
}
