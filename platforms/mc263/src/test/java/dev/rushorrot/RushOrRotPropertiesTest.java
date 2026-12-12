package dev.rushorrot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

final class RushOrRotPropertiesTest {
    /** A switch that is on by default goes off for the value false alone: a bare flag or a typo must not close a server's rounds. */
    @Test void onlyFalseTurnsADefaultOnSwitchOff() {
        String name = RushOrRotProperties.COMPETITION_ENABLED, before = System.getProperty(name);
        try {
            System.clearProperty(name);
            assertEquals(true, RushOrRotProperties.competitionEnabled(), "unset");
            for (String on : new String[] {"", "true", "TRUE", "flase", "0", "no"}) {
                System.setProperty(name, on);
                assertEquals(true, RushOrRotProperties.competitionEnabled(), "'" + on + "'");
            }
            for (String off : new String[] {"false", "FALSE", "False"}) {
                System.setProperty(name, off);
                assertEquals(false, RushOrRotProperties.competitionEnabled(), off);
            }
        } finally {
            if (before == null) System.clearProperty(name); else System.setProperty(name, before);
        }
    }
}
