package dev.rushorrot.gametest;

import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.BowArms;
import dev.rushorrot.core.round.BowProfile;
import dev.rushorrot.core.round.BowSkill;
import dev.rushorrot.core.round.HuntPressure;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.monster.MonsterBow;
import dev.rushorrot.monster.MonsterReserveArrow;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.monster.MonsterRoundRuntime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EquipmentSlot;

/**
 * The witch's bow upgrades on a real formal sortie (docs/plan/骷髅专武.md §4, §7, §8), through {@link SkeletonArmsFixtures}
 * on a dedicated hardcore round.
 */
public final class SkeletonArmsGameTest {
    /** Full speed of a full draw with steady at the top, whatever the quarry's stars: they never change where an arrow lands. */
    private static final double FULL_DRAW_SPEED = BowProfile.BASE_VELOCITY + 1.6;
    /**
     * The most a shot's {@code spread} moves its speed, as a share of it: the native shot adds a triangle of
     * 0.0172275 × spread to each axis of the unit aim before scaling it (Projectile.getMovementToShoot).
     */
    private static double speedTolerance(double spread) {
        double each = 0.0172275 * spread;
        return Math.sqrt((1 + each) * (1 + each) + 2 * each * each) - 1 + 1e-6;
    }
    /** For a bow with assault at the top and no difficulty spread left: the assault upgrade's 4. */
    private static final double SPEED_TOLERANCE = speedTolerance(4);

    /**
     * Steady and assault both at the top, bought through the shared ladder. Against five stars a full draw leaves at
     * about 3.2 and the bow never rests; the owner's bow lists its skills, the levels and the full share, and other
     * players see the bow glint while the real stack stays plain. A plain bow in the same hand shoots as one never
     * upgraded ({@link #aPlainBowIsNotUpgraded}); the reserve arrows are loosed, kept and recharged ({@link #reserveArrows});
     * gathering pays for a hit on T and not for a shielded one ({@link #gatheringPaysForHitsThatLand}). Then the heavy
     * bow's overdraw, bought during a return to the camp
     * ({@link #heavyBowOverdraws}): a dedicated storage holds one formal round, so it goes on in the same round. With
     * every direction at the top, the held breath and the reserve arrows work together ({@link #heldBreathBesideTheReserve}).
     * Last, resumed onto a one-star human the stock is full at the one-star cap and a reserve arrow adds no rest
     * ({@link #oneStarReserve}); the same bow lands its arrows as before (§7): a good three seconds of overdraw leave as
     * fast as against five stars and still break a shield, while the draw is slower and the bow rests after the shot; and
     * once that human is raised to five stars while M is still out, the same sortie's bow draws as against five stars
     * again and its stock moves onto the five-star table (docs/plan/骷髅专武.md §5.1, §7).
     */
    @GameTest(maxTicks = 30000)
    public void boughtBowUpgradesShapeTheShotAndTheHeavyBowOverdraws(GameTestHelper test) {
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
            test.assertTrue(lore.contains("本次追 ★5：伤害、拉弓和间隔的提升 100%"),
                    "The owner's bow states the full shares against five stars: " + lore);
            test.assertValueEqual(lore.subList(0, 2), List.of(RESERVE_LINE, GATHER_LINE), "The owner's bow lists its skills first: " + lore);
            test.assertTrue(SkeletonArmsFixtures.shownBow(test, f, slot).hasFoil(), "The owner sees the upgraded bow glint");
            test.assertTrue(SkeletonArmsFixtures.glints(MonsterRoles.actualEquipment(player, EquipmentSlot.MAINHAND)),
                    "Other players see the upgraded bow glint");
            test.assertFalse(player.getMainHandItem().has(net.minecraft.core.component.DataComponents.ENCHANTMENT_GLINT_OVERRIDE),
                    "The authoritative bow carries no glint");
            for (var arm : List.of(ShopOffer.ARMS_ASSAULT, ShopOffer.ARMS_STEADY, ShopOffer.ARMS_HEAVY))
                test.assertTrue(dev.rushorrot.lobby.MonsterShop.goods(arm, dev.rushorrot.core.config.RulesConfig.defaults(),
                        dev.rushorrot.core.round.MonsterRole.SKELETON).hasFoil(), "The witch's shelf shows " + arm + " as a glinting bow");
        });
        SkeletonArmsFixtures.fullDrawShot(test, sequence, f, 25, shot -> {
            test.assertTrue(Math.abs(shot.speed() - FULL_DRAW_SPEED) <= FULL_DRAW_SPEED * SPEED_TOLERANCE,
                    "A five-star full draw leaves at about 3.2: " + shot.speed());
            test.assertFalse(shot.resting(), "Assault at the top leaves no rest after a shot");
        });
        aPlainBowIsNotUpgraded(test, sequence, f);
        reserveArrows(test, sequence, f);
        gatheringPaysForHitsThatLand(test, sequence, f);
        heavyBowOverdraws(test, sequence, f);
        heldBreathBesideTheReserve(test, sequence, f);
        aClickIsAReserveArrowHoweverFarItDrew(test, sequence, f);
        aSwappedBowLoosesNothing(test, sequence, f);
        aFullBodyParkedOverTheNinthSlot(test, sequence, f);
        SkeletonArmsFixtures.returnAndResume(test, sequence, f, 1, 3);
        theResumedBodyKeepsTheNinthSlotForTheReserveArrow(test, sequence, f);
        oneStarReserve(test, sequence, f);
        // A one-star draw is full after 11 ticks, not 4, and a good three seconds of overdraw past that are what they
        // are against five stars: the steady upgrade's 3.2 plus the overdraw's 1.4 and a little, and a shield break.
        SkeletonArmsFixtures.fullDrawShot(test, sequence, f, ONE_STAR_HOLD, shot -> {
            var bow = SkeletonArmsFixtures.profile(f);
            test.assertValueEqual(bow.fullDrawTicks(), ONE_STAR_HOLD - ONE_STAR_OVERDRAW, "Against one star the draw keeps half of its gain");
            test.assertValueEqual(bow.overdrawSeconds(), 9.0, "Heavy at the top overdraws nine seconds against one star too");
            double expected = bow.shot(ONE_STAR_HOLD).velocity();
            test.assertTrue(expected > FULL_DRAW_SPEED + 1.4 && expected < FULL_DRAW_SPEED + 1.5,
                    "A good three seconds of overdraw add a little over 1.4 whatever the quarry's stars: " + expected);
            test.assertTrue(Math.abs(shot.speed() - expected) <= expected * SPEED_TOLERANCE,
                    "A one-star overdrawn arrow leaves at about " + expected + ": " + shot.speed());
            test.assertTrue(shot.arrow().entityTags().contains("ror.shot-shield-breaker"), "Against one star too it breaks shields");
            test.assertTrue(shot.resting(), "Against one star the assault upgrade leaves part of the rest");
        });
        sequence.thenExecute(() -> test.assertTrue(SkeletonArmsFixtures.shownLore(test, f, f.monster.player.getInventory().getSelectedSlot())
                .contains("本次追 ★1：伤害、拉弓和间隔的提升 50%"), "The bow states the one-star share"));
        // The quarry climbs while the sortie is out: the bow follows at once, without a new sortie.
        SkeletonArmsFixtures.lockStars(sequence, f, 5);
        sequence.thenIdle(2).thenExecute(() -> {
            test.assertValueEqual(MonsterRoundRuntime.quarryStars(f.monster.player), 5, "The sortie reads its quarry's new stars");
            test.assertValueEqual(SkeletonArmsFixtures.profile(f).fullDrawTicks(), FULL_DRAW, "The bow draws as against five stars again");
            var lore = SkeletonArmsFixtures.shownLore(test, f, f.monster.player.getInventory().getSelectedSlot());
            test.assertTrue(lore.contains("本次追 ★5：伤害、拉弓和间隔的提升 100%"),
                    "The bow's description follows the quarry's stars: " + lore);
        }).thenWaitUntil(() -> f.await(f.monster.participant().arrowReserve().map(r -> r.stars() == 5).orElse(false)
                        && !f.session.mutationPending(), "The stock's move onto five stars is committed"))
                .thenExecute(() -> test.assertValueEqual(f.monster.participant().arrowReserve().orElseThrow().cap(), HuntPressure.reserveArrows(5),
                        "The stock now fills toward the five-star cap"));
        sequence.thenSucceed();
    }

    /** Overdraw of the one-star shot, in ticks: a few past the three seconds from which an arrow breaks a shield. */
    private static final int ONE_STAR_OVERDRAW = 65;
    /** Ticks the one-star shot is held: {@link #ONE_STAR_OVERDRAW} past the 11 its full draw takes with every direction at the top. */
    private static final int ONE_STAR_HOLD = new BowArms(5, 5, 5).profile(20, 0, 2, 1).fullDrawTicks() + ONE_STAR_OVERDRAW;
    /** The full draw of every direction at the top against five stars, which the heavy bow's draws below count from. */
    private static final int FULL_DRAW = new BowArms(5, 5, 5).profile(20, 0, 2, 5).fullDrawTicks();
    /** Half the full draw of assault and steady at the top against five stars: a weak arrow, but one. */
    private static final int HALF_DRAW = new BowArms(5, 5, 1).profile(20, 0, 2, 5).fullDrawTicks() / 2;
    /** M stands this far east of T, so an arrow aimed at T arrives within a tick or two and a few degrees of spread still hit. */
    private static final double RANGE = 4;
    /** The skill lines of a bow with the reserve arrows and gathering (docs/plan/骷髅专武.md §8). */
    private static final String RESERVE_LINE = "备箭：潜行时单击右键射出，存量见快捷栏第 9 格", GATHER_LINE = "采集：射中人类额外获得怪物币",
            BREATH_LINE = "屏息：潜行时蓄力速度 ×2";

    /**
     * A plain bow, not the sortie's own, in M's hand shoots as a bow never upgraded (§4): a full draw leaves at a native
     * skeleton's 1.6 and rests after the shot, whatever the sortie bought. M's own bow goes back in hand afterwards.
     */
    private static void aPlainBowIsNotUpgraded(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        var own = new AtomicReference<ItemStack>();
        sequence.thenExecute(() -> {
                    var player = f.monster.player;
                    own.set(player.getMainHandItem());
                    player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.BOW));
                    SkeletonArmsFixtures.stand(f, f.monster, player.position(), -90, 0);
                    player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                    player.setShiftKeyDown(false);
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    var player = f.monster.player;
                    test.assertTrue(player.getMainHandItem().is(Items.BOW) && !MonsterBow.sortieBow(player, player.getMainHandItem()),
                            "M holds a plain bow, not its sortie's: " + player.getMainHandItem());
                    player.setYRot(-90); player.setXRot(0); player.setYHeadRot(-90);
                    test.assertTrue(MonsterRoles.useControl(player, InteractionHand.MAIN_HAND), "The skeleton draws the plain bow");
                })
                .thenIdle(25);
        SkeletonArmsFixtures.release(test, sequence, f, true, shot -> {
            // A bow never upgraded keeps the difficulty's whole spread, far wider than the sortie's own bow here.
            double tolerance = speedTolerance(BowArms.NONE.profile(20, 0, f.level.getDifficulty().getId(), 1).spread());
            test.assertTrue(Math.abs(shot.speed() - BowProfile.BASE_VELOCITY) <= BowProfile.BASE_VELOCITY * tolerance,
                    "A plain bow's full draw leaves at a native skeleton's 1.6: " + shot.speed());
            test.assertTrue(shot.resting(), "A plain bow rests after the shot, as a native skeleton's does");
        });
        sequence.thenExecute(() -> {
            var player = f.monster.player;
            // The rest is kept by item kind; it would otherwise follow onto the sortie's own bow.
            player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(player.getMainHandItem()));
            player.setItemInHand(InteractionHand.MAIN_HAND, own.get());
        }).thenIdle(2);
    }

    /**
     * The reserve arrows (docs/plan/骷髅专武.md §5.1), assault and steady at the top against five stars, M facing away
     * from T.
     * <ol>
     *   <li>The sortie landed with the stock full: the hotbar's last slot holds seven glinting reserve arrows without an
     *   overlay, and the bow never picks them to shoot.</li>
     *   <li>A sneaking click looses one at once at the full draw's power and spends it; the bow takes no rest and the
     *   reserve arrow shows six under the next one's overlay once the spending is committed.</li>
     *   <li>A full draw released sneaking is the ordinary arrow; a standing click looses nothing: neither spends one.</li>
     *   <li>Resting after a shot, a sneaking use looses one at once, a second in the same tick none.</li>
     *   <li>Loosed down to none, the reserve arrow is one arrow without the glint, a sneaking use while resting looses
     *   nothing, and a short sneaking draw is the ordinary weak arrow.</li>
     *   <li>The stock recharges with time up to the five-star cap and no further.</li>
     *   <li>Moved out of its slot, or onto the cursor, the reserve arrow is back at once, and what took its slot goes where it was.</li>
     * </ol>
     */
    private static void reserveArrows(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        int cap = HuntPressure.reserveArrows(5);
        int[] count = new int[2];
        sequence.thenExecute(() -> {
            SkeletonArmsFixtures.stand(f, f.target, f.anchor, -90, 0);
            SkeletonArmsFixtures.stand(f, f.monster, f.anchor.add(RANGE, 0, 0), -90, 0);
            var player = f.monster.player;
            test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), cap, "The sortie landed with the five-star stock full");
            var shown = SkeletonArmsFixtures.ninthSlot(f);
            test.assertTrue(MonsterReserveArrow.is(player, shown), "The hotbar's last slot holds the reserve arrow: " + shown);
            test.assertTrue(shown.getCount() == cap && shown.hasFoil(), "Seven reserve arrows glint: " + shown);
            test.assertFalse(player.getCooldowns().isOnCooldown(shown), "A full stock shows no overlay");
            test.assertFalse(MonsterReserveArrow.is(player, MonsterBow.selectedArrow(player)), "The bow never shoots the reserve arrow");
        });

        // 2. A sneaking click.
        click(test, sequence, f, true, shot -> {
            var bow = SkeletonArmsFixtures.profile(f).quiverShot();
            test.assertTrue(Math.abs(shot.speed() - bow.velocity()) <= bow.velocity() * SPEED_TOLERANCE,
                    "A reserve arrow leaves at the full draw's speed " + bow.velocity() + ": " + shot.speed());
            test.assertFalse(shot.resting(), "A reserve arrow adds no rest");
            test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), cap - 1, "It is spent at once");
        });
        sequence.thenWaitUntil(() -> f.await(!f.session.mutationPending() && SkeletonArmsFixtures.ninthSlot(f).getCount() == cap - 1,
                        "The spent arrow is committed and shown"))
                .thenExecute(() -> {
                    var shown = SkeletonArmsFixtures.ninthSlot(f);
                    test.assertTrue(shown.hasFoil(), "Six arrows still glint");
                    test.assertTrue(f.monster.player.getCooldowns().isOnCooldown(shown), "The next arrow's progress shows as the overlay");
                    test.assertValueEqual(f.monster.participant().arrowReserve().orElseThrow().at(System.currentTimeMillis()).arrows(),
                            cap - 1, "The round committed the spent arrow");
                });

        // 3. A full draw released sneaking, and a standing click, spend none.
        SkeletonArmsFixtures.startDraw(test, sequence, f, -90, 0);
        sequence.thenExecute(() -> f.monster.player.setShiftKeyDown(true)).thenIdle(25).thenExecute(() -> {
            var player = f.monster.player;
            count[0] = SkeletonArmsFixtures.arrowsFired(f); count[1] = SkeletonArmsFixtures.reserveArrowsFired(f);
            MonsterBow.release(player);
            player.setShiftKeyDown(false);
            test.assertValueEqual(SkeletonArmsFixtures.arrowsFired(f), count[0] + 1, "A sneaking full draw looses its arrow");
            test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), count[1], "A sneaking full draw is no reserve arrow");
            test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), cap - 1, "A sneaking full draw spends none");
        });
        click(test, sequence, f, false, null);
        sequence.thenExecute(() -> test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), cap - 1, "A standing click spends none"));

        // 4. Resting after a shot: a sneaking use looses one at once, one a tick.
        sequence.thenExecute(() -> {
            var player = f.monster.player;
            player.getCooldowns().addCooldown(player.getMainHandItem(), 100);
            player.setShiftKeyDown(true);
            count[0] = SkeletonArmsFixtures.reserveArrowsFired(f);
            test.assertTrue(MonsterRoles.useControl(player, InteractionHand.MAIN_HAND), "Resting, a sneaking use looses a reserve arrow");
            test.assertFalse(player.isUsingItem(), "It never draws the bow");
            test.assertFalse(MonsterRoles.useControl(player, InteractionHand.MAIN_HAND), "A second use in the same tick looses nothing");
            test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), count[0] + 1, "At most one reserve arrow a tick");
        }).thenIdle(1).thenExecute(() -> {
            test.assertTrue(MonsterRoles.useControl(f.monster.player, InteractionHand.MAIN_HAND), "The next tick looses the next one");
            test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), count[0] + 2, "One more reserve arrow");
        });

        // 5. Down to none.
        sequence.thenWaitUntil(() -> {
            var player = f.monster.player;
            if (SkeletonArmsFixtures.reserveLeft(f) > 0) MonsterRoles.useControl(player, InteractionHand.MAIN_HAND);
            test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), 0, "Every reserve arrow is loosed");
        }).thenExecute(() -> {
            var player = f.monster.player;
            int fired = SkeletonArmsFixtures.reserveArrowsFired(f);
            test.assertFalse(MonsterRoles.useControl(player, InteractionHand.MAIN_HAND), "With none left, a sneaking use while resting looses nothing");
            test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), fired, "No reserve arrow without stock");
            player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(player.getMainHandItem()));
            player.setShiftKeyDown(false);
            f.level.getEntitiesOfClass(AbstractArrow.class, player.getBoundingBox().inflate(128), arrow -> arrow.getOwner() == player)
                    .forEach(AbstractArrow::discard);
            // A short draw at once, before the next arrow comes: two seconds away at five stars.
            player.setYRot(-90); player.setXRot(0); player.setYHeadRot(-90);
            test.assertTrue(MonsterRoles.useControl(player, InteractionHand.MAIN_HAND), "The skeleton draws its bow");
            player.setShiftKeyDown(true);
            count[1] = fired;
        }).thenIdle(HALF_DRAW).thenExecute(() -> {
            var player = f.monster.player;
            test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), 0, "Still none to hand at the release");
            int before = SkeletonArmsFixtures.arrowsFired(f);
            MonsterBow.release(player);
            player.setShiftKeyDown(false);
            test.assertValueEqual(SkeletonArmsFixtures.arrowsFired(f), before + 1, "With none to hand, a short sneaking draw looses its own arrow");
            test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), count[1], "It is no reserve arrow");
            var arrows = f.level.getEntitiesOfClass(AbstractArrow.class, player.getBoundingBox().inflate(4),
                    arrow -> arrow.getOwner() == player && !arrow.isRemoved());
            test.assertValueEqual(arrows.size(), 1, "One weak arrow");
            double full = SkeletonArmsFixtures.profile(f).quiverShot().velocity();
            test.assertTrue(arrows.getFirst().getDeltaMovement().length() < full * .8, "It is a weak arrow: " + arrows.getFirst().getDeltaMovement().length());
            arrows.forEach(AbstractArrow::discard);
        }).thenWaitUntil(() -> f.await(!f.session.mutationPending(), "The spending is committed"))
                .thenExecute(() -> {
                    var shown = SkeletonArmsFixtures.ninthSlot(f);
                    if (SkeletonArmsFixtures.reserveLeft(f) == 0)
                        test.assertTrue(shown.getCount() == 1 && !shown.hasFoil(), "An empty stock is one arrow without the glint: " + shown);
                });

        // 6. Recharging to the cap with time, and no further.
        long[] full = new long[1];
        sequence.thenWaitUntil(() -> {
            if (SkeletonArmsFixtures.reserveLeft(f) < cap) SkeletonArmsFixtures.parkTick();
            test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), cap, "The stock recharges to the five-star cap");
        }).thenIdle(2).thenExecute(() -> {
            var shown = SkeletonArmsFixtures.ninthSlot(f);
            test.assertTrue(shown.getCount() == cap && shown.hasFoil(), "Seven glinting arrows again: " + shown);
            test.assertFalse(f.monster.player.getCooldowns().isOnCooldown(shown), "A full stock takes the overlay off");
            full[0] = System.currentTimeMillis();
        }).thenWaitUntil(() -> {
            if (System.currentTimeMillis() - full[0] < HuntPressure.reserveIntervalMillis(5) + 500) SkeletonArmsFixtures.parkTick();
            test.assertTrue(System.currentTimeMillis() - full[0] >= HuntPressure.reserveIntervalMillis(5) + 500, "Past another arrow's time");
        }).thenExecute(() -> test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), cap, "A full stock stops recharging"));

        // 7. Moved away, it comes back.
        int away = 20;
        sequence.thenExecute(() -> {
            var inventory = f.monster.player.getInventory();
            test.assertTrue(inventory.getItem(away).isEmpty(), "Slot " + away + " is free");
            inventory.setItem(away, inventory.getItem(MonsterReserveArrow.SLOT));
            inventory.setItem(MonsterReserveArrow.SLOT, new ItemStack(Items.STICK));
        }).thenIdle(2).thenExecute(() -> {
            var player = f.monster.player;
            var inventory = player.getInventory();
            test.assertTrue(MonsterReserveArrow.is(player, SkeletonArmsFixtures.ninthSlot(f)), "The reserve arrow is back in the last slot");
            test.assertTrue(inventory.getItem(away).is(Items.STICK), "What took its slot went where it was: " + inventory.getItem(away));
            inventory.setItem(away, ItemStack.EMPTY);
            player.containerMenu.setCarried(inventory.getItem(MonsterReserveArrow.SLOT));
            inventory.setItem(MonsterReserveArrow.SLOT, ItemStack.EMPTY);
        }).thenIdle(2).thenExecute(() -> {
            var player = f.monster.player;
            test.assertTrue(MonsterReserveArrow.is(player, SkeletonArmsFixtures.ninthSlot(f)), "Taken onto the cursor, it is back in the last slot");
            test.assertTrue(player.containerMenu.getCarried().isEmpty(), "No copy is left on the cursor");
            long copies = 0;
            for (int i = 0; i < player.getInventory().getContainerSize(); i++)
                if (MonsterReserveArrow.is(player, player.getInventory().getItem(i))) copies++;
            test.assertValueEqual(copies, 1L, "One reserve arrow in all");
        });
    }

    /**
     * A click of M's sortie bow facing away from T: drawn and let go a tick later, sneaking if {@code sneaking}. A
     * sneaking click looses one arrow at once, which {@code check} receives; a standing one looses nothing.
     */
    private static void click(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, boolean sneaking,
                              java.util.function.Consumer<SkeletonArmsFixtures.Shot> check) {
        int[] before = new int[2];
        SkeletonArmsFixtures.startDraw(test, sequence, f, -90, 0);
        // A standing click is let go in the tick it began, surely too weak to loose anything.
        if (sneaking) sequence.thenIdle(1);
        sequence.thenExecute(() -> {
            var player = f.monster.player;
            before[0] = SkeletonArmsFixtures.arrowsFired(f); before[1] = SkeletonArmsFixtures.reserveArrowsFired(f);
            player.setShiftKeyDown(sneaking);
            MonsterBow.release(player);
            player.setShiftKeyDown(false);
            var arrows = f.level.getEntitiesOfClass(AbstractArrow.class, player.getBoundingBox().inflate(4),
                    arrow -> arrow.getOwner() == player && !arrow.isRemoved());
            if (!sneaking) {
                test.assertTrue(arrows.isEmpty() && SkeletonArmsFixtures.arrowsFired(f) == before[0], "A standing click looses nothing");
                test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), before[1], "A standing click is no reserve arrow");
                return;
            }
            test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), before[1] + 1, "A sneaking click looses a reserve arrow");
            test.assertValueEqual(arrows.size(), 1, "One click, one arrow");
            check.accept(new SkeletonArmsFixtures.Shot(arrows.getFirst(), arrows.getFirst().getDeltaMovement().length(),
                    player.getCooldowns().isOnCooldown(player.getMainHandItem())));
            arrows.forEach(AbstractArrow::discard);
        });
    }

    /**
     * Resumed onto a one-star human after a stay in the camp, the sortie lands with the stock full at the one-star cap,
     * and a reserve arrow adds no rest. A one-star shot otherwise rests: the full draw that follows this in
     * {@link #boughtBowUpgradesShapeTheShotAndTheHeavyBowOverdraws} asserts it off the bow's cooldown.
     * {@link SkeletonArmsFixtures#profile} cannot tell: it leaves the native rest at 0.
     */
    private static void oneStarReserve(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        sequence.thenExecute(() -> test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), HuntPressure.reserveArrows(1),
                "The resumed sortie lands with the one-star stock full"));
        click(test, sequence, f, true, shot -> test.assertFalse(shot.resting(), "A reserve arrow adds no rest"));
        sequence.thenWaitUntil(() -> f.await(!f.session.mutationPending(), "The spending is committed"));
    }

    /** The levels of the experience packets the owner's client received since its packets were last cleared. */
    private static List<Integer> experienceLevels(LobbyRuntimeGameTest.Fixture f) {
        return f.monster.client.packets(ClientboundSetExperiencePacket.class).stream().map(ClientboundSetExperiencePacket::getExperienceLevel).toList();
    }

    /**
     * Gathering (docs/plan/骷髅专武.md §5.2), steady at the top against five stars, after dusk. Each of M's arrows is
     * released facing away from T and, while still at M's bow, hurts T directly through the production damage path, so
     * the hit is surely one: first into T's raised shield, which takes it all, then, past the hurt window, into T.
     * Once the credit is committed, the wallet has gathered exactly one hit on T, weighted by T's five stars, and paid
     * its coins on top of the damage's.
     */
    private static void gatheringPaysForHitsThatLand(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        var before = new AtomicReference<MonsterWallet>();
        float[] health = new float[1];
        sequence.thenExecute(() -> {
            f.allowCombat();
            SkeletonArmsFixtures.stand(f, f.target, f.anchor, -90, 0);
            SkeletonArmsFixtures.stand(f, f.monster, f.anchor.add(RANGE, 0, 0), -90, 0);
            f.target.player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.SHIELD));
            f.target.player.startUsingItem(InteractionHand.OFF_HAND);
            before.set(f.monster.participant().wallet());
        });
        SkeletonArmsFixtures.startDraw(test, sequence, f, -90, 0);
        sequence.thenIdle(25);
        SkeletonArmsFixtures.release(test, sequence, f, false, shot -> {
            var human = f.target.player;
            human.setYRot(-90); human.setYHeadRot(-90);
            test.assertTrue(human.isBlocking(), "T holds its shield up toward M: using " + human.getUseItem() + ", "
                    + human.getTicksUsingItem() + " ticks");
            health[0] = human.getHealth();
            human.hurtServer(f.level, f.level.damageSources().arrow(shot.arrow(), f.monster.player), 4);
            test.assertTrue(human.getHealth() >= health[0], "The shield takes the whole arrow: T keeps " + human.getHealth() + " of " + health[0]);
            human.stopUsingItem();
        });
        // Past the hurt window of the shielded hit, so the next one counts in full.
        sequence.thenIdle(15);
        SkeletonArmsFixtures.startDraw(test, sequence, f, -90, 0);
        sequence.thenIdle(25);
        SkeletonArmsFixtures.release(test, sequence, f, false, shot -> {
            var human = f.target.player;
            test.assertFalse(human.isBlocking(), "T has lowered its shield");
            health[0] = human.getHealth();
            test.assertTrue(human.hurtServer(f.level, f.level.damageSources().arrow(shot.arrow(), f.monster.player), 4), "M's arrow hurts T");
            test.assertTrue(human.getHealth() < health[0], "T loses health: " + human.getHealth() + " of " + health[0]);
        });
        // The credit is buffered on the hit and flushed once the session clock has moved a second past the last flush.
        sequence.thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(1)))
                .thenWaitUntil(() -> f.await(!f.session.damageCredit().pending() && !f.session.mutationPending(), "The hit's credit is committed"))
                .thenExecute(() -> {
                    UUID human = f.target.profile.id();
                    var wallet = f.monster.participant().wallet();
                    var gathered = wallet.sortieGather().get(human);
                    test.assertTrue(gathered != null && gathered.countedMilli() == 1000,
                            "One hit gathered on T, the shielded arrow none: " + wallet.sortieGather());
                    int permille = Bounty.permille(f.round().rules(), 5);
                    test.assertValueEqual(gathered.weightedMilli(), (long) permille, "The gathered hit is weighted by T's five stars");
                    int damagePaid = paid(wallet.sortieDamage(), human) - paid(before.get().sortieDamage(), human);
                    int gatherPaid = gathered.paid() - paid(before.get().sortieGather(), human);
                    test.assertValueEqual(gatherPaid, permille / 1000, "Gathering pays the weighted hit's whole coins");
                    test.assertValueEqual(wallet.coins() - before.get().coins(), damagePaid + gatherPaid,
                            "The wallet gains the damage's coins and the gathered ones: damage " + damagePaid + ", gathered " + gatherPaid);
                });
    }

    private static int paid(Map<UUID, MonsterWallet.DamageCredit> credits, UUID human) {
        var credit = credits.get(human);
        return credit == null ? 0 : credit.paid();
    }

    /**
     * The heavy bow (docs/plan/骷髅专武.md §4.4, §8). M returns to the camp, buys heavy to the top and resumes onto
     * T at five stars: nine seconds of overdraw, and the held breath beside the reserve arrows. M stands 4 blocks east of T,
     * after dusk so the arrows may hit.
     * <ol>
     *   <li>Held to the limit, facing away from T: while held, the owner's experience packets show the charge in
     *   milliseconds, T receives the overdraw's particles and M none, and M hears a chime at Punch I, at the shield
     *   break, at Punch II and at the limit; the arrow leaves at the 5.0 cap, trails crits and is fired from a Punch II copy while the held
     *   bow stays unenchanted; after the release the owner is sent the real experience again.</li>
     *   <li>Half a second of overdraw: a crit trail, no Punch; a second and a half: Punch I.</li>
     *   <li>Three and a half seconds of overdraw into T's raised shield: blocked, T unhurt, the shield disabled; two
     *   seconds: blocked, the shield still up.</li>
     * </ol>
     * Every draw here stands upright, so the held breath never speeds it; {@link #heldBreathBesideTheReserve} sneaks.
     */
    private static void heavyBowOverdraws(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        var heavy = new LinkedHashMap<ShopOffer, Integer>();
        heavy.put(ShopOffer.ARMS_HEAVY, 4);
        SkeletonArmsFixtures.rearm(test, sequence, f, heavy, 8, 5, 2);
        var profile = new AtomicReference<BowProfile>();
        var held = new AtomicReference<net.minecraft.world.item.enchantment.ItemEnchantments>();
        var nativePunch = new AtomicReference<>(0);
        sequence.thenExecute(() -> {
            var bow = SkeletonArmsFixtures.profile(f);
            profile.set(bow);
            // A sortie's bow may be born enchanted, as a native skeleton's; the overdraw must leave it as it was.
            held.set(f.monster.player.getMainHandItem().getEnchantments());
            nativePunch.set(punchOf(f, f.monster.player.getMainHandItem()));
            test.assertValueEqual(bow.fullDrawTicks(), FULL_DRAW, "Every direction at the top draws fully in " + FULL_DRAW + " ticks");
            test.assertValueEqual(bow.overdrawSeconds(), 9.0, "Heavy at the top against five stars overdraws nine seconds");
            test.assertValueEqual(bow.skills(), Set.of(BowSkill.values()), "Heavy at the top brings the held breath beside the reserve arrows");
            var lore = SkeletonArmsFixtures.shownLore(test, f, f.monster.player.getInventory().getSelectedSlot());
            test.assertValueEqual(lore.subList(0, 3), List.of(RESERVE_LINE, BREATH_LINE, GATHER_LINE),
                    "The owner's bow lists all three skills: " + lore);
            f.allowCombat();
            SkeletonArmsFixtures.stand(f, f.target, f.anchor, -90, 0);
            SkeletonArmsFixtures.stand(f, f.monster, f.anchor.add(RANGE, 0, 0), 90, 0);
            f.target.player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.SHIELD));
        });

        // 1. To the limit, facing away from T.
        SkeletonArmsFixtures.startDraw(test, sequence, f, -90, 0);
        sequence.thenExecute(() -> { f.monster.client.clearPackets(); f.target.client.clearPackets(); })
                .thenIdle(100)
                .thenExecute(() -> {
                    var bow = profile.get();
                    var shown = f.monster.client.packets(ClientboundSetExperiencePacket.class);
                    var levels = shown.stream().map(ClientboundSetExperiencePacket::getExperienceLevel).toList();
                    test.assertTrue(shown.stream().filter(p -> p.getExperienceLevel() >= 1000).count() >= 50,
                            "The owner's bar is sent the charge in milliseconds every tick of the overdraw: " + levels);
                    for (int i = 1; i < levels.size(); i++)
                        test.assertTrue(levels.get(i) >= levels.get(i - 1), "The milliseconds only count up: " + levels);
                    var last = shown.getLast();
                    // About 100 ticks held: 1000 for the full draw plus (100 − FULL_DRAW) / 20 seconds of overdraw.
                    test.assertTrue(last.getExperienceLevel() >= bow.chargeMillis(95) && last.getExperienceLevel() <= bow.chargeMillis(105),
                            "The bar reads the charge in milliseconds: " + last.getExperienceLevel() + " for about " + bow.chargeMillis(100));
                    test.assertTrue(last.getExperienceProgress() > 0 && last.getExperienceProgress() < 1,
                            "The bar's fill is how far the overdraw has gone: " + last.getExperienceProgress());
                    test.assertTrue(f.monster.player.experienceLevel < 1000, "The real experience is untouched: " + f.monster.player.experienceLevel);
                    test.assertTrue(overdrawParticles(f.target) > 0, "The other player sees the bow gather particles");
                    test.assertValueEqual(overdrawParticles(f.monster), 0L, "The owner is sent none of its own particles");
                    test.assertValueEqual(chimes(f.monster), 3L, "Past four seconds the owner has heard Punch I, the shield break and Punch II");
                })
                .thenIdle(90);
        SkeletonArmsFixtures.release(test, sequence, f, true, shot -> {
            test.assertTrue(Math.abs(shot.speed() - BowProfile.MAX_VELOCITY) <= BowProfile.MAX_VELOCITY * SPEED_TOLERANCE,
                    "A bow held to its limit looses at the 5.0 cap: " + shot.speed());
            test.assertTrue(shot.arrow().isCritArrow(), "An overdrawn arrow trails crits");
            test.assertValueEqual(punch(f, shot.arrow()), Math.max(2, nativePunch.get()), "Nine seconds of overdraw fire from a Punch II copy");
            test.assertValueEqual(f.monster.player.getMainHandItem().getEnchantments(), held.get(),
                    "The held bow itself keeps the enchantments it was born with, and gains none");
            test.assertValueEqual(chimes(f.monster), 4L, "The limit chimes a fourth time");
        });
        sequence.thenIdle(2).thenExecute(() -> {
            var player = f.monster.player;
            var last = f.monster.client.packets(ClientboundSetExperiencePacket.class).getLast();
            test.assertTrue(last.getExperienceLevel() == player.experienceLevel && last.getExperienceProgress() == player.experienceProgress,
                    "After the release the owner's bar shows the real experience again: " + last.getExperienceLevel() + " / "
                            + last.getExperienceProgress() + " for " + player.experienceLevel + " / " + player.experienceProgress);
        });

        // 2. Short overdraws, facing away from T.
        SkeletonArmsFixtures.fullDrawShot(test, sequence, f, FULL_DRAW + 10, shot -> {
            test.assertTrue(shot.arrow().isCritArrow(), "Half a second of overdraw already trails crits");
            test.assertValueEqual(punch(f, shot.arrow()), nativePunch.get(), "Half a second of overdraw adds no Punch");
        });
        SkeletonArmsFixtures.fullDrawShot(test, sequence, f, FULL_DRAW + 30, shot ->
                test.assertValueEqual(punch(f, shot.arrow()), Math.max(1, nativePunch.get()), "A second and a half of overdraw fire from a Punch I copy"));

        // 3. Into T's raised shield: three and a half seconds of overdraw disable it, two do not.
        shieldShot(test, sequence, f, FULL_DRAW + 70, true);
        sequence.thenExecute(() -> {
            var shield = f.target.player.getOffhandItem();
            f.target.player.getCooldowns().removeCooldown(f.target.player.getCooldowns().getCooldownGroup(shield));
        });
        shieldShot(test, sequence, f, FULL_DRAW + 40, false);
    }

    /**
     * The held breath beside the reserve arrows (docs/plan/骷髅专武.md §5, §5.1, §5.3), every direction at the top against
     * five stars, M facing away from T. The rearmed sortie landed with the five-star stock full. M draws while sneaking:
     * the owner's bar reads about twice the charge the ticks held alone would bring. Released still sneaking, the
     * overdrawn arrow leaves as drawn, crits and all, and spends no reserve arrow.
     */
    private static void heldBreathBesideTheReserve(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        int held = 40;
        int[] reserve = new int[1];
        sequence.thenExecute(() -> {
            test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), HuntPressure.reserveArrows(5), "The rearmed sortie lands with the stock full");
            test.assertValueEqual(SkeletonArmsFixtures.ninthSlot(f).getCount(), HuntPressure.reserveArrows(5), "The reserve arrow shows the full stock");
        });
        SkeletonArmsFixtures.startDraw(test, sequence, f, -90, 0);
        sequence.thenExecute(() -> { f.monster.player.setShiftKeyDown(true); f.monster.client.clearPackets(); })
                .thenIdle(held)
                .thenExecute(() -> {
                    var bow = SkeletonArmsFixtures.profile(f);
                    var player = f.monster.player;
                    var levels = experienceLevels(f);
                    test.assertTrue(!levels.isEmpty() && levels.getLast() >= bow.chargeMillis(held * 1.8),
                            "Sneaking with the held breath, " + held + " ticks charge about twice as far: " + levels);
                    int before = SkeletonArmsFixtures.arrowsFired(f);
                    reserve[0] = SkeletonArmsFixtures.reserveArrowsFired(f);
                    MonsterBow.release(player);
                    player.setShiftKeyDown(false);
                    test.assertValueEqual(SkeletonArmsFixtures.arrowsFired(f), before + 1, "The sneaking release looses its own arrow at once");
                    test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), reserve[0], "A full draw is no reserve arrow");
                    test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), HuntPressure.reserveArrows(5), "It spends none");
                    var arrows = f.level.getEntitiesOfClass(AbstractArrow.class, player.getBoundingBox().inflate(4),
                            arrow -> arrow.getOwner() == player && !arrow.isRemoved());
                    test.assertTrue(arrows.size() == 1 && arrows.getFirst().isCritArrow(), "The arrow keeps its overdraw");
                    arrows.forEach(AbstractArrow::discard);
                })
                .thenIdle(2);
    }

    /**
     * A sneaking click at the top (docs/plan/骷髅专武.md §5.1), every direction at the top against five stars: the held
     * breath draws the bow fully within two sneaking ticks, yet a release {@link BowProfile#CLICK_TICKS} ticks or fewer
     * after the press is a click and looses a reserve arrow, without the assault upgrade's added spread. Held sneaking
     * past that to the full draw, the release is the ordinary arrow and spends none.
     */
    private static void aClickIsAReserveArrowHoweverFarItDrew(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        int[] before = new int[3];
        sequence.thenExecute(() -> {
            var bow = SkeletonArmsFixtures.profile(f);
            test.assertTrue(bow.fullyDrawn(bow.charge(2, 2 * (bow.chargeRate(true) - 1))),
                    "Two sneaking ticks draw the bow fully at the top: " + bow.fullDrawTicks() + " ticks, ×" + bow.chargeRate(true));
            test.assertValueEqual(bow.quiverShot().spread(), bow.quiverSpread(), "A reserve arrow leaves without the added spread");
        });
        SkeletonArmsFixtures.startDraw(test, sequence, f, -90, 0);
        sequence.thenExecute(() -> f.monster.player.setShiftKeyDown(true)).thenIdle(2).thenExecute(() -> {
            var player = f.monster.player;
            before[0] = SkeletonArmsFixtures.arrowsFired(f); before[1] = SkeletonArmsFixtures.reserveArrowsFired(f);
            before[2] = SkeletonArmsFixtures.reserveLeft(f);
            MonsterBow.release(player);
            player.setShiftKeyDown(false);
            test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), before[1] + 1, "A two-tick sneaking click looses a reserve arrow");
            test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), before[2] - 1, "and spends one");
            var arrows = f.level.getEntitiesOfClass(AbstractArrow.class, player.getBoundingBox().inflate(4),
                    arrow -> arrow.getOwner() == player && !arrow.isRemoved());
            test.assertValueEqual(arrows.size(), 1, "One click, one arrow");
            var quiver = SkeletonArmsFixtures.profile(f).quiverShot();
            double speed = arrows.getFirst().getDeltaMovement().length();
            test.assertTrue(Math.abs(speed - quiver.velocity()) <= quiver.velocity() * SPEED_TOLERANCE,
                    "It leaves as a reserve arrow at " + quiver.velocity() + ": " + speed);
            test.assertFalse(player.getCooldowns().isOnCooldown(player.getMainHandItem()), "A reserve arrow adds no rest");
            arrows.forEach(AbstractArrow::discard);
        });
        SkeletonArmsFixtures.startDraw(test, sequence, f, -90, 0);
        sequence.thenExecute(() -> f.monster.player.setShiftKeyDown(true)).thenIdle(BowProfile.CLICK_TICKS + 2).thenExecute(() -> {
            var player = f.monster.player;
            before[0] = SkeletonArmsFixtures.arrowsFired(f); before[1] = SkeletonArmsFixtures.reserveArrowsFired(f);
            before[2] = SkeletonArmsFixtures.reserveLeft(f);
            MonsterBow.release(player);
            player.setShiftKeyDown(false);
            test.assertValueEqual(SkeletonArmsFixtures.arrowsFired(f), before[0] + 1, "Held past a click to the full draw, it looses its arrow");
            test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), before[1], "It is no reserve arrow");
            test.assertValueEqual(SkeletonArmsFixtures.reserveLeft(f), before[2], "It spends none");
            f.level.getEntitiesOfClass(AbstractArrow.class, player.getBoundingBox().inflate(4), arrow -> arrow.getOwner() == player)
                    .forEach(AbstractArrow::discard);
            player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(player.getMainHandItem()));
        }).thenWaitUntil(() -> f.await(!f.session.mutationPending(), "The spending is committed"));
    }

    /**
     * The sortie bow drawn in the main hand and a picked-up bow in the offhand, swapped and let go in the same tick: the
     * native swap stops the use ({@code ServerGamePacketListenerImpl.handlePlayerAction}), so the release looses
     * nothing, least of all the sortie bow's draw from the plain one. A plain bow put into the drawing hand without the
     * use stopping looses nothing either. Either way the draw is over.
     */
    private static void aSwappedBowLoosesNothing(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        int[] before = new int[2];
        var own = new AtomicReference<ItemStack>();
        sequence.thenExecute(() -> f.monster.player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.BOW)));
        SkeletonArmsFixtures.startDraw(test, sequence, f, -90, 0);
        sequence.thenIdle(FULL_DRAW + 10).thenExecute(() -> {
            var player = f.monster.player;
            before[0] = SkeletonArmsFixtures.arrowsFired(f); before[1] = SkeletonArmsFixtures.reserveArrowsFired(f);
            // As the native SWAP_ITEM_WITH_OFFHAND does.
            var offhand = player.getItemInHand(InteractionHand.OFF_HAND);
            player.setItemInHand(InteractionHand.OFF_HAND, player.getItemInHand(InteractionHand.MAIN_HAND));
            player.setItemInHand(InteractionHand.MAIN_HAND, offhand);
            player.stopUsingItem();
            MonsterBow.release(player);
            test.assertValueEqual(SkeletonArmsFixtures.arrowsFired(f), before[0], "Released after the swap, nothing is loosed");
            test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), before[1], "nor a reserve arrow");
            test.assertFalse(MonsterRoles.performingSkill(player), "The draw is over");
            // Swapped back, the sortie bow draws again; then a plain bow takes its place while the use goes on.
            offhand = player.getItemInHand(InteractionHand.OFF_HAND);
            player.setItemInHand(InteractionHand.OFF_HAND, player.getItemInHand(InteractionHand.MAIN_HAND));
            player.setItemInHand(InteractionHand.MAIN_HAND, offhand);
            own.set(offhand);
        });
        SkeletonArmsFixtures.startDraw(test, sequence, f, -90, 0);
        sequence.thenIdle(FULL_DRAW + 10).thenExecute(() -> {
            var player = f.monster.player;
            player.setItemInHand(InteractionHand.MAIN_HAND, player.getItemInHand(InteractionHand.OFF_HAND));
            player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
            test.assertTrue(player.isUsingItem(), "The use goes on with another bow in hand");
            MonsterBow.release(player);
            test.assertValueEqual(SkeletonArmsFixtures.arrowsFired(f), before[0], "The sortie bow's draw is not loosed from a plain bow");
            test.assertFalse(MonsterRoles.performingSkill(player), "The draw is over");
            player.setItemInHand(InteractionHand.MAIN_HAND, own.get());
            player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(player.getMainHandItem()));
        }).thenIdle(2);
    }

    /** What fills M's every free slot, and its hotbar's last, before the return ({@link #aFullBodyParkedOverTheNinthSlot}). */
    private static final String FILLER = "gametest_filler";

    /**
     * M fills its whole inventory with its own items, its hotbar's last slot too, so the reserve arrow has nowhere to go,
     * and parks like that: a body with no reserve arrow item shoots no reserve arrow, whatever its stock.
     */
    private static void aFullBodyParkedOverTheNinthSlot(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        sequence.thenExecute(() -> {
            var player = f.monster.player;
            var inventory = player.getInventory();
            inventory.setItem(MonsterReserveArrow.SLOT, ItemStack.EMPTY);
            for (int i = 0; i < net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE; i++)
                if (inventory.getItem(i).isEmpty()) inventory.setItem(i, dev.rushorrot.monster.MonsterItems.bind(player, new ItemStack(Items.STICK), FILLER));
        }).thenIdle(2).thenExecute(() -> {
            var player = f.monster.player;
            test.assertTrue(SkeletonArmsFixtures.ninthSlot(f).is(Items.STICK), "Nowhere to put it back: the stick stays in the last slot");
            test.assertTrue(SkeletonArmsFixtures.reserveLeft(f) > 0, "The stock still has arrows");
            int fired = SkeletonArmsFixtures.reserveArrowsFired(f);
            player.getCooldowns().addCooldown(player.getMainHandItem(), 100);
            player.setShiftKeyDown(true);
            MonsterRoles.useControl(player, InteractionHand.MAIN_HAND);
            player.setShiftKeyDown(false);
            player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(player.getMainHandItem()));
            test.assertValueEqual(SkeletonArmsFixtures.reserveArrowsFired(f), fired, "Without the reserve arrow item no reserve arrow is loosed");
        });
    }

    /**
     * Resumed from a body parked full with something in its hotbar's last slot, the reserve arrow has that slot from the
     * deployment on; what was parked there and finds no other room is not issued, as any resumed item without room.
     */
    private static void theResumedBodyKeepsTheNinthSlotForTheReserveArrow(GameTestHelper test, GameTestSequence sequence,
                                                                         LobbyRuntimeGameTest.Fixture f) {
        sequence.thenExecute(() -> {
            var player = f.monster.player;
            test.assertTrue(MonsterReserveArrow.is(player, SkeletonArmsFixtures.ninthSlot(f)),
                    "The resumed body's last hotbar slot holds the reserve arrow: " + SkeletonArmsFixtures.ninthSlot(f));
            // Clear the fillers so the rest of the test has room.
            var inventory = player.getInventory();
            for (int i = 0; i < inventory.getContainerSize(); i++)
                if (dev.rushorrot.monster.MonsterItems.matches(player, inventory.getItem(i), FILLER)) inventory.setItem(i, ItemStack.EMPTY);
        });
    }

    /** T raises its shield facing M, and M, held for {@code drawTicks}, shoots into it; T is never hurt. */
    private static void shieldShot(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f, int drawTicks, boolean breaks) {
        float[] health = new float[1];
        sequence.thenExecute(() -> {
            SkeletonArmsFixtures.stand(f, f.target, f.anchor, -90, 0);
            f.target.player.startUsingItem(InteractionHand.OFF_HAND);
        });
        // Aimed a little down, at T's chest.
        SkeletonArmsFixtures.startDraw(test, sequence, f, 90, 5);
        sequence.thenIdle(drawTicks).thenExecute(() -> {
            var human = f.target.player;
            human.setYRot(-90); human.setYHeadRot(-90);
            test.assertTrue(human.isBlocking(), "T holds its shield up toward M: using " + human.getUseItem() + ", "
                    + human.getTicksUsingItem() + " ticks");
            health[0] = human.getHealth();
        });
        SkeletonArmsFixtures.release(test, sequence, f, false, shot ->
                test.assertValueEqual(shot.arrow().entityTags().contains("ror.shot-shield-breaker"), breaks,
                        "Overdrawn " + (drawTicks - FULL_DRAW) / 20.0 + " seconds, the arrow breaks shields: " + breaks));
        sequence.thenIdle(5).thenExecute(() -> {
            var human = f.target.player;
            test.assertTrue(human.getHealth() >= health[0], "The shield blocks the arrow: T keeps " + human.getHealth() + " of " + health[0]);
            test.assertValueEqual(human.getCooldowns().isOnCooldown(human.getOffhandItem()), breaks,
                    breaks ? "Three seconds of overdraw and more disable the shield as an axe would" : "Two seconds of overdraw leave the shield up");
            if (!breaks) test.assertTrue(human.isBlocking(), "The shield is still raised");
            human.stopUsingItem();
        });
    }

    /** The Punch level of the copy {@code arrow} was fired from. */
    private static int punch(LobbyRuntimeGameTest.Fixture f, AbstractArrow arrow) {
        var weapon = arrow.getWeaponItem();
        return weapon == null ? 0 : punchOf(f, weapon);
    }

    private static int punchOf(LobbyRuntimeGameTest.Fixture f, ItemStack weapon) {
        var punch = f.level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.PUNCH);
        return weapon.getEnchantments().getLevel(punch);
    }

    /** The overdraw's particle packets {@code peer}'s client received. */
    private static long overdrawParticles(LobbyRuntimeGameTest.Fixture.Peer peer) {
        return peer.client.packets(ClientboundLevelParticlesPacket.class).stream()
                .filter(packet -> packet.particle().getType() == ParticleTypes.ENCHANTED_HIT).count();
    }

    /** The overdraw's threshold chimes {@code peer}'s client received. */
    private static long chimes(LobbyRuntimeGameTest.Fixture.Peer peer) {
        return peer.client.packets(ClientboundSoundPacket.class).stream()
                .filter(packet -> packet.getSound().value() == SoundEvents.NOTE_BLOCK_PLING.value()).count();
    }
}
