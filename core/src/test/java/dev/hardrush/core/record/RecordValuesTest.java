package dev.hardrush.core.record;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RecordValuesTest {
    private final UUID player = UUID.randomUUID(), round = UUID.randomUUID();

    @Test void boardEntryRanksFromOneAndFirstPlacesHoldTheRecord() {
        var entry = new LeaderboardEntry(1, player, "Alice", 12_999_999, round, 3);
        assertTrue(entry.recordHolder()); assertEquals(12, entry.challengeMillis());
        assertFalse(new LeaderboardEntry(3, player, "Alice", 1, round, 3).recordHolder());
        assertThrows(IllegalArgumentException.class, () -> new LeaderboardEntry(0, player, "Alice", 1, round, 3));
        assertThrows(IllegalArgumentException.class, () -> new LeaderboardEntry(1, player, "Alice", 1, round, 0));
    }

    @Test void profileTextsAreBoundedAndASignatureNeedsItsSkin() {
        assertNotNull(new ParticipantProfile(round, player, null, null));
        assertNotNull(new ParticipantProfile(round, player, "v".repeat(ParticipantProfile.MAX_TEXT_BYTES), null));
        assertThrows(IllegalArgumentException.class, () -> new ParticipantProfile(round, player, null, "signature"));
        assertThrows(IllegalArgumentException.class, () -> new ParticipantProfile(round, player, "v".repeat(ParticipantProfile.MAX_TEXT_BYTES + 1), null));
        assertThrows(IllegalArgumentException.class, () -> new WinnerLook(player, "x".repeat(WinnerLook.MAX_PAYLOAD_BYTES + 1)));
    }

    @Test void careerRankExistsExactlyWithAPersonalBest() {
        var best = Optional.of(new CareerRecord.PersonalBest(round, 2, 9_000_000));
        assertEquals(9, new CareerRecord(player, "Alice", 3, 1, best, OptionalInt.of(2), 1, 0).best().orElseThrow().challengeMillis());
        assertThrows(IllegalArgumentException.class, () -> new CareerRecord(player, "Alice", 3, 1, best, OptionalInt.empty(), 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new CareerRecord(player, "Alice", 3, 1, Optional.empty(), OptionalInt.of(1), 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ChampionRecord(player, "Alice", round, 1, 1, false, -1));
        assertThrows(IllegalArgumentException.class, () -> new RoundHighlight(RoundHighlight.Title.TOP_HUNTER, player, "Alice", -1));
    }
}
