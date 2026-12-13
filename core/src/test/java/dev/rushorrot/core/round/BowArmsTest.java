package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** The skeleton's bow upgrades as numbers (docs/plan/骷髅专武.md 第 4、6、7 节). */
class BowArmsTest {
    private static final int HARD = 3, FULL = 5;

    private static BowProfile at(int assault, int steady, int heavy, int tier) {
        return new BowArms(assault, steady, heavy, Set.of()).profile(20, 40, HARD, tier);
    }

    @Test void everyCellOfTheTablesAtTheirFullGain() {
        double[] drawCut = {0, 0.20, 0.40, 0.55, 0.70}, restCut = {0, 0.30, 0.55, 0.80, 1.00}, assaultSpread = {0, 1, 2, 3, 4};
        double[] velocity = {0, 0.4, 0.8, 1.2, 1.6}, spreadCut = {0, 0.25, 0.50, 0.75, 1.00}, ticks = {0, 1, 2, 3, 4};
        double[] damage = {0, 0.08, 0.17, 0.25, 0.33}, overdraw = {0, 1, 3, 6, 9};
        for (int level = 1; level <= BowArm.MAX_LEVEL; level++) {
            int i = level - 1;
            assertEquals(drawCut[i], BowArms.assaultDrawCut(level));
            assertEquals(restCut[i], BowArms.assaultRestCut(level));
            assertEquals(assaultSpread[i], BowArms.assaultSpread(level));
            assertEquals(velocity[i], BowArms.steadyVelocity(level));
            assertEquals(spreadCut[i], BowArms.steadySpreadCut(level));
            assertEquals(ticks[i], BowArms.steadyTicks(level));
            assertEquals(damage[i], BowArms.steadyDamage(level));
            assertEquals(overdraw[i], BowArms.heavyOverdraw(level));
        }
        assertThrows(IllegalArgumentException.class, () -> BowArms.assaultDrawCut(0));
        assertThrows(IllegalArgumentException.class, () -> BowArms.heavyOverdraw(6));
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
        assertEquals(14, new BowArms(2, 1, 1, Set.of()).profile(20, 20, HARD, FULL).restTicks(), "70% of a skeleton's 20 on hard");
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
        assertEquals(14 * 0.25, new BowArms(1, 4, 1, Set.of()).profile(20, 40, 0, FULL).spread(), 1e-9, "on peaceful too");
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
        assertEquals(3, new BowArms(5, 1, 1, Set.of()).profile(3, 40, HARD, FULL).fullDrawTicks(),
                "a rules draw shorter than the floor is its own floor");
        assertEquals(0, new BowArms(5, 5, 1, Set.of()).profile(0, 40, HARD, FULL).fullDrawTicks());
    }

    @Test void aLowerTierBringsItsShareOfEveryGain() {
        assertEquals(0.40, HuntPressure.armsShare(1));
        assertEquals(0.55, HuntPressure.armsShare(2));
        assertEquals(0.70, HuntPressure.armsShare(3));
        assertEquals(0.85, HuntPressure.armsShare(4));
        assertEquals(1.00, HuntPressure.armsShare(5));
        assertThrows(IllegalArgumentException.class, () -> HuntPressure.armsShare(0), "a sortie's tier is never clamped");
        assertThrows(IllegalArgumentException.class, () -> HuntPressure.armsShare(9));

        assertEquals(10, at(5, 1, 1, 3).fullDrawTicks(), "assault 5 on three stars: 20 − 14 × 70% ≈ 10");
        assertEquals(4 * 0.7, at(5, 1, 1, 3).addedSpread(), 1e-9, "the assault spread is scaled too");
        assertEquals(Math.round(40 * (1 - 0.7)), at(5, 1, 1, 3).restTicks());

        var heavy = new BowArms(1, 1, 5, Set.of(BowSkill.BREATH)).profile(20, 40, HARD, 1);
        assertEquals(3.6, heavy.overdrawSeconds(), 1e-9, "heavy 5 on one star: 1 + 9 × 40% = 4.6 seconds in all");
        assertFalse(heavy.shot(heavy.maxCharge()).breaksShield(), "short of the 5-second shield break");
        assertEquals(1, heavy.shot(heavy.maxCharge()).punch());
        assertEquals(1.4, heavy.chargeRate(true), 1e-9, "the held breath is scaled too");

        var steady = at(1, 5, 1, 1);
        assertEquals(1.6 + 1.6 * 0.4, steady.velocity(), 1e-9);
        assertEquals(1 + 0.33 * 0.4, steady.damageMultiplier(), 1e-9);
        assertEquals(2 * (1 - 0.4), steady.spread(), 1e-9);
        assertEquals(20 - 2, steady.fullDrawTicks(), "4 × 40% rounds to 2 ticks");
    }

    @Test void noUpgradesIsTheBaseBowAtEveryTier() {
        for (int tier = 1; tier <= 5; tier++) for (int difficulty = 0; difficulty <= 3; difficulty++)
            for (int draw : new int[] {0, 3, 20, 37}) for (int rest : new int[] {0, 20, 40, 50, 70})
                assertEquals(BowProfile.base(draw, rest, difficulty), BowArms.NONE.profile(draw, rest, difficulty, tier));
        assertFalse(BowArms.NONE.upgraded());
        assertTrue(new BowArms(1, 2, 1, Set.of()).upgraded());
    }

    @Test void skillsNeedTheirTopLevelAndNeverBothSneakingOnes() {
        assertThrows(IllegalArgumentException.class, () -> new BowArms(4, 1, 1, Set.of(BowSkill.QUIVER)));
        assertThrows(IllegalArgumentException.class, () -> new BowArms(1, 4, 1, Set.of(BowSkill.GATHER)));
        assertThrows(IllegalArgumentException.class, () -> new BowArms(5, 1, 5, Set.of(BowSkill.QUIVER, BowSkill.BREATH)));
        assertThrows(IllegalArgumentException.class, () -> new BowArms(0, 1, 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new BowArms(1, 6, 1, Set.of()));
        var all = new BowArms(5, 5, 5, Set.of(BowSkill.QUIVER, BowSkill.GATHER));
        assertEquals(Set.of(BowSkill.QUIVER, BowSkill.GATHER), all.profile(20, 20, HARD, FULL).skills());
        assertEquals(1, all.profile(20, 20, HARD, FULL).chargeRate(true), "no held breath beside the quiver");
        assertEquals(BowArm.ASSAULT, BowSkill.QUIVER.arm());
        assertEquals(BowSkill.BREATH, BowArm.HEAVY.skill());
        assertFalse(BowSkill.GATHER.sneak());
    }
}
