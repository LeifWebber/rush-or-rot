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

    @Test void aMissingOrExtraKeyIsRefused() {
        var defaults = RulesConfig.defaults();
        var missing = new TreeMap<>(defaults.combatValues());
        missing.remove("zombie.armor");
        var lacking = assertThrows(IllegalArgumentException.class, () -> withCombat(missing));
        assertTrue(lacking.getMessage().contains("zombie.armor"), lacking.getMessage());
        var extra = new TreeMap<>(defaults.combatValues());
        extra.put("zombie.extra", 1.0);
        var surplus = assertThrows(IllegalArgumentException.class, () -> withCombat(extra));
        assertTrue(surplus.getMessage().contains("zombie.extra"), surplus.getMessage());
    }

    @Test void roundsRetainIndependentImmutableSnapshots() {
        RulesConfig active = RulesConfig.defaults();
        RulesConfig next = active.withDifficulty(Difficulty.NORMAL);
        assertEquals(Difficulty.HARD, active.difficulty());
        assertEquals(RulesConfig.defaults(), active);
        assertEquals(Difficulty.NORMAL, next.difficulty());
        assertNotEquals(active, next);
        assertEquals(active.combatValues(), next.combatValues());
        assertThrows(UnsupportedOperationException.class, () -> active.combatValues().put("zombie.maxHealth", 1.0));
    }

    @Test void callerMapAndInsertionOrderCannotChangeTheRules() {
        var numbers = new LinkedHashMap<String, Double>(RulesConfig.defaults().combatValues());
        RulesConfig first = withCombat(numbers);
        var reverse = new LinkedHashMap<String, Double>();
        new java.util.ArrayList<>(numbers.keySet()).reversed().forEach(key -> reverse.put(key, numbers.get(key)));
        RulesConfig second = withCombat(reverse);
        numbers.put("zombie.maxHealth", 99.0);
        assertEquals(20.0, first.combatValues().get("zombie.maxHealth"));
        assertEquals(first, second);
        assertEquals(first.displayText(), second.displayText());
    }

    @Test void negativeZeroIsTheSameValueAsZero() {
        RulesConfig original = RulesConfig.defaults();
        assertEquals(original, original.with("skeleton.armor", -0.0));
    }

    @Test void aCelebrationLongerThanTheCapIsRefusedNotShortened() {
        var combat = RulesConfig.defaults().combatValues();
        assertEquals(RulesConfig.MAX_SUCCESS_CELEBRATION_MILLIS, rules("26.3", "normal", combat, 30_000,
                RulesConfig.MAX_SUCCESS_CELEBRATION_MILLIS, 30_000).successCelebrationMillis());
        var refused = assertThrows(IllegalArgumentException.class, () -> rules("26.3", "normal", combat, 30_000,
                RulesConfig.MAX_SUCCESS_CELEBRATION_MILLIS + 1, 30_000));
        assertTrue(refused.getMessage().contains("通关庆祝"), refused.getMessage());
    }

    @Test void unsupportedVersionCannotSilentlyUseCurrentRules() {
        var combat = RulesConfig.defaults().combatValues();
        for (String version : new String[] {"", " ", "1.21.1", "26.1", "26.1.2", "26.2", "26.3.1", " 26.3"}) {
            assertThrows(IllegalArgumentException.class, () -> rules(version, "normal", combat, 30_000, 90_000, 30_000));
        }
        assertDoesNotThrow(() -> rules("26.3", "normal", combat, 30_000, 90_000, 30_000));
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
            assertThrows(IllegalArgumentException.class, () -> rules("26.3", "normal", combat, invalid, 90_000, 30_000));
            assertThrows(IllegalArgumentException.class, () -> rules("26.3", "normal", combat, 30_000, invalid, 30_000));
            assertThrows(IllegalArgumentException.class, () -> rules("26.3", "normal", combat, 30_000, 90_000, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> rules("26.3", " ", combat, 30_000, 90_000, 30_000));
        assertThrows(IllegalArgumentException.class, () -> rules("26.3", "bad\uD800", combat, 30_000, 90_000, 30_000));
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

    @Test void fortressRevealDelayMustBeAPositiveWholeSecondCount() {
        var rules = RulesConfig.defaults();
        assertEquals(180, rules.value(dev.rushorrot.core.round.FortressReveal.KEY));
        assertEquals(180_000_000_000L, dev.rushorrot.core.round.FortressReveal.revealNanos(rules));
        assertEquals(1, dev.rushorrot.core.round.FortressReveal.revealSeconds(rules.with(dev.rushorrot.core.round.FortressReveal.KEY, 1.0)));
        for (double invalid : new double[] {0, -5, 1.5, dev.rushorrot.core.round.FortressReveal.MAX_SECONDS + 1}) {
            assertThrows(IllegalArgumentException.class, () -> rules.with(dev.rushorrot.core.round.FortressReveal.KEY, invalid));
        }
    }

    @Test void emeraldDefaultsAndTheirChecks() {
        var rules = RulesConfig.defaults();
        assertEquals(java.util.List.of(28, 60, 88, 108, 128), java.util.stream.IntStream.rangeClosed(1, 5)
                .mapToObj(star -> dev.rushorrot.core.round.Emeralds.starter(rules, star)).toList());
        assertEquals(200, dev.rushorrot.core.round.TotemTrade.spendThreshold(rules));
        assertFalse(rules.combatValues().containsKey("emerald.totemThreshold"), "The totem trade no longer asks for emeralds");
        for (double invalid : new double[] {0, 1.5}) {
            assertThrows(IllegalArgumentException.class, () -> rules.with(dev.rushorrot.core.round.TotemTrade.SPEND_KEY, invalid));
        }
        for (var offer : dev.rushorrot.core.round.ShopOffer.values()) {
            String family = offer.revival() ? "emerald." : "coin.";
            assertTrue(offer.priceKey().startsWith(family + "price.") && offer.limitKey().startsWith(family + "limit."), offer.priceKey());
            assertTrue(rules.combatValues().containsKey(offer.priceKey()) && rules.combatValues().containsKey(offer.limitKey()));
        }
        assertEquals(28, rules.intValue("emerald.price.bonusChest"), "docs/plan/复生补给解锁与商人对话.md 1.2");
        assertThrows(IllegalArgumentException.class, () -> rules.with("emerald.limit.ironChestplate", 2.0), "Armour is delivered once");
        assertThrows(IllegalArgumentException.class, () -> rules.with("emerald.limit.strongholdCompass", 2.0), "So is the compass");
        assertDoesNotThrow(() -> rules.with("emerald.limit.bed", 4.0), "Beds are handed out one per purchase");
        assertFalse(rules.combatValues().containsKey("coin.price.bonusChest"), "The coin keys of revival supplies are gone");
        assertTrue(rules.combatValues().keySet().stream().noneMatch(key -> key.startsWith("coin.head")));

        var missing = new TreeMap<>(rules.combatValues());
        missing.remove("emerald.starter.star3");
        assertThrows(IllegalArgumentException.class, () -> withCombat(missing), "Every emerald key must be present");
        for (var key : java.util.List.of("emerald.starter.star1", "emerald.price.bread", "emerald.limit.bread")) {
            assertThrows(IllegalArgumentException.class, () -> rules.with(key, 0.0), key + " must be positive");
            assertThrows(IllegalArgumentException.class, () -> rules.with(key, 1.5), key + " must be whole");
        }
        assertThrows(IllegalArgumentException.class, () -> rules.with("emerald.starter.star3", 110.0),
                "Emeralds granted at death never fall with more stars");
        assertDoesNotThrow(() -> rules.with("emerald.starter.star3", 108.0));
        assertEquals(java.util.List.of(8, 32, 52, 68, 80), java.util.stream.IntStream.rangeClosed(1, 5)
                .mapToObj(star -> dev.rushorrot.core.round.Emeralds.refit(rules, star)).toList());
        assertThrows(IllegalArgumentException.class, () -> rules.with("emerald.refit.star3", 70.0),
                "The holder's extra emeralds never fall with more stars");
        assertDoesNotThrow(() -> rules.with("emerald.refit.star3", 68.0));
        assertThrows(IllegalArgumentException.class, () -> rules.with("emerald.price.shield", 129.0),
                "A trade's two payment slots hold at most two stacks of emeralds");
        assertEquals(1, rules.with(dev.rushorrot.core.round.TotemTrade.SPEND_KEY, 1.0).intValue(dev.rushorrot.core.round.TotemTrade.SPEND_KEY));
    }

    private static RulesConfig withCombat(Map<String, Double> combat) {
        return rules("26.3", "normal", combat, 30_000, 90_000, 30_000);
    }

    private static RulesConfig rules(String version, String generation, Map<String, Double> combat,
            long countdown, long celebration, long failure) {
        return new RulesConfig(version, Difficulty.HARD, generation, combat,
                countdown, celebration, failure);
    }
}
