package dev.rushorrot.core.record;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ModVersionsTest {
    @Test void theReleaseDropsOnlyTheBuildMetadata() {
        assertEquals("0.1.0-alpha", ModVersions.release("0.1.0-alpha+mc26.3"));
        assertEquals("0.2.0", ModVersions.release("0.2.0"));
        assertEquals("0.2.0", ModVersions.release("0.2.0+mc26.3+extra"), "Everything from the first +");
        assertEquals("", ModVersions.release("+mc26.3"));
    }
}
