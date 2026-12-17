package dev.rushorrot.core.config;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * The guard of docs/plan/赛季与版本升级.md, section 6.3: a season changes when the rules version (the newest section of
 * the public rules sheet) changes, so the default rules' values must not change under the same version. Every rules
 * version is registered in {@code rules-fingerprints.properties} with the fingerprint of {@link RulesConfig#defaults()}
 * it shipped. This only sees values; a change of game logic still needs its new section by review.
 */
class RulesFingerprintTest {
    private static final String SHEET = "docs/规则公示/规则与数值说明.md";
    private static final String CHANGED = "规则数值变了，请在规则与数值说明.md 顶部加新版本小节，并在 rules-fingerprints.properties 登记新指纹";

    @Test void theDefaultRulesMatchTheFingerprintRegisteredForTheCurrentRulesVersion() throws Exception {
        String version = rulesVersion();
        var registered = new Properties();
        try (var stream = getClass().getResourceAsStream("/rules-fingerprints.properties")) {
            assertNotNull(stream, "rules-fingerprints.properties is missing");
            registered.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        String fingerprint = fingerprint(RulesConfig.defaults());
        assertTrue(registered.containsKey(version),
                "规则版本 " + version + " 还没有登记指纹（当前指纹 " + fingerprint + "）。" + CHANGED);
        assertEquals(registered.getProperty(version), fingerprint, CHANGED + "（规则版本 " + version + "）");
    }

    @Test void theFingerprintSeesEveryValueAndOnlyValues() {
        var defaults = RulesConfig.defaults();
        assertEquals(fingerprint(defaults), fingerprint(RulesConfig.defaults()), "Deterministic");
        assertNotEquals(fingerprint(defaults), fingerprint(defaults.withDifficulty(
                defaults.difficulty() == Difficulty.HARD ? Difficulty.NORMAL : Difficulty.HARD)));
    }

    /** SHA-256 over every field, written out in one canonical form: combat values by key, each as its exact bits. */
    static String fingerprint(RulesConfig rules) {
        var text = new StringBuilder();
        text.append("minecraftVersion=").append(rules.minecraftVersion()).append('\n');
        text.append("difficulty=").append(rules.difficulty().name()).append('\n');
        text.append("generationRule=").append(rules.generationRule().length()).append(':').append(rules.generationRule()).append('\n');
        new java.util.TreeMap<>(rules.combatValues()).forEach((key, value) ->
                text.append("combat.").append(key).append('=').append(Long.toHexString(Double.doubleToLongBits(value))).append('\n'));
        text.append("startCountdownMillis=").append(rules.startCountdownMillis()).append('\n');
        text.append("successCelebrationMillis=").append(rules.successCelebrationMillis()).append('\n');
        text.append("failureDisplayMillis=").append(rules.failureDisplayMillis()).append('\n');
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    /** The title of the sheet's first "## " section, as the platform build reads it. */
    private static String rulesVersion() throws IOException {
        String repository = System.getProperty("ror.repository");
        Path sheet = repository != null ? Path.of(repository).resolve(SHEET) : Path.of("..").resolve(SHEET);
        for (String line : Files.readAllLines(sheet, StandardCharsets.UTF_8)) {
            if (line.startsWith("## ")) return line.substring(3).trim();
        }
        return fail(SHEET + " 没有“## ”版本小节");
    }
}
