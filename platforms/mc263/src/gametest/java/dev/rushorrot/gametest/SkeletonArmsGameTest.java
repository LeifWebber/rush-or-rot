package dev.rushorrot.gametest;

import dev.rushorrot.core.round.BowProfile;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.monster.MonsterRoles;
import java.util.LinkedHashMap;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EquipmentSlot;

/**
 * The witch's bow upgrades on a real formal sortie (docs/plan/骷髅专武.md §4, §7, §8), through {@link SkeletonArmsFixtures}
 * on a dedicated hardcore round.
 */
public final class SkeletonArmsGameTest {
    /** Full speed of a full draw: the steady upgrade's gain over a native arrow, scaled by the sortie's tier. */
    private static double fullDrawSpeed(int tier) {
        return BowProfile.BASE_VELOCITY + 1.6 * dev.rushorrot.core.round.HuntPressure.armsShare(tier);
    }
    /** The shot's spread moves its speed by a few percent (Projectile.getMovementToShoot); the tiers are 30% apart. */
    private static final double SPEED_TOLERANCE = .08;

    /**
     * Steady and assault both at the top, bought through the shared ladder. Against five stars a full draw leaves at
     * about 3.2 and the bow never rests; the owner's bow lists the levels and the full share, and other players see the
     * bow glint while the real stack stays plain. Resumed onto a one-star human the same bow brings 40% of each gain:
     * about 2.24, and it rests after the shot.
     */
    @GameTest(maxTicks = 20000)
    public void boughtBowUpgradesShapeTheShotByTheSortiesTier(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.SKELETON_ARMS)) { test.succeed(); return; }
        var f = SkeletonArmsFixtures.fixture(test);
        var purchases = new LinkedHashMap<ShopOffer, Integer>();
        purchases.put(ShopOffer.ARMS_STEADY, 4);
        purchases.put(ShopOffer.ARMS_ASSAULT, 4);
        var sequence = SkeletonArmsFixtures.armedSkeleton(test, f, purchases, 5);
        sequence.thenExecute(() -> {
            var player = f.monster.player;
            int slot = player.getInventory().getSelectedSlot();
            var lore = SkeletonArmsFixtures.shownLore(test, f, slot);
            test.assertTrue(lore.contains("冲锋 5 级 · 沉稳 5 级 · 重弓 1 级"), "The owner's bow lists its levels: " + lore);
            test.assertTrue(lore.contains("本次追 ★5，专武发挥 100%"), "The owner's bow states the full share against five stars: " + lore);
            test.assertTrue(SkeletonArmsFixtures.glints(MonsterRoles.actualEquipment(player, EquipmentSlot.MAINHAND)),
                    "Other players see the upgraded bow glint");
            test.assertFalse(player.getMainHandItem().has(net.minecraft.core.component.DataComponents.ENCHANTMENT_GLINT_OVERRIDE),
                    "The authoritative bow carries no glint");
        });
        SkeletonArmsFixtures.fullDrawShot(test, sequence, f, 25, shot -> {
            test.assertTrue(Math.abs(shot.speed() - fullDrawSpeed(5)) <= fullDrawSpeed(5) * SPEED_TOLERANCE,
                    "A five-star full draw leaves at about 3.2: " + shot.speed());
            test.assertFalse(shot.resting(), "Assault at the top leaves no rest after a shot");
        });
        SkeletonArmsFixtures.returnAndResume(test, sequence, f, 1, 2);
        SkeletonArmsFixtures.fullDrawShot(test, sequence, f, 25, shot -> {
            test.assertTrue(Math.abs(shot.speed() - fullDrawSpeed(1)) <= fullDrawSpeed(1) * SPEED_TOLERANCE,
                    "A one-star full draw leaves at about 1.6 + 1.6 × 0.4: " + shot.speed());
            test.assertTrue(shot.resting(), "Against one star the assault upgrade leaves part of the rest");
        });
        sequence.thenSucceed();
    }
}
