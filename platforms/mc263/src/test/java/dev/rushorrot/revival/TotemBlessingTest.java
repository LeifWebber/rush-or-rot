package dev.rushorrot.revival;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** The totems' luck level and their looting on top of the weapon's (issue #110 §3). */
class TotemBlessingTest {
    @Test
    void luckIsOneLevelPerTotemUpToThree() {
        assertEquals(0, TotemLuck.level(0));
        assertEquals(1, TotemLuck.level(1));
        assertEquals(2, TotemLuck.level(2));
        assertEquals(3, TotemLuck.level(3));
        assertEquals(3, TotemLuck.level(4));
        assertEquals(0, TotemLuck.level(-1));
    }

    @Test
    void totemsAddToTheWeaponUpToThree() {
        assertEquals(1, TotemLooting.level(0, false, 1), "No weapon looting, one totem");
        assertEquals(3, TotemLooting.level(2, false, 1), "Looting II and one totem");
        assertEquals(3, TotemLooting.level(3, false, 2), "The sum stops at III");
        assertEquals(3, TotemLooting.level(0, false, 7), "So do many totems");
        assertEquals(2, TotemLooting.level(2, false, 0), "Without totems the weapon's own level");
    }

    @Test
    void aWeaponAboveThreeIsNeverLowered() {
        assertEquals(5, TotemLooting.level(5, false, 1));
        assertEquals(4, TotemLooting.level(4, false, 3));
    }

    @Test
    void aTotemInTheMainHandIsNotAWeapon() {
        assertEquals(1, TotemLooting.level(1, true, 1), "Its own Looting I is the one totem, not one more");
        assertEquals(2, TotemLooting.level(1, true, 2));
        assertEquals(3, TotemLooting.level(1, true, 5));
    }
}
