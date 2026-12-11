package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import java.nio.ByteBuffer;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The skin a player entered a round with, kept for the round's records (issue #10). */
class PlayerSkinTest {
    private static final UUID A = new UUID(3, 1), B = new UUID(3, 2);
    private static final PlayerSkin SKIN = new PlayerSkin("dGV4dHVyZXM=", "c2lnbmF0dXJl");

    private static RoundEngine waiting() {
        var engine = RoundEngine.create(UUID.randomUUID(), 1, 7, RulesConfig.defaults(), () -> 0);
        assertTrue(engine.accept(engine.proposeWorldReady(UUID.randomUUID())));
        return engine;
    }

    @Test void anEntrysSkinIsKeptAndAnUnknownOneNeverErasesIt() {
        var engine = waiting();
        UUID round = engine.committed().roundId();
        assertTrue(engine.accept(engine.proposeAssembly(UUID.randomUUID(), round, A, "Alice", SKIN, false)));
        assertEquals(SKIN, engine.committed().participants().get(A).skin());
        assertTrue(engine.accept(engine.proposeAssembly(UUID.randomUUID(), round, A, "Alice", null, true)));
        assertEquals(SKIN, engine.committed().participants().get(A).skin(), "Unknown keeps the skin seen");
        var changed = new PlayerSkin("Y2hhbmdlZA==", null);
        assertTrue(engine.accept(engine.proposeAssembly(UUID.randomUUID(), round, A, "Alice", changed, true)));
        assertEquals(changed, engine.committed().participants().get(A).skin(), "A newer skin replaces it");
        assertTrue(engine.accept(engine.proposeAssembly(UUID.randomUUID(), round, B, "Bob", null, true)));
        assertNull(engine.committed().participants().get(B).skin(), "An offline server's player has none");
        var snapshot = engine.committed();
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(RoundSnapshotCodec.SCHEMA, ByteBuffer.wrap(bytes).getInt(4));
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
    }

    @Test void skinsAreBoundedAndNeverBlank() {
        assertThrows(IllegalArgumentException.class, () -> new PlayerSkin("", null));
        assertThrows(IllegalArgumentException.class, () -> new PlayerSkin("v", ""));
        assertThrows(IllegalArgumentException.class, () -> new PlayerSkin("x".repeat(PlayerSkin.MAX_BYTES + 1), null));
        assertThrows(NullPointerException.class, () -> new PlayerSkin(null, "s"));
        assertThrows(IllegalArgumentException.class, () -> new MonsterKills(0, 5));
        assertThrows(IllegalArgumentException.class, () -> new MonsterKills(1, -1));
    }
}
