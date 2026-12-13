package dev.rushorrot.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.Stay;
import dev.rushorrot.core.round.TotemTrade;
import dev.rushorrot.core.round.TotemTrade.Obstacle;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The wandering trader's totem trade as his shelf shows it (docs/plan/流浪商人与绿宝石.md 2.1, 2.2). */
class TotemShelfTest {
    private static final String AFTERWARDS = "换到后站上营地祭坛复生";
    private static final int THRESHOLD = 256;

    private static TotemShelf shelf(Set<Obstacle> obstacles, int emeraldsShort, int stock) {
        return TotemShelf.of(new TotemTrade.Availability(obstacles, emeraldsShort), stock, THRESHOLD, Stay.STAND);
    }

    @Test void tooFewEmeraldsStrikeTheTradeOutAndNameTheShortfall() {
        var shelf = shelf(Set.of(Obstacle.EMERALDS_SHORT), 42, 1);
        assertTrue(shelf.soldOut());
        assertEquals(List.of(TotemShelf.emeraldsShort(THRESHOLD, 42), AFTERWARDS), shelf.lore());
    }

    @Test void anEmptyStockStrikesTheTradeOut() {
        var shelf = shelf(Set.of(Obstacle.OUT_OF_STOCK), 0, 0);
        assertTrue(shelf.soldOut());
        assertEquals(List.of(TotemShelf.NO_STOCK, AFTERWARDS), shelf.lore());
    }

    @Test void bothReasonsAreTold() {
        var shelf = shelf(Set.of(Obstacle.EMERALDS_SHORT, Obstacle.OUT_OF_STOCK), 240, 0);
        assertTrue(shelf.soldOut());
        assertEquals(List.of(TotemShelf.emeraldsShort(THRESHOLD, 240), TotemShelf.NO_STOCK, AFTERWARDS), shelf.lore());
    }

    @Test void anOpenTradeSaysHowManyTheTraderHolds() {
        var shelf = shelf(Set.of(), 0, 3);
        assertFalse(shelf.soldOut());
        assertEquals(List.of(TotemShelf.open(3), AFTERWARDS), shelf.lore());
        assertEquals("流浪商人手上有 **3** 个", TotemShelf.open(3));
    }

    @Test void aHolderIsSentToTheAltarWhateverElseHolds() {
        var shelf = shelf(Set.of(Obstacle.HOLDS_TOTEM, Obstacle.EMERALDS_SHORT, Obstacle.OUT_OF_STOCK), 10, 0);
        assertTrue(shelf.soldOut());
        assertEquals(List.of("你已经有复生图腾了，去祭坛复生吧"), shelf.lore());
    }

    @Test void anythingElseTheEngineWouldRefuseIsNeverOffered() {
        for (var obstacle : List.of(Obstacle.CLOSED, Obstacle.NOT_IN_CAMP, Obstacle.HOLDS_TOTEM))
            assertTrue(shelf(Set.of(obstacle), 0, 1).soldOut(), obstacle.name());
    }

    @Test void theShortfallAndTheThresholdAreKeyValues() {
        assertEquals("身上的绿宝石达到 **256** 个才可以兑换这个哦 ~（还差 **7** 个）", TotemShelf.emeraldsShort(256, 7));
        assertEquals("流浪商人手上还没有复生图腾", TotemShelf.NO_STOCK);
    }

    @Test void theLastLineIsWordedForHowTheCampReachesItsAltar() {
        assertEquals("换到后站上营地祭坛复生", TotemShelf.afterwards(Stay.STAND));
        assertEquals("换到后躺上营地祭坛的床复生", TotemShelf.afterwards(Stay.LIE));
        assertEquals("换到后坐上营地祭坛的席位复生", TotemShelf.afterwards(Stay.SIT));
        assertEquals("换到后到营地祭坛待够时间复生", TotemShelf.afterwards(Stay.ANY));
        var shelf = TotemShelf.of(new TotemTrade.Availability(Set.of(), 0), 2, THRESHOLD, Stay.LIE);
        assertEquals(List.of(TotemShelf.open(2), TotemShelf.afterwards(Stay.LIE)), shelf.lore());
    }
}
