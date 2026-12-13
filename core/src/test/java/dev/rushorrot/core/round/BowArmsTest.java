package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** The skeleton's bow upgrades as numbers (docs/plan/骷髅专武.md 第 4、6、7 节). */
class BowArmsTest {
    private static final int HARD = 3, FULL = 5;

    private static BowProfile at(int assault, int steady, int heavy, int tier) {
        return new BowArms(assault, steady, heavy).profile(20, 40, HARD, tier);
    }

    @Test void everyCellOfTheTablesAtTheirFullGain() {
        double[] drawCut = {0, 0.20, 0.40, 0.55, 0.70}, restCut = {0, 0.30, 0.55, 0.80, 1.00}, assaultSpread = {0, 1, 2, 3, 4};
        double[] velocity = {0, 0.4, 0.8, 1.2, 1.6}, spreadCut = {0, 0.25, 0.50, 0.75, 1.00}, ticks = {0, 1, 2, 3, 4};
        double[] damage = {0, 0.08, 0.17, 0.25, 0.33};
        for (int level = 1; level <= BowArm.MAX_LEVEL; level++) {
            int i = level - 1;
            assertEquals(drawCut[i], BowArms.assaultDrawCut(level));
            assertEquals(restCut[i], BowArms.assaultRestCut(level));
            assertEquals(assaultSpread[i], BowArms.assaultSpread(level));
            assertEquals(velocity[i], BowArms.steadyVelocity(level));
            assertEquals(spreadCut[i], BowArms.steadySpreadCut(level));
            assertEquals(ticks[i], BowArms.steadyTicks(level));
            assertEquals(damage[i], BowArms.steadyDamage(level));
        }
        assertThrows(IllegalArgumentException.class, () -> BowArms.assaultDrawCut(0));
        assertThrows(IllegalArgumentException.class, () -> BowArms.steadyDamage(6));
    }

    @Test void assaultShortensTheDrawAndTheRestAndWidensTheSpread() {
        int[] draw = {20, 16, 12, 9, 6}, rest = {40, 28, 18, 8, 0};
        for (int level = 1; level <= 5; level++) {
            var bow = at(level, 1, 1, FULL);
            assertEquals(draw[level - 1], bow.fullDrawTicks(), "draw at " + level);
            assertEquals(rest[level - 1], bow.restTicks(), "rest at " + level);
            assertEquals(level - 1, bow.addedSpread(), 1e-9);
            assertEquals(2 + level - 1, bow.spread(), 1e-9);
            assertEquals(2, bow.quiverSpread(), 1e-9, "the quiver leaves the assault spread out");
            assertEquals(1.6, bow.velocity(), 1e-9);
        }
        assertEquals(14, new BowArms(2, 1, 1).profile(20, 20, HARD, FULL).restTicks(), "70% of a skeleton's 20 on hard");
    }

    @Test void steadyIsFasterSteadierAndHarder() {
        double[] velocity = {1.6, 2.0, 2.4, 2.8, 3.2}, damage = {1, 1.08, 1.17, 1.25, 1.33}, spread = {2, 1.5, 1, 0.5, 0};
        for (int level = 1; level <= 5; level++) {
            var bow = at(1, level, 1, FULL);
            assertEquals(velocity[level - 1], bow.velocity(), 1e-9);
            assertEquals(damage[level - 1], bow.damageMultiplier(), 1e-9);
            assertEquals(spread[level - 1], bow.spread(), 1e-9);
            assertEquals(20 - (level - 1), bow.fullDrawTicks());
            assertEquals(40 - (level - 1), bow.restTicks());
        }
        assertEquals(14 * 0.25, new BowArms(1, 4, 1).profile(20, 40, 0, FULL).spread(), 1e-9, "on peaceful too");
    }

    @Test void heavyOnlyLengthensTheOverdraw() {
        double[] overdraw = {0, 1, 3, 6, 9};
        for (int level = 1; level <= 5; level++) {
            var bow = at(1, 1, level, FULL);
            assertEquals(overdraw[level - 1], bow.overdrawSeconds(), 1e-9);
            assertEquals(20, bow.fullDrawTicks());
            assertEquals(1.6, bow.velocity(), 1e-9);
        }
    }

    @Test void directionsAddUpUnderTheirFloors() {
        var both = at(5, 5, 1, FULL);
        assertEquals(BowArms.MIN_FULL_DRAW_TICKS, both.fullDrawTicks(), "6 − 4 = 2 stops at the 4-tick floor");
        assertEquals(0, both.restTicks(), "0 − 4 stops at no rest");
        assertEquals(4, both.spread(), 1e-9, "steady takes away the difficulty's spread, never the assault's");
        var mixed = at(3, 3, 1, FULL);
        assertEquals(12 - 2, mixed.fullDrawTicks());
        assertEquals(18 - 2, mixed.restTicks());
        assertEquals(2 * 0.5 + 2, mixed.spread(), 1e-9);
        assertEquals(3, new BowArms(5, 1, 1).profile(3, 40, HARD, FULL).fullDrawTicks(),
                "a rules draw shorter than the floor is its own floor");
        assertEquals(0, new BowArms(5, 5, 1).profile(0, 40, HARD, FULL).fullDrawTicks());
    }

    @Test void fewerStarsBringTheirShareOfThePaceAndTheDamage() {
        double[] pace = {0.40, 0.55, 0.70, 0.85, 1.00}, damage = {0.50, 0.60, 0.70, 0.80, 1.00};
        for (int stars = 1; stars <= 5; stars++) {
            assertEquals(pace[stars - 1], HuntPressure.armsPaceShare(stars));
            assertEquals(damage[stars - 1], HuntPressure.armsDamageShare(stars));
        }
        assertEquals(0.40, HuntPressure.armsPaceShare(0), "stars clamp to the table");
        assertEquals(1.00, HuntPressure.armsPaceShare(9));
        assertEquals(0.50, HuntPressure.armsDamageShare(0));
        assertEquals(1.00, HuntPressure.armsDamageShare(9));

        assertEquals(10, at(5, 1, 1, 3).fullDrawTicks(), "assault 5 on three stars: 20 − 14 × 70% ≈ 10");
        assertEquals(Math.round(40 * (1 - 0.7)), at(5, 1, 1, 3).restTicks());
        assertEquals(20 - 2, at(1, 5, 1, 1).fullDrawTicks(), "steady 5 on one star: 4 × 40% rounds to 2 ticks");
        assertEquals(1 + 0.33 * 0.5, at(1, 5, 1, 1).damageMultiplier(), 1e-9);
        assertEquals(1 + 0.33 * 0.8, at(1, 5, 1, 4).damageMultiplier(), 1e-9);
    }

    @Test void fewerStarsNeverChangeWhereAnArrowLands() {
        for (int tier = 1; tier <= 5; tier++) {
            assertEquals(4, at(5, 1, 1, tier).addedSpread(), 1e-9, "the assault spread at " + tier);
            var steady = at(1, 5, 1, tier);
            assertEquals(3.2, steady.velocity(), 1e-9, "the steady speed at " + tier);
            assertEquals(0, steady.spread(), 1e-9, "the steady spread at " + tier);
            assertEquals(1, at(1, 3, 1, tier).spread(), 1e-9);
            var heavy = at(1, 1, 5, tier);
            assertEquals(9, heavy.overdrawSeconds(), 1e-9, "the longest charge at " + tier);
            assertEquals(2, heavy.chargeRate(true), "the held breath at " + tier);
            var shot = heavy.shot(heavy.maxCharge());
            assertEquals(5.0, shot.velocity(), 1e-9);
            assertEquals(0, shot.spread(), 1e-9);
            assertEquals(2, shot.punch());
            assertTrue(shot.breaksShield());
            assertTrue(at(1, 1, 3, tier).shot(1000).breaksShield(), "heavy 3 breaks a shield at " + tier);
            assertFalse(at(1, 1, 2, tier).shot(1000).breaksShield());
        }
    }

    @Test void theOverdrawsDamageClimbsWithTheQuarrysStars() {
        double[] top = {2.0, 2.2, 2.4, 2.6, 3.0};
        for (int tier = 1; tier <= 5; tier++) {
            var heavy = at(1, 1, 5, tier);
            assertEquals(top[tier - 1], heavy.shot(heavy.maxCharge()).damageMultiplier(), 1e-9, "heavy 5 fully charged at " + tier);
        }
        assertEquals(1.15, at(1, 1, 2, 1).shot(1000).damageMultiplier(), 1e-9);
        assertEquals(1.7, at(1, 1, 3, 5).shot(1000).damageMultiplier(), 1e-9);
        assertEquals(1.6, at(1, 1, 4, 1).shot(1000).damageMultiplier(), 1e-9);
        assertEquals(1 + 0.33 + 2.0, at(1, 5, 5, 5).shot(1000).damageMultiplier(), 1e-9, "steady and heavy add up");
        assertEquals(1 + (0.33 + 2.0) * 0.5, at(1, 5, 5, 1).shot(1000).damageMultiplier(), 1e-9);
    }

    @Test void noUpgradesIsTheBaseBowAtEveryTier() {
        for (int tier = 1; tier <= 5; tier++) for (int difficulty = 0; difficulty <= 3; difficulty++)
            for (int draw : new int[] {0, 3, 20, 37}) for (int rest : new int[] {0, 20, 40, 50, 70})
                assertEquals(BowProfile.base(draw, rest, difficulty), BowArms.NONE.profile(draw, rest, difficulty, tier));
        assertFalse(BowArms.NONE.upgraded());
        assertTrue(new BowArms(1, 2, 1).upgraded());
    }

    @Test void eachSkillComesWithItsDirectionAtTheTop() {
        assertThrows(IllegalArgumentException.class, () -> new BowArms(0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new BowArms(1, 6, 1));
        assertEquals(Set.of(), new BowArms(4, 4, 4).skills());
        assertEquals(Set.of(BowSkill.QUIVER), new BowArms(5, 4, 1).skills());
        assertEquals(Set.of(BowSkill.GATHER), new BowArms(1, 5, 1).skills());
        var all = new BowArms(5, 5, 5).profile(20, 20, HARD, FULL);
        assertEquals(Set.of(BowSkill.values()), all.skills());
        assertEquals(2, all.chargeRate(true), "the held breath beside the quiver");
        for (var skill : BowSkill.values()) assertEquals(skill, skill.arm().skill());
    }
}
