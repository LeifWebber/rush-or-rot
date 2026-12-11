package dev.rushorrot.core.record;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.RoundResult;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What the camp's podium says and wears for the reigning champion. */
class ChampionStandTest {
    private static final UUID WINNER = UUID.randomUUID();

    private static Champion champion(long sequence, long millis, boolean uncertain, long defenses) {
        var round = new RoundHistory(UUID.randomUUID(), sequence, 1, RulesConfig.defaults(),
                new RoundResult(RoundResult.Kind.COMPLETED, WINNER, "FIRST_DRAGON_HUMAN_FINAL_HIT"),
                millis * 1_000_000, uncertain, true, 1, Set.of());
        return new Champion(WINNER, "Lin", null, round, defenses);
    }

    private static FinisherLook look(UUID player, String killItem) {
        return new FinisherLook(player, Arrays.asList("head", "chest", null, "feet", "sword", "shield"), killItem);
    }

    @Test void theRecordTellsRoundTimeToTheSecondAndDoubtTheHeadlineTheDefences() {
        var fresh = new ChampionStand(champion(42, 2_232_084, false, 0), Optional.empty());
        assertEquals(List.of("第 42 轮", "0:37:12"), fresh.record());
        assertEquals(Optional.empty(), fresh.defended(), "No defence yet, nothing under the name");
        var held = new ChampionStand(champion(7, 3_723_456, true, 3), Optional.empty());
        assertEquals(List.of("第 7 轮", "1:02:03", "计时存疑"), held.record());
        assertEquals(Optional.of("已守擂 3 轮"), held.defended());
        assertEquals("右键查看第 7 轮成绩卡", new ChampionStand(champion(7, 1, false, 0), Optional.empty()).cardHint());
    }

    @Test void theKillItemTakesTheMainHand() {
        var stand = new ChampionStand(champion(1, 1, false, 0), Optional.of(look(WINNER, "bed")));
        assertTrue(stand.dressed());
        assertEquals(Arrays.asList("head", "chest", null, "feet", "bed", "shield"), stand.wear());
    }

    @Test void withoutAKillItemTheWornMainHandStays() {
        var stand = new ChampionStand(champion(1, 1, false, 0), Optional.of(look(WINNER, null)));
        assertEquals("sword", stand.wear().get(ChampionStand.MAIN_HAND));
    }

    @Test void someoneElsesLookOrNoneLeavesTheChampionUndressed() {
        var corrected = new ChampionStand(champion(1, 1, false, 0), Optional.of(look(UUID.randomUUID(), "bed")));
        assertFalse(corrected.dressed());
        assertEquals(java.util.Collections.nCopies(FinisherLook.SLOTS, (String) null), corrected.wear());
        var bare = new ChampionStand(champion(1, 1, false, 0), Optional.empty());
        assertFalse(bare.dressed());
        assertEquals(FinisherLook.SLOTS, bare.wear().size());
        assertTrue(bare.wear().stream().allMatch(java.util.Objects::isNull));
        assertThrows(UnsupportedOperationException.class, () -> bare.wear().set(0, "x"));
        assertEquals(List.of(), bare.wear().stream().filter(java.util.Objects::nonNull).toList());
    }
}
