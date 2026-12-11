package dev.rushorrot.gametest;

import dev.rushorrot.core.round.BowArms;
import dev.rushorrot.core.round.BowProfile;
import dev.rushorrot.core.round.BowSkill;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.monster.MonsterRoles;
import java.util.LinkedHashMap;
import java.util.Set;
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
    /** Full speed of a full draw: the steady upgrade's gain over a native arrow, scaled by the sortie's tier. */
    private static double fullDrawSpeed(int tier) {
        return BowProfile.BASE_VELOCITY + 1.6 * dev.rushorrot.core.round.HuntPressure.armsShare(tier);
    }
    /** The shot's spread moves its speed by a few percent (Projectile.getMovementToShoot); the tiers are 30% apart. */
    private static final double SPEED_TOLERANCE = .08;

    /**
     * Steady and assault both at the top, bought through the shared ladder. Against five stars a full draw leaves at
     * about 3.2 and the bow never rests; the owner's bow lists the levels and the full share, and other players see the
     * bow glint while the real stack stays plain. Then the heavy bow's overdraw, bought during a return to the camp
     * ({@link #heavyBowOverdraws}): a dedicated storage holds one formal round, so it goes on in the same round. Last,
     * resumed onto a one-star human the same bow brings 40% of each gain: about 2.24, and it rests after the shot.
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
        heavyBowOverdraws(test, sequence, f);
        SkeletonArmsFixtures.returnAndResume(test, sequence, f, 1, 3);
        // The heavy bow is at the top by now and a one-star draw is full after 12 ticks: held just past that, the arrow
        // has next to no overdraw, so the speed is still the steady upgrade's share.
        SkeletonArmsFixtures.fullDrawShot(test, sequence, f, ONE_STAR_HOLD, shot -> {
            double expected = SkeletonArmsFixtures.profile(f).shot(ONE_STAR_HOLD).velocity();
            test.assertTrue(Math.abs(expected - fullDrawSpeed(1)) < 0.05, "A one-star full draw is about 1.6 + 1.6 × 0.4: " + expected);
            test.assertTrue(Math.abs(shot.speed() - expected) <= expected * SPEED_TOLERANCE,
                    "A one-star full draw leaves at about " + expected + ": " + shot.speed());
            test.assertTrue(shot.resting(), "Against one star the assault upgrade leaves part of the rest");
        });
        sequence.thenSucceed();
    }

    /** Ticks the one-star shot is held: one past the 12 its full draw takes with every direction at the top. */
    private static final int ONE_STAR_HOLD = new BowArms(5, 5, 5, Set.of()).profile(20, 0, 2, 1).fullDrawTicks() + 1;
    /** The full draw of every direction at the top against five stars, which the heavy bow's draws below count from. */
    private static final int FULL_DRAW = new BowArms(5, 5, 5, Set.of()).profile(20, 0, 2, 5).fullDrawTicks();
    /** M stands this far east of T, so an arrow aimed at T arrives within a tick or two and a few degrees of spread still hit. */
    private static final double RANGE = 4;

    /**
     * The heavy bow (docs/plan/骷髅专武.md §4.4, §8). M returns to the camp, buys heavy to the top and resumes onto
     * T at five stars: nine seconds of overdraw, and no held breath, as the quiver came first. M stands 4 blocks east of
     * T, after dusk so the arrows may hit.
     * <ol>
     *   <li>Held to the limit, facing away from T: while held, the owner's experience packets show the charge in
     *   milliseconds, T receives the overdraw's particles and M none, and M hears a chime at Punch I, at Punch II and
     *   at the limit; the arrow leaves at the 5.0 cap, trails crits and is fired from a Punch II copy while the held
     *   bow stays unenchanted; after the release the owner is sent the real experience again.</li>
     *   <li>Half a second of overdraw: a crit trail, no Punch; a second and a half: Punch I.</li>
     *   <li>Five seconds of overdraw into T's raised shield: blocked, T unhurt, the shield disabled; two seconds: blocked,
     *   the shield still up.</li>
     * </ol>
     * The held breath (sneaking charges twice as fast) cannot be reached here: assault reached the top first in this
     * round, and a monster keeps only the first sneaking skill. Its charge is covered by BowProfileTest.
     */
    private static void heavyBowOverdraws(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        var heavy = new LinkedHashMap<ShopOffer, Integer>();
        heavy.put(ShopOffer.ARMS_HEAVY, 4);
        SkeletonArmsFixtures.rearm(test, sequence, f, heavy, 8, 5, 2);
        var profile = new AtomicReference<BowProfile>();
        sequence.thenExecute(() -> {
            var bow = SkeletonArmsFixtures.profile(f);
            profile.set(bow);
            test.assertValueEqual(bow.fullDrawTicks(), FULL_DRAW, "Every direction at the top draws fully in " + FULL_DRAW + " ticks");
            test.assertValueEqual(bow.overdrawSeconds(), 9.0, "Heavy at the top against five stars overdraws nine seconds");
            test.assertTrue(bow.has(BowSkill.QUIVER) && !bow.has(BowSkill.BREATH), "The quiver came first, so no held breath: " + bow.skills());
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
                    test.assertValueEqual(chimes(f.monster), 2L, "Past four seconds the owner has heard Punch I and Punch II");
                })
                .thenIdle(90);
        SkeletonArmsFixtures.release(test, sequence, f, true, shot -> {
            test.assertTrue(Math.abs(shot.speed() - BowProfile.MAX_VELOCITY) <= BowProfile.MAX_VELOCITY * SPEED_TOLERANCE,
                    "A bow held to its limit looses at the 5.0 cap: " + shot.speed());
            test.assertTrue(shot.arrow().isCritArrow(), "An overdrawn arrow trails crits");
            test.assertValueEqual(punch(f, shot.arrow()), 2, "Nine seconds of overdraw fire from a Punch II copy");
            test.assertFalse(f.monster.player.getMainHandItem().isEnchanted(), "The held bow itself stays unenchanted");
            test.assertValueEqual(chimes(f.monster), 3L, "The limit chimes a third time");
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
            test.assertValueEqual(punch(f, shot.arrow()), 0, "Half a second of overdraw has no Punch");
        });
        SkeletonArmsFixtures.fullDrawShot(test, sequence, f, FULL_DRAW + 30, shot ->
                test.assertValueEqual(punch(f, shot.arrow()), 1, "A second and a half of overdraw fire from a Punch I copy"));

        // 3. Into T's raised shield: five seconds of overdraw disable it, two do not.
        shieldShot(test, sequence, f, FULL_DRAW + 100, true);
        sequence.thenExecute(() -> {
            var shield = f.target.player.getOffhandItem();
            f.target.player.getCooldowns().removeCooldown(f.target.player.getCooldowns().getCooldownGroup(shield));
        });
        shieldShot(test, sequence, f, FULL_DRAW + 40, false);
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
                    breaks ? "Five seconds of overdraw disable the shield as an axe would" : "Two seconds of overdraw leave the shield up");
            if (!breaks) test.assertTrue(human.isBlocking(), "The shield is still raised");
            human.stopUsingItem();
        });
    }

    /** The Punch level of the copy {@code arrow} was fired from. */
    private static int punch(LobbyRuntimeGameTest.Fixture f, AbstractArrow arrow) {
        var weapon = arrow.getWeaponItem();
        if (weapon == null) return 0;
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
