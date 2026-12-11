package dev.rushorrot.core.record;

import static org.junit.jupiter.api.Assertions.*;

import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class RaceTimeTest {
    @Test void anAdministratorTypesATimeAsTheRecordsWriteIt() {
        assertEquals(OptionalLong.of(3_723_000), RaceTime.parse("1:02:03"));
        assertEquals(OptionalLong.of(3_723_450), RaceTime.parse(" 1:02:03.45 "));
        assertEquals(OptionalLong.of(1_234), RaceTime.parse("0:00:01.234"));
        assertEquals("1:02:03.450", RaceTime.format(RaceTime.parse("1:02:03.45").orElseThrow()));
    }

    @Test void anythingElseIsNotATime() {
        for (var text : new String[] {"", "62:03", "1:60:00", "1:2:03", "1:02:03.4567", "-0:00:01", "1:02:03."}) {
            assertTrue(RaceTime.parse(text).isEmpty(), text);
        }
    }
}
