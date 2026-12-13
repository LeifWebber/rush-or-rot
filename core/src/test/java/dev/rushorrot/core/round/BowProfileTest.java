package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;
import org.junit.jupiter.api.Test;

class BowProfileTest {
    @Test
    void baseBowShootsLikeANativeSkeleton() {
        var bow = BowProfile.base(20, 40, 2);
        assertEquals(20, bow.fullDrawTicks());
        assertEquals(40, bow.restTicks());
        assertEquals(1.6, bow.velocity());
        assertEquals(1.6f, (float) bow.velocity());
        assertEquals(6, bow.spread());
    }

    @Test
    void spreadNarrowsWithDifficulty() {
        assertEquals(14, BowProfile.base(20, 20, 0).spread());
        assertEquals(10, BowProfile.base(20, 20, 1).spread());
        assertEquals(6, BowProfile.base(20, 20, 2).spread());
        assertEquals(2, BowProfile.base(20, 20, 3).spread());
    }

    @Test
    void releaseLoosesOnlyOnceFullyDrawn() {
        var bow = BowProfile.base(20, 20, 3);
        assertFalse(bow.fullyDrawn(0));
        assertFalse(bow.fullyDrawn(19));
        assertTrue(bow.fullyDrawn(20));
        assertTrue(bow.fullyDrawn(21));
    }

    @Test
    void aSneakingClickAsksForAReserveArrowHoweverFarTheBowGot() {
        // Every direction at the top against five stars, sneaking with the held breath: fully drawn within two ticks.
        var bow = new BowArms(5, 5, 5).profile(20, 0, 2, 5);
        double twoTicks = bow.charge(2, 2 * (bow.chargeRate(true) - 1));
        assertTrue(bow.fullyDrawn(twoTicks), "Two sneaking ticks already draw it fully: " + twoTicks);
        assertTrue(bow.asksReserve(2, twoTicks), "A click is a click, fully drawn or not");
        assertTrue(bow.asksReserve(BowProfile.CLICK_TICKS, bow.maxCharge()), "Up to " + BowProfile.CLICK_TICKS + " ticks is a click");
        assertFalse(bow.asksReserve(BowProfile.CLICK_TICKS + 1, bow.fullDrawTicks()), "Held longer and fully drawn, it is the ordinary arrow");
        assertTrue(bow.asksReserve(BowProfile.CLICK_TICKS + 1, bow.fullDrawTicks() - 1), "Held longer but short of the full draw, it asks for one");
    }

    @Test
    void powerFollowsThePlayersBowCurve() {
        var bow = BowProfile.base(20, 20, 3);
        assertFalse(bow.looses(2), "Two ticks are too weak to loose an arrow");
        assertTrue(bow.looses(3), "Three ticks loose a weak arrow");
        assertEquals(0.07, bow.power(2), 1e-9);
        assertEquals(0.1075, bow.power(3), 1e-9);
        assertEquals((0.25 + 1) / 3, bow.power(10), 1e-9);
        assertEquals(1, bow.power(20));
        assertEquals(1, bow.power(200), "Power never exceeds a full draw");
        assertEquals(0, bow.power(0));
        assertFalse(bow.looses(0));
    }

    @Test
    void aShorterDrawScalesTheCurve() {
        var quick = BowProfile.base(10, 20, 3);
        var normal = BowProfile.base(20, 20, 3);
        assertEquals(normal.power(10), quick.power(5), 1e-9);
        assertEquals(normal.power(4), quick.power(2), 1e-9);
        assertEquals(1, quick.power(10));
        assertTrue(quick.fullyDrawn(10));
        assertFalse(quick.looses(1));
        assertTrue(quick.looses(2));
    }

    /** A bow with {@code fullDrawTicks} and {@code overdrawSeconds}, otherwise as born on hard. */
    private static BowProfile bow(int fullDrawTicks, double overdrawSeconds) {
        return new BowProfile(fullDrawTicks, 20, 1.6, 2, 0, 1, overdrawSeconds, 1, Set.of());
    }

    @Test
    void aBowWithoutDrawTimeIsAlwaysAtFullPower() {
        var instant = bow(0, 0);
        assertEquals(1, instant.power(0));
        assertTrue(instant.looses(0));
        assertTrue(instant.fullyDrawn(0));
    }

    @Test
    void rejectsUnusableNumbers() {
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(-1, 20, 1.6, 2, 0, 1, 0, 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, -1, 1.6, 2, 0, 1, 0, 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 0, 2, 0, 1, 0, 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, Double.NaN, 2, 0, 1, 0, 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 5.1, 2, 0, 1, 0, 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 1.6, -1, 0, 1, 0, 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 1.6, 2, -1, 1, 0, 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 1.6, 2, 0, 0, 0, 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 1.6, 2, 0, 1, -1, 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 1.6, 2, 0, 1, 9.5, 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 1.6, 2, 0, 1, 9, 0, Set.of()),
                "A sortie brings some of the overdraw's damage");
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 1.6, 2, 0, 1, 9, 1.1, Set.of()),
                "and never more than all of it");
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 1.6, 2, 0, 1, 9, Double.NaN, Set.of()));
        assertDoesNotThrow(() -> new BowProfile(20, 20, 1.6, 2, 0, 1, 9, 0.5, Set.of(BowSkill.QUIVER, BowSkill.BREATH)),
                "the quiver and the held breath come together");
        assertEquals(1, new BowProfile(20, 20, 1.6, 2, 0, 1, 0, 0.5, Set.of()).overdrawDamageShare(),
                "A bow that cannot overdraw is the same bow whatever share it is given");
        assertThrows(IllegalArgumentException.class, () -> BowProfile.base(20, 20, 4));
        assertThrows(IllegalArgumentException.class, () -> BowProfile.base(20, 20, -1));
    }

    @Test
    void theBaseBowHasNoOverdrawNoSkillAndPlainDamage() {
        var bow = BowProfile.base(20, 20, 3);
        assertEquals(0, bow.overdrawSeconds());
        assertEquals(1, bow.damageMultiplier());
        assertEquals(0, bow.addedSpread());
        assertEquals(Set.of(), bow.skills());
        assertEquals(1, bow.chargeRate(true), "Sneaking draws no faster without the held breath");
        assertEquals(20, bow.maxCharge());
        assertTrue(bow.charging(19.5));
        assertFalse(bow.charging(20), "A full draw is as far as a bow without overdraw goes");
        var shot = bow.shot(200);
        assertEquals(new BowProfile.Shot(1, 1.6, 2, 1, 1, false, 0, false), shot, "Holding on past a full draw adds nothing");
        assertEquals(1000, bow.chargeMillis(20));
        assertEquals(1000, bow.chargeMillis(200));
        assertEquals(500, bow.chargeMillis(10));
        assertEquals(0, bow.overdrawProgress(200));
    }

    @Test
    void overdrawInterpolatesBetweenItsPoints() {
        var bow = bow(20, 9);
        double[][] points = {
                // seconds, velocity added, difficulty spread kept, damage multiplier
                {0, 0, 1, 1.0}, {1, 0.6, 0.75, 1.3}, {3, 1.4, 0.50, 1.7}, {6, 2.4, 0.25, 2.2}, {9, 3.4, 0, 3.0},
                {0.5, 0.3, 0.875, 1.15}, {2, 1.0, 0.625, 1.5}, {4.5, 1.9, 0.375, 1.95}, {7.5, 2.9, 0.125, 2.6}};
        for (var point : points) {
            var shot = bow.shot(20 + point[0] * 20);
            assertEquals(1.6 + point[1], shot.velocity(), 1e-9, "velocity at " + point[0]);
            assertEquals(2 * point[2], shot.spread(), 1e-9, "spread at " + point[0]);
            assertEquals(point[3], shot.damageMultiplier(), 1e-9, "damage at " + point[0]);
        }
    }

    @Test
    void fewerStarsBringAShareOfTheOverdrawsDamageAndAllOfTheRest() {
        var full = bow(20, 9);
        var half = new BowProfile(20, 20, 1.6, 2, 0, 1, 9, 0.5, Set.of());
        double[][] points = {{0, 1.0}, {1, 1.15}, {3, 1.35}, {6, 1.6}, {9, 2.0}, {7.5, 1.8}};
        for (var point : points) {
            double charge = 20 + point[0] * 20;
            var shot = half.shot(charge);
            assertEquals(point[1], shot.damageMultiplier(), 1e-9, "half the damage gain at " + point[0]);
            assertEquals(new BowProfile.Shot(shot.power(), shot.velocity(), shot.spread(), full.shot(charge).damageMultiplier(),
                    full.shot(charge).baseDamageScale(), shot.overdrawn(), shot.punch(), shot.breaksShield()), full.shot(charge),
                    "speed, spread, knockback and the shield break are the same at " + point[0]);
        }
        var steady = new BowProfile(20, 20, 3.2, 0, 0, 1.2, 9, 0.5, Set.of());
        assertEquals(1.2 + 1.0, steady.shot(1000).damageMultiplier(), 1e-9,
                "The overdraw's gain adds to the steady upgrade's multiplier, which is not shared again");
        assertEquals(steady.shot(1000).damageMultiplier(), steady.quiverShot().damageMultiplier() + 1.0, 1e-9);
    }

    @Test
    void overdrawNeverPassesTheBowsOwnLimit() {
        var bow = bow(20, 2.6);
        assertEquals(2.6, bow.overdraw(1000), 1e-9);
        assertEquals(20 + 2.6 * 20, bow.maxCharge(), 1e-9);
        assertTrue(bow.charging(20 + 2.5 * 20));
        assertFalse(bow.charging(bow.maxCharge()));
        assertEquals(1, bow.overdrawProgress(1000), 1e-9);
        assertEquals(0.5, bow.overdrawProgress(20 + 1.3 * 20), 1e-9);
        assertEquals(3600, bow.chargeMillis(1000));
        assertEquals(1, bow.shot(1000).punch());
        assertFalse(bow.shot(1000).breaksShield(), "2.6 seconds of overdraw stay short of the shield break");
    }

    @Test
    void punchAndShieldBreakGoByAbsoluteOverdraw() {
        var bow = bow(20, 9);
        assertEquals(0, bow.shot(20 + 19).punch(), "Just short of one second");
        assertEquals(1, bow.shot(40).punch(), "Two seconds in all: Punch I");
        assertFalse(bow.shot(40).breaksShield());
        assertFalse(bow.shot(20 + 59).breaksShield(), "Just short of three seconds");
        assertTrue(bow.shot(80).breaksShield(), "Four seconds in all break a shield");
        assertEquals(1, bow.shot(80).punch(), "and still knock back like Punch I");
        assertEquals(1, bow.shot(20 + 79).punch());
        assertEquals(2, bow.shot(100).punch(), "Five seconds in all: Punch II");
        assertTrue(bow.shot(100).breaksShield());
        assertEquals(2000, bow.chargeMillis(40));
        assertEquals(4000, bow.chargeMillis(80));
        assertEquals(5000, bow.chargeMillis(100));
        // Fractional charge summed tick by tick still reaches the threshold it adds up to.
        double charge = 0;
        for (int tick = 0; tick < 1000; tick++) charge += 0.1;
        assertTrue(charge < 100, "the sum falls just short of 100 on paper");
        assertEquals(2, bow.shot(charge).punch());
        assertTrue(bow.shot(charge).breaksShield());
    }

    @Test
    void arrowSpeedIsCappedAndAWeakDrawScalesIt() {
        var fast = new BowProfile(20, 0, 3.2, 0, 0, 1.33, 9, 1, Set.of());
        assertEquals(BowProfile.MAX_VELOCITY, fast.shot(1000).velocity(), 1e-9, "3.2 + 3.4 is capped at 5");
        assertEquals(5.0, BowProfile.MAX_VELOCITY);
        assertEquals(3.2 * fast.power(10), fast.shot(10).velocity(), 1e-9);
        assertEquals(0, fast.shot(10).punch());
    }

    @Test
    void aReserveArrowIsAFullDrawWithoutTheAssaultSpread() {
        var bow = new BowProfile(6, 0, 1.6, 2, 4, 1, 0, 1, Set.of(BowSkill.QUIVER));
        assertEquals(6, bow.spread());
        assertEquals(2, bow.quiverSpread());
        assertEquals(new BowProfile.Shot(1, 1.6, 2, 1, 1, false, 0, false), bow.quiverShot());
        assertEquals(6, bow.shot(6).spread(), "An ordinary shot keeps the assault spread");
        // Even on an overdrawing bow: a reserve arrow is a full draw, scaled back to native damage like one.
        var heavy = new BowArms(5, 5, 5).profile(20, 20, 3, 5);
        var quiver = heavy.quiverShot();
        var full = heavy.shot(heavy.fullDrawTicks());
        assertEquals(new BowProfile.Shot(1, full.velocity(), heavy.quiverSpread(), full.damageMultiplier(), full.baseDamageScale(),
                false, 0, false), quiver);
        assertTrue(heavy.shot(heavy.maxCharge()).overdrawn() && !full.overdrawn(), "Only a draw past the full draw is overdrawn");
    }

    @Test
    void theHeldBreathChargesFasterOnlyWhileSneaking() {
        var bow = new BowProfile(20, 0, 1.6, 2, 0, 1, 9, 0.5, Set.of(BowSkill.BREATH));
        assertEquals(2, bow.chargeRate(true), "twice as fast, whatever the sortie's tier");
        assertEquals(1, bow.chargeRate(false));
        assertEquals(1, new BowProfile(20, 0, 1.6, 2, 0, 1, 9, 1, Set.of(BowSkill.QUIVER)).chargeRate(true), "and only with the skill");
    }

    @Test
    void chargeIsTheTicksHeldPlusTheBreathsBonusUpToTheBowsLimit() {
        var plain = BowProfile.base(20, 20, 3);
        for (int held = 0; held <= 20; held++) assertEquals(held, plain.charge(held, 0), "Without a bonus the charge is the ticks held");
        assertEquals(20, plain.charge(35, 0), "A bow without overdraw holds no more than a full draw");
        var heavy = new BowProfile(4, 0, 3.2, 0, 4, 1.33, 9, 1, Set.of(BowSkill.BREATH));
        assertEquals(184, heavy.maxCharge());
        // Sneaking throughout with the breath: each tick held adds 2.
        for (int held = 1; held <= 50; held++) assertEquals(2.0 * held, heavy.charge(held, held), 1e-9);
        assertEquals(184, heavy.charge(150, 150), "The breath charges no further than the bow's limit");
        assertEquals(0, heavy.charge(-3, 0), "A draw cannot hold negative ticks");
    }

    @Test
    void anOverdrawnShieldBreakDisablesTheShieldAsAnAxeDoes() {
        assertEquals(5, BowProfile.SHIELD_DISABLE_SECONDS);
    }

    @Test
    void fractionalChargeFollowsTheSameCurve() {
        var bow = BowProfile.base(20, 20, 3);
        assertEquals(bow.power(10), bow.power(10.0));
        assertTrue(bow.power(10.5) > bow.power(10));
        assertFalse(bow.fullyDrawn(19.9));
        assertTrue(bow.fullyDrawn(20.0));
    }

    @Test
    void baseDamageIsScaledToTheNativeSpeedTimesTheDamageMultiplier() {
        var base = BowProfile.base(20, 20, 3);
        for (double charge : new double[] {3, 10, 20, 40}) assertEquals(1, base.shot(charge).baseDamageScale(), 1e-9, "A bow as born keeps native damage");
        for (int tier = 1; tier <= 5; tier++) assertEquals(1, BowArms.NONE.profile(20, 20, 3, tier).shot(20).baseDamageScale(), 1e-9);
        assertEquals(base.power(10), base.shot(10).power(), "The shot carries the release's power");

        var steady = new BowArms(1, 5, 1).profile(20, 20, 3, 5);
        int full = steady.fullDrawTicks();
        assertEquals(1.33 * 1.6 / 3.2, steady.shot(full).baseDamageScale(), 1e-9, "Steady five: ×1.33 at a native speed");
        assertEquals(1.33 * 1.6 / 3.2, steady.shot(full / 2.0).baseDamageScale(), 1e-9, "A weak draw scales speed and native damage alike");

        var heavy = new BowArms(1, 5, 5).profile(20, 20, 3, 5);
        double overdrawn = heavy.fullDrawTicks() + 3 * 20;
        assertEquals((1.33 + 0.7) * 1.6 / (3.2 + 1.4), heavy.shot(overdrawn).baseDamageScale(), 1e-9, "Three seconds of overdraw add 0.7");
        assertEquals(heavy.shot(overdrawn).damageMultiplier() * BowProfile.BASE_VELOCITY / heavy.shot(overdrawn).velocity(),
                heavy.shot(overdrawn).baseDamageScale(), 1e-9);
    }
}
