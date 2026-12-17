package dev.rushorrot.core.config;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link RulesFingerprint}: the registered fingerprint of the current rules version, as the build checks it. */
class RulesFingerprintTest {
    @Test void theDefaultRulesMatchTheFingerprintRegisteredForTheCurrentRulesVersion() throws Exception {
        var failure = RulesFingerprint.check(repository());
        assertTrue(failure.isEmpty(), failure.orElse(""));
    }

    @Test void theFingerprintSeesEveryValueAndOnlyValues() {
        var defaults = RulesConfig.defaults();
        assertEquals(RulesFingerprint.of(defaults), RulesFingerprint.of(RulesConfig.defaults()), "Deterministic");
        assertNotEquals(RulesFingerprint.of(defaults), RulesFingerprint.of(defaults.withDifficulty(
                defaults.difficulty() == Difficulty.HARD ? Difficulty.NORMAL : Difficulty.HARD)));
    }

    @Test void anUnregisteredOrChangedVersionFailsSayingWhatToDo(@TempDir Path temporary) throws Exception {
        Path sheet = temporary.resolve(RulesFingerprint.SHEET), registry = temporary.resolve(RulesFingerprint.REGISTRY);
        Files.createDirectories(sheet.getParent()); Files.createDirectories(registry.getParent());
        Files.writeString(sheet, "# 规则\n\n## 9.9.9\n\n## 0.1.0\n");
        String current = RulesFingerprint.of(RulesConfig.defaults());
        Files.writeString(registry, "0.1.0=" + current + "\n");
        var missing = RulesFingerprint.check(temporary).orElseThrow();
        assertTrue(missing.contains("规则版本 9.9.9 还没有") && missing.contains("9.9.9") && missing.contains("<新版本>=" + current), missing);
        Files.writeString(registry, "9.9.9=" + "0".repeat(64) + "\n");
        var changed = RulesFingerprint.check(temporary).orElseThrow();
        assertTrue(changed.contains("规则数值变了") && changed.contains("改回去"), changed);
        Files.writeString(registry, "9.9.9=" + current + "\n");
        assertTrue(RulesFingerprint.check(temporary).isEmpty());
    }

    private static Path repository() {
        String repository = System.getProperty("ror.repository");
        return repository != null ? Path.of(repository) : Path.of("..");
    }
}
