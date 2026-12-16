package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class EmeraldExchangeTest {
    @Test
    void exchangingAllLeavesOnlyTheOddCoin() {
        assertEquals(0, Emeralds.exchangeAll(0));
        assertEquals(0, Emeralds.exchangeAll(1));
        assertEquals(40, Emeralds.exchangeAll(80));
        assertEquals(40, Emeralds.exchangeAll(81));
        assertEquals(167, Emeralds.exchangeAll(335));
    }

    @Test
    void theBatchTakesEveryWholeEmeraldUpToOneTradeAndNeverLessThanTwo() {
        int least = 2 * Emeralds.COINS_PER_EMERALD;
        assertEquals(least, Emeralds.exchangeBatch(0));
        assertEquals(least, Emeralds.exchangeBatch(3));
        assertEquals(least, Emeralds.exchangeBatch(5));
        assertEquals(80, Emeralds.exchangeBatch(81));
        assertEquals(MonsterCoins.MAX_PRICE, Emeralds.exchangeBatch(MonsterCoins.MAX_PRICE + 1));
        assertEquals(MonsterCoins.MAX_PRICE, Emeralds.exchangeBatch(Integer.MAX_VALUE));
        for (int coins = 0; coins < 1000; coins++) {
            int batch = Emeralds.exchangeBatch(coins);
            assertEquals(0, batch % Emeralds.COINS_PER_EMERALD, coins + " coins");
            assertTrue(batch <= MonsterCoins.MAX_PRICE, coins + " coins");
            if (coins >= least) assertTrue(batch <= coins, coins + " coins");
        }
    }
}
