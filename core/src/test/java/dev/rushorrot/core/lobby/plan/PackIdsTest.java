package dev.rushorrot.core.lobby.plan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PackIdsTest {
    @Test
    void englishNamesKeepTheirWords() {
        assertEquals("snow-camp", PackIds.slug("Snow Camp", 27));
        assertEquals("cherry-sanctum-2", PackIds.slug("  Cherry_Sanctum -- 2! ", 27));
        assertEquals("a-b-c", PackIds.slug("a.b,c", 27));
    }

    @Test
    void nonAsciiIsDroppedAndEmptyFallsBack() {
        assertEquals("lobby", PackIds.slug("雪地营地", 27));
        assertEquals("lobby", PackIds.slug("--- !!", 27));
        assertEquals("camp", PackIds.slug("雪地 camp", 27));
        assertEquals("v2", PackIds.slug("营地v2", 27));
    }

    @Test
    void longNamesAreCutWithoutATrailingDash() {
        assertEquals("a".repeat(27), PackIds.slug("a".repeat(40), 27));
        assertEquals("a".repeat(26), PackIds.slug("a".repeat(26) + " bcd", 27));
    }

    @Test
    void freshIdsMatchThePackIdRules() {
        var random = new Random(1);
        for (var name : List.of("Snow Camp", "雪地营地", "x".repeat(64), "The Very Long Lobby Name Of A Friend", "A_B-C")) {
            var id = PackIds.fresh(name, random);
            assertTrue(PackManifest.ID.matcher(id).matches(), id);
            assertTrue(id.length() <= 32, id);
            assertTrue(id.matches(".*-[0-9a-f]{4}"), id);
        }
        assertEquals("snow-camp-" + String.format("%04x", new Random(7).nextInt(1 << 16)), PackIds.fresh("Snow Camp", new Random(7)));
        assertTrue(PackIds.fresh("雪地营地", random).startsWith("lobby-"));
    }
}
