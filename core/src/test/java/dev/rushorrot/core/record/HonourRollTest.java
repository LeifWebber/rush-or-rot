package dev.rushorrot.core.record;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.record.Honour.Glow;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Who in the camp has standing, and which markers each standing earns. */
class HonourRollTest {
    private static final UUID PAST = UUID.randomUUID(), REIGNING = UUID.randomUUID(), FAST = UUID.randomUUID(),
            BOTH = UUID.randomUUID(), TIED = UUID.randomUUID(), STRANGER = UUID.randomUUID();

    private static HonourRoll roll() {
        return new HonourRoll(Map.of(PAST, 1L, REIGNING, 2L, FAST, 1L, BOTH, 5L, TIED, 1L), crown(BOTH), Set.of(BOTH, FAST, TIED));
    }

    private static Optional<HonourRoll.Crown> crown(UUID player) { return Optional.of(new HonourRoll.Crown(player, UUID.randomUUID())); }

    @Test void theChampionIsTheCrownsPlayer() {
        var round = UUID.randomUUID();
        var roll = new HonourRoll(Map.of(REIGNING, 1L), Optional.of(new HonourRoll.Crown(REIGNING, round)), Set.of());
        assertEquals(Optional.of(REIGNING), roll.champion());
        assertEquals(round, roll.crown().orElseThrow().roundId());
        assertTrue(HonourRoll.EMPTY.champion().isEmpty());
    }

    @Test void aPlayerWithoutWinsOrTitlesHasNoHonour() {
        assertTrue(roll().honour(STRANGER).isEmpty());
        assertTrue(HonourRoll.EMPTY.honour(PAST).isEmpty());
    }

    @Test void aPastWinnerOnlyWearsTheBadgeAndTheElytra() {
        var honour = roll().honour(PAST).orElseThrow();
        assertEquals(1, honour.championships());
        assertFalse(honour.champion()); assertFalse(honour.recordHolder());
        assertEquals(Glow.NONE, honour.glow()); assertFalse(honour.sparks()); assertFalse(honour.rockets());
        assertTrue(honour.elytra()); assertEquals("★", honour.badge());
    }

    @Test void theReigningChampionGlowsGoldAndLaunchesRockets() {
        var roll = new HonourRoll(Map.of(REIGNING, 2L), crown(REIGNING), Set.of());
        var honour = roll.honour(REIGNING).orElseThrow();
        assertTrue(honour.champion()); assertFalse(honour.recordHolder());
        assertEquals(Glow.GOLD, honour.glow()); assertFalse(honour.sparks()); assertTrue(honour.rockets());
        assertTrue(honour.elytra()); assertEquals("★2", honour.badge());
    }

    @Test void aRecordHolderGlowsAquaAndSparksWithoutReigning() {
        var honour = roll().honour(FAST).orElseThrow();
        assertFalse(honour.champion()); assertTrue(honour.recordHolder());
        assertEquals(Glow.AQUA, honour.glow()); assertTrue(honour.sparks()); assertTrue(honour.rockets());
        assertTrue(honour.elytra());
    }

    @Test void theChampionWhoAlsoHoldsTheRecordGlowsGoldAndAlsoSparks() {
        var honour = roll().honour(BOTH).orElseThrow();
        assertEquals(Glow.GOLD, honour.glow()); assertTrue(honour.sparks()); assertTrue(honour.rockets());
        assertEquals("★5", honour.badge());
    }

    @Test void everyoneTiedForFirstPlaceHoldsTheRecord() {
        var roll = roll();
        assertTrue(roll.honour(FAST).orElseThrow().recordHolder());
        assertTrue(roll.honour(TIED).orElseThrow().recordHolder());
        assertFalse(roll.honour(REIGNING).orElseThrow().recordHolder());
    }

    @Test void theBadgeShowsTheCountOnlyAboveOne() {
        assertEquals("★", new Honour(1, false, false).badge());
        assertEquals("★2", new Honour(2, false, false).badge());
        assertEquals("★12", new Honour(12, true, true).badge());
    }

    @Test void titlesWithoutRecordedWinsStillCountAsOneWin() {
        var roll = new HonourRoll(Map.of(), crown(REIGNING), Set.of(FAST));
        assertEquals("★", roll.honour(REIGNING).orElseThrow().badge());
        assertEquals("★", roll.honour(FAST).orElseThrow().badge());
        assertTrue(roll.honour(FAST).orElseThrow().elytra());
    }

    @Test void aWinnerWithZeroWinsIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new HonourRoll(Map.of(PAST, 0L), Optional.empty(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new Honour(-1, false, false));
    }
}
