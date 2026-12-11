package dev.rushorrot.lobby;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** What an author's book is cut to (design 作者展位 3.2): vanilla's title limit, a player name's length of author. */
class CreditBoothsTest {
    @Test void titlesAreCutToVanillasLimitWithoutSplittingACharacter() {
        assertEquals("短名", CreditBooths.cut("短名", 32));
        assertEquals("长".repeat(32), CreditBooths.cut("长".repeat(40), 32));
        // The 32nd unit is the first half of an emoji: the whole emoji goes rather than half of it.
        var emoji = "a".repeat(31) + "😀" + "b";
        assertEquals("a".repeat(31), CreditBooths.cut(emoji, 32));
    }

    @Test void authorsKeepTheirFirstSixteenCharacters() {
        assertEquals("小叶", CreditBooths.firstCodePoints("小叶", 16));
        assertEquals("名".repeat(16), CreditBooths.firstCodePoints("名".repeat(20), 16));
        assertEquals("😀".repeat(16), CreditBooths.firstCodePoints("😀".repeat(20), 16), "code points, not UTF-16 units");
    }
}
