package dev.rushorrot.core.config;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class RulesConfigTest {
    @Test void defaultsFollowCurrentNativeRoleDecisionAndPhaseDurations() {
        RulesConfig rules = RulesConfig.defaults();
        assertEquals(Difficulty.HARD, rules.difficulty());
        assertEquals("26.3", rules.minecraftVersion());
        assertEquals("normal", rules.generationRule());
        assertEquals(15_000, rules.startCountdownMillis());
        assertEquals(90_000, rules.successCelebrationMillis());
        assertEquals(15_000, rules.failureDisplayMillis());
        assertEquals(20, rules.value("zombie.maxHealth"));
        assertEquals(20, rules.value("skeleton.maxHealth"));
        assertEquals(30, rules.intValue("creeper.fuseTicks"));
        assertEquals(180_000, rules.longValue("round.reconnectMillis"));
        assertFalse(rules.combatValues().containsKey("skeleton.burstCooldownMillis"), "The quiver rests by its sortie's tier");
        assertFalse(rules.combatValues().containsKey("defaults.revision"), "Rules carry no migration revision");
    }

    @Test void valueRefusesAKeyTheRulesDoNotHave() {
        var rules = RulesConfig.defaults();
        var missing = assertThrows(IllegalArgumentException.class, () -> rules.value("coin.starter"));
        assertTrue(missing.getMessage().contains("coin.starter"), missing.getMessage());
    }

    @Test void withReplacesExistingValuesOnlyAndKeepsTheKeySet() {
        var rules = RulesConfig.defaults();
        var tuned = rules.with("zombie.maxHealth", 30.0);
        assertEquals(30, tuned.value("zombie.maxHealth"));
        assertEquals(20, rules.value("zombie.maxHealth"), "The original is untouched");
        assertEquals(rules.combatValues().keySet(), tuned.combatValues().keySet());
        var both = rules.with(Map.of("zombie.maxHealth", 30.0, "zombie.armor", 4.0));
        assertEquals(4, both.value("zombie.armor"));
        assertThrows(IllegalArgumentException.class, () -> rules.with("zombie.unknown", 1.0));
        assertThrows(IllegalArgumentException.class, () -> rules.with("zombie.maxHealth", 0.0), "Overrides are validated");
    }

    @Test void aMissingOrExtraKeyIsRefusedWhenBuiltAndWhenDecoded() {
        var defaults = RulesConfig.defaults();
        var missing = new TreeMap<>(defaults.combatValues());
        missing.remove("zombie.armor");
        var lacking = assertThrows(IllegalArgumentException.class, () -> withCombat(missing));
        assertTrue(lacking.getMessage().contains("zombie.armor"), lacking.getMessage());
        var extra = new TreeMap<>(defaults.combatValues());
        extra.put("zombie.extra", 1.0);
        var surplus = assertThrows(IllegalArgumentException.class, () -> withCombat(extra));
        assertTrue(surplus.getMessage().contains("zombie.extra"), surplus.getMessage());

        String encoded = defaults.encode();
        assertEquals(defaults, RulesConfig.decode(encoded));
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(encoded.replace("combat.zombie.armor=2.0\n", "")));
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(encoded + "combat.zombie.extra=1.0\n"));
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(encoded + "combat.defaults.revision=20.0\n"));
    }

    @Test void roundsRetainIndependentImmutableSnapshots() {
        RulesConfig active = RulesConfig.defaults();
        String originalFingerprint = active.fingerprint();
        RulesConfig next = active.withDifficulty(Difficulty.NORMAL);
        assertEquals(Difficulty.HARD, active.difficulty());
        assertEquals(originalFingerprint, active.fingerprint());
        assertEquals(Difficulty.NORMAL, next.difficulty());
        assertNotEquals(active.fingerprint(), next.fingerprint());
        assertThrows(UnsupportedOperationException.class, () -> active.combatValues().put("zombie.maxHealth", 1.0));
    }

    @Test void callerMapAndInsertionOrderCannotChangeSnapshotOrFingerprint() {
        var numbers = new LinkedHashMap<String, Double>(RulesConfig.defaults().combatValues());
        RulesConfig first = withCombat(numbers);
        var reverse = new LinkedHashMap<String, Double>();
        new java.util.ArrayList<>(numbers.keySet()).reversed().forEach(key -> reverse.put(key, numbers.get(key)));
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
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(source.encode() + "difficulty=NORMAL\n"));
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(source.encode() + "modTypo=foo\n"));
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(source.encode().replace("difficulty=HARD\n", "")));
        // Rules no longer carry a game mode or a schema version: either key is unknown.
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(source.encode() + "mode=HARDCORE\n"));
        assertThrows(IllegalArgumentException.class, () -> RulesConfig.decode(source.encode() + "schemaVersion=2\n"));
    }

    /**
     * Each variant departs from the defaults in exactly one field (every rule key counts as one), so a field the
     * fingerprint failed to encode shows up as an unchanged fingerprint. The Minecraft version is the one field left
     * out: only the current one is accepted.
     */
    @Test void everyLeaderboardRelevantFieldChangesFingerprint() {
        RulesConfig d = RulesConfig.defaults();
        var variants = new java.util.LinkedHashMap<String, RulesConfig>();
        variants.put("difficulty", d.withDifficulty(Difficulty.NORMAL));
        variants.put("generationRule", new RulesConfig(d.minecraftVersion(), d.difficulty(), d.generationRule() + "-custom",
                d.combatValues(), d.startCountdownMillis(), d.successCelebrationMillis(), d.failureDisplayMillis()));
        variants.put("startCountdownMillis", new RulesConfig(d.minecraftVersion(), d.difficulty(), d.generationRule(),
                d.combatValues(), d.startCountdownMillis() + 1_000, d.successCelebrationMillis(), d.failureDisplayMillis()));
        variants.put("successCelebrationMillis", new RulesConfig(d.minecraftVersion(), d.difficulty(), d.generationRule(),
                d.combatValues(), d.startCountdownMillis(), d.successCelebrationMillis() + 1_000, d.failureDisplayMillis()));
        variants.put("failureDisplayMillis", new RulesConfig(d.minecraftVersion(), d.difficulty(), d.generationRule(),
                d.combatValues(), d.startCountdownMillis(), d.successCelebrationMillis(), d.failureDisplayMillis() + 1_000));
        var fixed = new java.util.TreeSet<String>();
        d.combatValues().forEach((key, value) -> {
            var variant = departure(d, key, value);
            if (variant == null) fixed.add(key); else variants.put(key, variant);
        });
        assertEquals(new java.util.TreeSet<>(FIXED_KEYS), fixed, "只有这些规则键的默认值是唯一合法取值，无法单独偏离");
        variants.forEach((field, variant) -> {
            assertNotEquals(d, variant, field + " 的变体必须真的偏离默认值");
            assertNotEquals(d.fingerprint(), variant.fingerprint(), "规则指纹没有编码 " + field);
        });
    }

    /**
     * The defaults with only {@code key} changed, to the first nearby value its validation accepts; null when none is. A shared price
     * ladder's base price or cap is one setting held by each of its members, so they change together.
     */
    private static RulesConfig departure(RulesConfig defaults, String key, double value) {
        var group = new java.util.TreeSet<String>(java.util.Set.of(key));
        for (var offer : dev.rushorrot.core.round.ShopOffer.values()) {
            if (offer.ladder().size() < 2) continue;
            if (offer.priceKey().equals(key)) offer.ladder().forEach(member -> group.add(member.priceKey()));
            if (offer.capped() && offer.capKey().equals(key)) offer.ladder().forEach(member -> group.add(member.capKey()));
        }
        for (double candidate : new double[] {value + 1, value - 1, value * 2, value / 2, value + 0.01, value - 0.01}) {
            if (candidate == value) continue;
            var overrides = new HashMap<String, Double>();
            group.forEach(member -> overrides.put(member, candidate));
            try { return defaults.with(overrides); } catch (IllegalArgumentException rejected) { /* try the next */ }
        }
        return null;
    }

    /**
     * Keys whose validation admits their default alone (revival supplies delivered once per life may only be bought
     * once): no other rules can differ there.
     */
    private static final java.util.Set<String> FIXED_KEYS = java.util.Set.of(
            "coin.limit.bonusChest", "coin.limit.ironBucket", "coin.limit.ironPickaxe", "coin.limit.shield");

    @Test void unsupportedVersionCannotSilentlyUseCurrentRules() {
        var combat = RulesConfig.defaults().combatValues();
        for (String version : new String[] {"", " ", "1.21.1", "26.1", "26.1.2", "26.2", "26.3.1", " 26.3"}) {
            assertThrows(IllegalArgumentException.class, () -> rules(version, "normal", combat, 30_000, 600_000, 30_000));
        }
        assertDoesNotThrow(() -> rules("26.3", "normal", combat, 30_000, 600_000, 30_000));
    }

    @Test void invalidCombatAndTimersAreRejectedBeforeApplication() {
        var defaults = RulesConfig.defaults();
        for (double invalid : new double[] {Double.NaN, Double.POSITIVE_INFINITY, -1}) {
            assertThrows(IllegalArgumentException.class, () -> defaults.with("zombie.maxHealth", invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> defaults.with("zombie.maxHealth", 0.0));
        assertThrows(IllegalArgumentException.class, () -> defaults.with("creeper.fuseTicks", 1.5));
        assertThrows(IllegalArgumentException.class, () -> defaults.with("monster.deployCooldownMillis", 0.0));
        var nullValue = new HashMap<>(defaults.combatValues());
        nullValue.put("zombie.maxHealth", null);
        assertThrows(IllegalArgumentException.class, () -> withCombat(nullValue));
        assertThrows(IllegalArgumentException.class, () -> withCombat(Map.of()));
        var combat = defaults.combatValues();
        for (long invalid : new long[] {-1, 0, Long.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> rules("26.3", "normal", combat, invalid, 600_000, 30_000));
            assertThrows(IllegalArgumentException.class, () -> rules("26.3", "normal", combat, 30_000, invalid, 30_000));
            assertThrows(IllegalArgumentException.class, () -> rules("26.3", "normal", combat, 30_000, 600_000, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> rules("26.3", " ", combat, 30_000, 600_000, 30_000));
        assertThrows(IllegalArgumentException.class, () -> rules("26.3", "bad\uD800", combat, 30_000, 600_000, 30_000));
    }

    @Test void looseTotemExpiryDefaultsStayWithinTheBounds() {
        var rules = RulesConfig.defaults();
        assertEquals(900_000, rules.value(dev.rushorrot.core.round.TotemExpiry.EXPIRE_KEY));
        assertEquals(128, rules.value(dev.rushorrot.core.round.TotemExpiry.RADIUS_KEY));
        assertEquals(300_000, rules.value(dev.rushorrot.core.round.TotemExpiry.EXTEND_MAX_KEY));
        assertEquals(900_000_000_000L, dev.rushorrot.core.round.TotemExpiry.expireNanos(rules));
        assertEquals(128, dev.rushorrot.core.round.TotemExpiry.attendRadius(rules));
        assertEquals(300_000_000_000L, dev.rushorrot.core.round.TotemExpiry.extendMaxNanos(rules));
        for (double invalid : new double[] {0, -1, 1.5, 30_000_001}) {
            assertThrows(IllegalArgumentException.class, () -> rules.with(dev.rushorrot.core.round.TotemExpiry.RADIUS_KEY, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> rules.with(dev.rushorrot.core.round.TotemExpiry.EXPIRE_KEY, 0.0));
        assertThrows(IllegalArgumentException.class, () -> rules.with(dev.rushorrot.core.round.TotemExpiry.EXTEND_MAX_KEY, 1.5));
    }

    @Test void endPortalRevealDelayMustBeAPositiveWholeMillisecondCount() {
        var rules = RulesConfig.defaults();
        assertEquals(60_000, rules.value(dev.rushorrot.core.round.EndPortalReveal.KEY));
        assertEquals(60_000_000_000L, dev.rushorrot.core.round.EndPortalReveal.delayNanos(rules));
        assertEquals(30_000_000_000L, dev.rushorrot.core.round.EndPortalReveal.delayNanos(
                rules.with(dev.rushorrot.core.round.EndPortalReveal.KEY, 30_000.0)));
        for (double invalid : new double[] {0, 1.5}) {
            assertThrows(IllegalArgumentException.class, () -> rules.with(dev.rushorrot.core.round.EndPortalReveal.KEY, invalid));
        }
    }

    private static RulesConfig withCombat(Map<String, Double> combat) {
        return rules("26.3", "normal", combat, 30_000, 600_000, 30_000);
    }

    private static RulesConfig rules(String version, String generation, Map<String, Double> combat,
            long countdown, long celebration, long failure) {
        return new RulesConfig(version, Difficulty.HARD, generation, combat,
                countdown, celebration, failure);
    }
}
