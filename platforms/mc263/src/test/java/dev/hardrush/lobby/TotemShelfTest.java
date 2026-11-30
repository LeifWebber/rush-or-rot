package dev.hardrush.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.round.TotemTrade;
import dev.hardrush.core.round.TotemTrade.Obstacle;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The witch's totem trade as her shelf shows it (issue #110). */
class TotemShelfTest {
    private static TotemShelf shelf(Set<Obstacle> obstacles, int spentShort, int stock) {
        return TotemShelf.of(new TotemTrade.Availability(obstacles, spentShort), stock);
    }

    @Test void tooLittleSpendingStrikesTheTradeOutAndNamesTheCoinsStillToSpend() {
        var shelf = shelf(Set.of(Obstacle.SPENT_SHORT), 42, 1);
        assertTrue(shelf.soldOut());
        assertEquals(List.of(TotemShelf.spentShort(42), TotemShelf.AFTERWARDS), shelf.lore());
    }

    @Test void anEmptyStockStrikesTheTradeOut() {
        var shelf = shelf(Set.of(Obstacle.OUT_OF_STOCK), 0, 0);
        assertTrue(shelf.soldOut());
        assertEquals(List.of(TotemShelf.NONE_IDLE, TotemShelf.AFTERWARDS), shelf.lore());
    }

    @Test void bothReasonsAreTold() {
        var shelf = shelf(Set.of(Obstacle.SPENT_SHORT, Obstacle.OUT_OF_STOCK), 250, 0);
        assertTrue(shelf.soldOut());
        assertEquals(List.of(TotemShelf.spentShort(250), TotemShelf.NONE_IDLE, TotemShelf.AFTERWARDS), shelf.lore());
    }

    @Test void anOpenTradeSaysHowManyTheWitchHolds() {
        var shelf = shelf(Set.of(), 0, 3);
        assertFalse(shelf.soldOut());
        assertEquals(List.of(TotemShelf.open(3), TotemShelf.AFTERWARDS), shelf.lore());
    }

    @Test void tooFewCoinsIsLeftToTheNativePaymentSlots() {
        var shelf = shelf(Set.of(Obstacle.NOT_ENOUGH_COINS), 0, 1);
        assertFalse(shelf.soldOut(), "Vanilla cannot take a trade it cannot pay for");
        assertEquals(List.of(TotemShelf.open(1), TotemShelf.AFTERWARDS), shelf.lore());
    }

    @Test void anythingElseTheEngineWouldRefuseIsNeverOffered() {
        for (var obstacle : List.of(Obstacle.CLOSED, Obstacle.NOT_IN_CAMP, Obstacle.HOLDS_TOTEM))
            assertTrue(shelf(Set.of(obstacle), 0, 1).soldOut(), obstacle.name());
    }

    @Test void theCoinsStillToSpendAreAKeyValue() {
        assertEquals("还需要在商店消费 **7** 币", TotemShelf.spentShort(7));
    }
}
