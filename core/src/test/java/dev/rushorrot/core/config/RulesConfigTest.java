package dev.rushorrot.core.config;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RulesConfigTest {
    @TempDir Path directory;

    @Test void defaultsFollowCurrentNativeRoleDecisionAndPhaseDurations() {
        RulesConfig rules = RulesConfig.defaults();
        assertEquals(GameMode.HARDCORE, rules.mode());
        assertEquals(Difficulty.HARD, rules.difficulty());
        assertEquals("26.3", rules.minecraftVersion());
        assertEquals("normal", rules.generationRule());
        assertEquals(15_000, rules.startCountdownMillis());
        assertEquals(90_000, rules.successCelebrationMillis());
        assertEquals(15_000, rules.failureDisplayMillis());
        assertEquals(20, rules.combatValues().get("zombie.maxHealth"));
        assertEquals(20, rules.combatValues().get("skeleton.maxHealth"));
        assertEquals(30, rules.combatValues().get("creeper.fuseTicks"));
        assertTrue(rules.combatValues().keySet().stream().noneMatch(key -> key.startsWith("zombie.summon")));
        assertNull(rules.combatValues().get("skeleton.burstCooldownMillis"), "The quiver rests by its sortie's tier");
        assertNull(rules.combatValues().get("skeleton.burstCount"), "The triple volley is retired");
        assertNull(rules.combatValues().get("skeleton.burstIntervalMillis"), "The triple volley is retired");
    }

    @Test void retiredSummonRuleKeysStillDecodeAndRoundTripFromSavedRounds() {
        var values = new java.util.TreeMap<>(RulesConfig.defaults().combatValues());
        values.put("zombie.summonCount", 2.0);
        values.put("zombie.summonCooldownMillis", 90_000.0);
        values.put("zombie.summonMinDistance", 2.0);
        values.put("zombie.summonMaxDistance", 4.0);
        values.put("skeleton.burstCount", 3.0);
        values.put("skeleton.burstIntervalMillis", 600.0);
        var saved = withCombat(values);
        assertEquals(2, saved.combatValues().get("zombie.summonCount"));
        assertEquals(90_000, saved.combatValues().get("zombie.summonCooldownMillis"));
        assertEquals(2, saved.combatValues().get("zombie.summonMinDistance"));
        assertEquals(4, saved.combatValues().get("zombie.summonMaxDistance"));
        // The triple volley's keys are retired too: still read from a saved round, dropped from pending rules.
        assertEquals(3, saved.combatValues().get("skeleton.burstCount"));
        assertEquals(600, saved.combatValues().get("skeleton.burstIntervalMillis"));
        var pending = saved.forNewRound();
        assertNull(pending.combatValues().get("skeleton.burstCount"));
        assertNull(pending.combatValues().get("skeleton.burstIntervalMillis"));
        assertEquals(saved, RulesConfig.decode(saved.encode()));
        assertEquals(saved.fingerprint(), RulesConfig.decode(saved.encode()).fingerprint());
    }

    @Test void roundsRetainIndependentImmutableSnapshotsWhenPendingConfigChanges() {
        RulesConfig original = RulesConfig.defaults();
        var pending = new RulesConfigFile(original);
        RulesConfig active = pending.snapshotForNextRound();
        String originalFingerprint = active.fingerprint();
        pending.setPending(original.withMode(GameMode.NORMAL));
        assertEquals(GameMode.HARDCORE, active.mode());
        assertEquals(originalFingerprint, active.fingerprint());
        assertEquals(GameMode.NORMAL, pending.snapshotForNextRound().mode());
        assertNotEquals(active.fingerprint(), pending.snapshotForNextRound().fingerprint());
        assertThrows(UnsupportedOperationException.class, () -> active.combatValues().put("zombie.maxHealth", 1.0));
    }

    @Test void callerMapAndInsertionOrderCannotChangeSnapshotOrFingerprint() {
        var numbers = new LinkedHashMap<String, Double>();
        numbers.put("zombie.maxHealth", 20.0);
        numbers.put("zombie.armor", 2.0);
        RulesConfig first = withCombat(numbers);
        var reverse = new LinkedHashMap<String, Double>();
        reverse.put("zombie.armor", 2.0);
        reverse.put("zombie.maxHealth", 20.0);
        RulesConfig second = withCombat(reverse);
        numbers.put("zombie.maxHealth", 99.0);
        assertEquals(20.0, first.combatValues().get("zombie.maxHealth"));
        assertEquals(first.encode(), second.encode());
        assertEquals(first.fingerprint(), second.fingerprint());
        assertTrue(first.fingerprint().matches("[0-9a-f]{64}"));
    }

    @Test void canonicalEncodingNormalizesNumberSpellingAndZero() {
        RulesConfig original = RulesConfig.defaults();
        RulesConfig read = RulesConfig.decode(original.encode().replace("combat.zombie.maxHealth=20.0", "combat.zombie.maxHealth=2.0E1")
                .replace("combat.skeleton.armor=0.0", "combat.skeleton.armor=-0.0"));
        assertEquals(original, read);
        assertEquals(original.fingerprint(), read.fingerprint());
    }

    @Test void codecRoundTripsEscapedGenerationAndRejectsAmbiguousFields() {
        RulesConfig source = rules("26.3", " \t\f生成\\配置\nseed=normal", RulesConfig.defaults().combatValues(), 30_000, 600_000, 30_000);
        assertEquals(source, RulesConfig.decode(source.encode()));
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(source.encode() + "mode=NORMAL\n"));
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(source.encode() + "modTypo=foo\n"));
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(source.encode().replace("mode=HARDCORE\n", "")));
    }

    @Test void everyLeaderboardRelevantFieldChangesFingerprint() {
        RulesConfig defaults = RulesConfig.defaults();
        var combat = new HashMap<>(defaults.combatValues());
        combat.put("zombie.maxHealth", 21.0);
        RulesConfig[] alternatives = {
                defaults.withMode(GameMode.NORMAL),
                rules("26.2", "normal", defaults.combatValues(), 30_000, 600_000, 30_000),
                defaults.withDifficulty(Difficulty.NORMAL),
                rules("26.3", "custom", defaults.combatValues(), 30_000, 600_000, 30_000),
                withCombat(combat),
                rules("26.3", "normal", defaults.combatValues(), 31_000, 600_000, 30_000),
                rules("26.3", "normal", defaults.combatValues(), 30_000, 601_000, 30_000),
                rules("26.3", "normal", defaults.combatValues(), 30_000, 600_000, 31_000)
        };
        for (RulesConfig alternative : alternatives) assertNotEquals(defaults.fingerprint(), alternative.fingerprint());
    }

    @Test void unsupportedVersionAndSchemaCannotSilentlyUseCurrentRules() {
        for (String version : new String[] {"", " ", "1.21.1", "26.1", "26.3.1", " 26.3"}) {
            assertThrows(IllegalArgumentException.class, () -> rules(version, "normal", Map.of("health", 20.0), 30_000, 600_000, 30_000));
        }
        for (String version : new String[] {"26.1.2", "26.2", "26.3"}) {
            assertDoesNotThrow(() -> rules(version, "normal", Map.of("health", 20.0), 30_000, 600_000, 30_000));
        }
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(RulesConfig.defaults().encode().replace("schemaVersion=2", "schemaVersion=3")));
        // The retired voting rule (schema 1) is no longer readable.
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(RulesConfig.defaults().encode().replace("schemaVersion=2", "schemaVersion=1")));
        assertThrows(IllegalArgumentException.class, () -> new RulesConfig(1, GameMode.HARDCORE, "26.3", RulesConfig.defaults().difficulty(),
                "normal", RulesConfig.defaults().combatValues(), 30_000, 600_000, 30_000));
    }

    @Test void invalidCombatAndTimersAreRejectedBeforeApplication() {
        for (double invalid : new double[] {Double.NaN, Double.POSITIVE_INFINITY, -1}) {
            assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of("zombie.maxHealth", invalid)));
        }
        assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of("zombie.maxHealth", 0.0)));
        assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of("health", 0.0)));
        assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of("zombie.summonCount", 1.5)));
        assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of("zombie.summonMinDistance", 4.0, "zombie.summonMaxDistance", 2.0)));
        assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of("zombie.summonCooldownMillis", 0.0)));
        assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of("bad\nkey", 20.0)));
        assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of()));
        for (long invalid : new long[] {-1, 0, Long.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> rules("26.3", "normal", Map.of("health", 20.0), invalid, 600_000, 30_000));
            assertThrows(IllegalArgumentException.class, () -> rules("26.3", "normal", Map.of("health", 20.0), 30_000, invalid, 30_000));
            assertThrows(IllegalArgumentException.class, () -> rules("26.3", "normal", Map.of("health", 20.0), 30_000, 600_000, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> rules("26.3", " ", Map.of("health", 20.0), 30_000, 600_000, 30_000));
        assertThrows(IllegalArgumentException.class, () -> rules("26.3", "bad\uD800", Map.of("health", 20.0), 30_000, 600_000, 30_000));
    }

    @Test void looseTotemExpiryDefaultsArriveWithTheEconomyAndStayWithinTheBounds() {
        var rules = RulesConfig.defaults();
        assertEquals(900_000, rules.combatValues().get(dev.rushorrot.core.round.TotemExpiry.EXPIRE_KEY));
        assertEquals(128, rules.combatValues().get(dev.rushorrot.core.round.TotemExpiry.RADIUS_KEY));
        assertEquals(300_000, rules.combatValues().get(dev.rushorrot.core.round.TotemExpiry.EXTEND_MAX_KEY));
        assertEquals(900_000_000_000L, dev.rushorrot.core.round.TotemExpiry.expireNanos(rules));
        assertEquals(128, dev.rushorrot.core.round.TotemExpiry.attendRadius(rules));
        assertEquals(300_000_000_000L, dev.rushorrot.core.round.TotemExpiry.extendMaxNanos(rules));
        assertTrue(rules.combatValues().size() <= 256, "Every default still fits the rules' bound: " + rules.combatValues().size());
        assertSame(rules, rules.withEconomyDefaults(), "Current rules already carry them");
        // Pending rules stored before the keys gain them once, keeping an operator's value.
        var values = new java.util.TreeMap<>(rules.combatValues());
        values.remove(dev.rushorrot.core.round.TotemExpiry.EXPIRE_KEY);
        values.remove(dev.rushorrot.core.round.TotemExpiry.RADIUS_KEY);
        values.put(dev.rushorrot.core.round.TotemExpiry.EXTEND_MAX_KEY, 60_000.0);
        var stored = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), values, rules.startCountdownMillis(), rules.successCelebrationMillis(), rules.failureDisplayMillis());
        var upgraded = stored.withEconomyDefaults();
        assertEquals(900_000, upgraded.combatValues().get(dev.rushorrot.core.round.TotemExpiry.EXPIRE_KEY));
        assertEquals(128, upgraded.combatValues().get(dev.rushorrot.core.round.TotemExpiry.RADIUS_KEY));
        assertEquals(60_000, upgraded.combatValues().get(dev.rushorrot.core.round.TotemExpiry.EXTEND_MAX_KEY));
        // A round stored before the keys reads the defaults.
        assertEquals(128, dev.rushorrot.core.round.TotemExpiry.attendRadius(stored));
        assertEquals(900_000_000_000L, dev.rushorrot.core.round.TotemExpiry.expireNanos(stored));
        for (double invalid : new double[] {0, -1, 1.5, 30_000_001}) {
            assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of(dev.rushorrot.core.round.TotemExpiry.RADIUS_KEY, invalid)));
        }
        assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of(dev.rushorrot.core.round.TotemExpiry.EXPIRE_KEY, 0.0)));
        assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of(dev.rushorrot.core.round.TotemExpiry.EXTEND_MAX_KEY, 1.5)));
    }

    @Test void endPortalRevealDelayArrivesWithTheDefaultsAndMustBeAPositiveWholeMillisecondCount() {
        var rules = RulesConfig.defaults();
        assertEquals(60_000, rules.combatValues().get(dev.rushorrot.core.round.EndPortalReveal.KEY));
        assertEquals(60_000_000_000L, dev.rushorrot.core.round.EndPortalReveal.delayNanos(rules));
        assertSame(rules, rules.withEconomyDefaults(), "Current rules already carry it");
        // Pending rules stored before the key gain it once; a round stored before it reads the default.
        var values = new java.util.TreeMap<>(rules.combatValues());
        values.remove(dev.rushorrot.core.round.EndPortalReveal.KEY);
        var stored = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), values, rules.startCountdownMillis(), rules.successCelebrationMillis(), rules.failureDisplayMillis());
        assertEquals(60_000_000_000L, dev.rushorrot.core.round.EndPortalReveal.delayNanos(stored));
        assertEquals(60_000, stored.withEconomyDefaults().combatValues().get(dev.rushorrot.core.round.EndPortalReveal.KEY));
        values.put(dev.rushorrot.core.round.EndPortalReveal.KEY, 30_000.0);
        var tuned = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), values, rules.startCountdownMillis(), rules.successCelebrationMillis(), rules.failureDisplayMillis());
        assertEquals(30_000, tuned.withEconomyDefaults().combatValues().get(dev.rushorrot.core.round.EndPortalReveal.KEY),
                "An operator's value is kept");
        for (double invalid : new double[] {0, 1.5}) {
            assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of(dev.rushorrot.core.round.EndPortalReveal.KEY, invalid)));
        }
    }

    @Test void revisionThirteenShortensAStartCountdownStillOnTheOldDefaultToFifteenSeconds() {
        var rules = RulesConfig.defaults();
        var values = new java.util.TreeMap<>(rules.combatValues());
        values.put(RulesConfig.DEFAULTS_REVISION_KEY, 12.0);
        var stored = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), values, 30_000, rules.successCelebrationMillis(), rules.failureDisplayMillis());
        var next = stored.forNewRound();
        assertEquals(15_000, next.startCountdownMillis());
        assertEquals(rules.combatValues().get(RulesConfig.DEFAULTS_REVISION_KEY), next.combatValues().get(RulesConfig.DEFAULTS_REVISION_KEY));
        assertEquals(15_000, RulesConfig.decode(next.encode()).forNewRound().startCountdownMillis(), "Migrated once, then stored");

        // An operator's own countdown is kept, before and after the revision.
        var operator = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), values, 45_000, rules.successCelebrationMillis(), rules.failureDisplayMillis());
        assertEquals(45_000, operator.forNewRound().startCountdownMillis());
        var current = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), rules.combatValues(), 30_000, rules.successCelebrationMillis(), rules.failureDisplayMillis());
        assertEquals(30_000, current.forNewRound().startCountdownMillis(), "Thirty seconds set after the revision is the operator's");

        // Rules stored before revisions were recorded replay this step too.
        values.remove(RulesConfig.DEFAULTS_REVISION_KEY);
        var legacy = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), values, 30_000, rules.successCelebrationMillis(), rules.failureDisplayMillis());
        assertEquals(15_000, legacy.forNewRound().startCountdownMillis());
    }

    @Test void revisionSixteenShortensAFailureScreenStillOnTheOldDefaultToFifteenSeconds() {
        var rules = RulesConfig.defaults();
        var values = new java.util.TreeMap<>(rules.combatValues());
        values.put(RulesConfig.DEFAULTS_REVISION_KEY, 15.0);
        var stored = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), values, rules.startCountdownMillis(), rules.successCelebrationMillis(), 30_000);
        var next = stored.forNewRound();
        assertEquals(15_000, next.failureDisplayMillis());
        assertEquals(15_000, RulesConfig.decode(next.encode()).forNewRound().failureDisplayMillis(), "Migrated once, then stored");

        // An operator's own duration is kept, before and after the revision.
        var operator = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), values, rules.startCountdownMillis(), rules.successCelebrationMillis(), 45_000);
        assertEquals(45_000, operator.forNewRound().failureDisplayMillis());
        var current = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), rules.combatValues(), rules.startCountdownMillis(), rules.successCelebrationMillis(), 30_000);
        assertEquals(30_000, current.forNewRound().failureDisplayMillis(), "Thirty seconds set after the revision is the operator's");
    }

    @Test void fileReloadOnlyAppliesValidatedNextRoundRules() throws IOException {
        RulesConfig active = RulesConfig.defaults();
        var pending = new RulesConfigFile(active);
        Path file = directory.resolve("rules.properties");
        Files.writeString(file, active.withMode(GameMode.NORMAL).encode());
        pending.reload(file);
        assertEquals(GameMode.NORMAL, pending.snapshotForNextRound().mode());
        assertEquals(GameMode.HARDCORE, active.mode());
        String validFingerprint = pending.snapshotForNextRound().fingerprint();
        Files.writeString(file, active.encode().replace("failureDisplayMillis=15000", "failureDisplayMillis=NaN"));
        assertThrows(IOException.class, () -> pending.reload(file));
        assertEquals(validFingerprint, pending.snapshotForNextRound().fingerprint());
    }

    private static RulesConfig withCombat(Map<String, Double> combat) {
        return rules("26.3", "normal", combat, 30_000, 600_000, 30_000);
    }

    private static RulesConfig rules(String version, String generation, Map<String, Double> combat,
            long countdown, long celebration, long failure) {
        return new RulesConfig(RulesConfig.CURRENT_SCHEMA_VERSION, GameMode.HARDCORE, version, Difficulty.HARD, generation, combat,
                countdown, celebration, failure);
    }
}
