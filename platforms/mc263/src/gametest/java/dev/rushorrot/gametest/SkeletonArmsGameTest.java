package dev.rushorrot.gametest;

import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.BowArms;
import dev.rushorrot.core.round.BowProfile;
import dev.rushorrot.core.round.BowSkill;
import dev.rushorrot.core.round.HuntPressure;
import dev.rushorrot.core.round.MonsterSkill;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.monster.MonsterBow;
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
    /** Full speed of a full draw with steady at the top, at every tier: a lower tier never changes where an arrow lands. */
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
     * upgraded ({@link #aPlainBowIsNotUpgraded}); the quiver opens, looses and closes ({@link #quiverOpensLoosesAndCloses});
     * gathering pays for a hit on T and not for a shielded one ({@link #gatheringPaysForHitsThatLand}). Then the heavy
     * bow's overdraw, bought during a return to the camp
     * ({@link #heavyBowOverdraws}): a dedicated storage holds one formal round, so it goes on in the same round. With
     * every direction at the top, the held breath and the quiver work together ({@link #heldBreathBesideTheQuiver}). Last,
     * resumed onto a one-star human the same bow lands its arrows as before (§7): a good three seconds of overdraw leave as
     * fast as against five stars and still break a shield, while the draw is slower and the bow rests after the shot.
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
            test.assertTrue(lore.contains("本次追 ★5：伤害提升 100% · 拉弓和间隔的提升 100%"),
                    "The owner's bow states the full shares against five stars: " + lore);
            test.assertValueEqual(lore.subList(0, 3), List.of(QUIVER_LINE, GATHER_LINE, "备箭已就绪"),
                    "The owner's bow lists its skills first, then the quiver's readiness: " + lore);
            test.assertTrue(SkeletonArmsFixtures.glints(MonsterRoles.actualEquipment(player, EquipmentSlot.MAINHAND)),
                    "Other players see the upgraded bow glint");
            test.assertFalse(player.getMainHandItem().has(net.minecraft.core.component.DataComponents.ENCHANTMENT_GLINT_OVERRIDE),
                    "The authoritative bow carries no glint");
        });
        SkeletonArmsFixtures.fullDrawShot(test, sequence, f, 25, shot -> {
            test.assertTrue(Math.abs(shot.speed() - FULL_DRAW_SPEED) <= FULL_DRAW_SPEED * SPEED_TOLERANCE,
                    "A five-star full draw leaves at about 3.2: " + shot.speed());
            test.assertFalse(shot.resting(), "Assault at the top leaves no rest after a shot");
        });
        aPlainBowIsNotUpgraded(test, sequence, f);
        quiverOpensLoosesAndCloses(test, sequence, f);
        gatheringPaysForHitsThatLand(test, sequence, f);
        heavyBowOverdraws(test, sequence, f);
        heldBreathBesideTheQuiver(test, sequence, f);
        SkeletonArmsFixtures.returnAndResume(test, sequence, f, 1, 3);
        // A one-star draw is full after 12 ticks, not 4, and a good three seconds of overdraw past that are what they
        // are against five stars: the steady upgrade's 3.2 plus the overdraw's 1.4 and a little, and a shield break.
        SkeletonArmsFixtures.fullDrawShot(test, sequence, f, ONE_STAR_HOLD, shot -> {
            var bow = SkeletonArmsFixtures.profile(f);
            test.assertValueEqual(bow.fullDrawTicks(), ONE_STAR_HOLD - ONE_STAR_OVERDRAW, "Against one star the draw keeps 40% of its gain");
            test.assertValueEqual(bow.overdrawSeconds(), 9.0, "Heavy at the top overdraws nine seconds against one star too");
            double expected = bow.shot(ONE_STAR_HOLD).velocity();
            test.assertTrue(expected > FULL_DRAW_SPEED + 1.4 && expected < FULL_DRAW_SPEED + 1.5,
                    "A good three seconds of overdraw add a little over 1.4 at any tier: " + expected);
            test.assertTrue(Math.abs(shot.speed() - expected) <= expected * SPEED_TOLERANCE,
                    "A one-star overdrawn arrow leaves at about " + expected + ": " + shot.speed());
            test.assertTrue(shot.arrow().entityTags().contains("ror.shot-shield-breaker"), "Against one star too it breaks shields");
            test.assertTrue(shot.resting(), "Against one star the assault upgrade leaves part of the rest");
        });
        sequence.thenSucceed();
    }

    /** Overdraw of the one-star shot, in ticks: a few past the three seconds from which an arrow breaks a shield. */
    private static final int ONE_STAR_OVERDRAW = 65;
    /** Ticks the one-star shot is held: {@link #ONE_STAR_OVERDRAW} past the 12 its full draw takes with every direction at the top. */
    private static final int ONE_STAR_HOLD = new BowArms(5, 5, 5).profile(20, 0, 2, 1).fullDrawTicks() + ONE_STAR_OVERDRAW;
    /** The full draw of every direction at the top against five stars, which the heavy bow's draws below count from. */
    private static final int FULL_DRAW = new BowArms(5, 5, 5).profile(20, 0, 2, 5).fullDrawTicks();
    /** M stands this far east of T, so an arrow aimed at T arrives within a tick or two and a few degrees of spread still hit. */
    private static final double RANGE = 4;
    /** The skill lines of a bow with the quiver and gathering (docs/plan/骷髅专武.md §8). */
    private static final String QUIVER_LINE = "备箭：潜行时拉满弓松手，5 秒内右键连射，共 5 支", GATHER_LINE = "采集：射中人类额外获得怪物币",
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
     * The quiver (docs/plan/骷髅专武.md §5.1), assault at the top against five stars, M facing away from T.
     * <ol>
     *   <li>A sneaking full draw looses its arrow at once and, once the round has reserved the cooldown (the tier's rest
     *   plus the window), opens the quiver: the bow takes the window's item cooldown, the owner's bar reads 4.</li>
     *   <li>Each use in the window looses one more arrow without drawing, a second use in the same tick none; the fifth
     *   arrow closes it: the cooldown comes off the bow (no rest at five stars), the bar shows the real experience, and
     *   the next use draws the bow as usual.</li>
     *   <li>While the quiver cools down, a sneaking full draw is one arrow and opens nothing.</li>
     *   <li>Once ready again, a quiver left alone closes by itself after {@link BowProfile#QUIVER_TICKS}.</li>
     * </ol>
     */
    private static void quiverOpensLoosesAndCloses(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        int[] opened = new int[1];
        sequence.thenExecute(() -> {
            SkeletonArmsFixtures.stand(f, f.target, f.anchor, -90, 0);
            SkeletonArmsFixtures.stand(f, f.monster, f.anchor.add(RANGE, 0, 0), -90, 0);
        });

        // 1. Opening.
        sneakingFullDraw(test, sequence, f);
        sequence.thenWaitUntil(() -> f.await(SkeletonArmsFixtures.quiverLeft(f) == 4, "The quiver opens once the round reserved it"))
                .thenExecute(() -> {
                    var player = f.monster.player;
                    test.assertTrue(player.getCooldowns().isOnCooldown(player.getMainHandItem()),
                            "The open quiver puts the window's cooldown on the bow");
                    var levels = experienceLevels(f);
                    test.assertTrue(!levels.isEmpty() && levels.getLast() == BowProfile.QUIVER_ARROWS - 1,
                            "The owner's bar reads the arrows left: " + levels);
                    test.assertTrue(MonsterBow.raised(player), "The native body holds its bow raised while the quiver is open");
                    long readyAt = f.monster.participant().monsterSkillReadyAtMillis().getOrDefault(MonsterSkill.SKELETON_QUIVER, 0L);
                    long left = readyAt - System.currentTimeMillis();
                    long expected = HuntPressure.quiverCooldownMillis(5) + MonsterSkill.QUIVER_WINDOW_MILLIS;
                    test.assertTrue(left > expected - 3_000 && left <= expected,
                            "The round reserved the five-star rest and the window, " + expected + " ms: " + left + " ms left");
                });

        // 2. Four more arrows, one use each; the fifth closes the window.
        for (int arrow = 2; arrow <= BowProfile.QUIVER_ARROWS; arrow++) {
            boolean last = arrow == BowProfile.QUIVER_ARROWS;
            int left = BowProfile.QUIVER_ARROWS - arrow;
            sequence.thenIdle(1).thenExecute(() -> {
                var player = f.monster.player;
                int before = SkeletonArmsFixtures.arrowsFired(f);
                test.assertTrue(MonsterRoles.useControl(player, InteractionHand.MAIN_HAND), "A use in the open quiver looses an arrow");
                test.assertValueEqual(SkeletonArmsFixtures.arrowsFired(f), before + 1, "One use, one arrow at once");
                test.assertFalse(player.isUsingItem(), "The quiver never draws the bow");
                test.assertValueEqual(SkeletonArmsFixtures.quiverLeft(f), left, "Arrows left in the quiver");
                if (!last) {
                    test.assertFalse(MonsterRoles.useControl(player, InteractionHand.MAIN_HAND), "A second use in the same tick looses nothing");
                    test.assertValueEqual(SkeletonArmsFixtures.arrowsFired(f), before + 1, "At most one quiver arrow a tick");
                    var levels = experienceLevels(f);
                    test.assertValueEqual(levels.getLast(), left, "The owner's bar counts down the arrows left: " + levels);
                    return;
                }
                test.assertFalse(player.getCooldowns().isOnCooldown(player.getMainHandItem()),
                        "The fifth arrow closes the quiver and its cooldown comes off the bow; five stars leave no rest");
                var shown = f.monster.client.packets(ClientboundSetExperiencePacket.class).getLast();
                test.assertTrue(shown.getExperienceLevel() == player.experienceLevel && shown.getExperienceProgress() == player.experienceProgress,
                        "The owner's bar shows the real experience again: " + shown.getExperienceLevel() + " / "
                                + shown.getExperienceProgress() + " for " + player.experienceLevel + " / " + player.experienceProgress);
                test.assertTrue(MonsterRoles.useControl(player, InteractionHand.MAIN_HAND) && player.isUsingItem(),
                        "After the quiver a use draws the bow as usual");
                // Let go at once: too weak to loose anything.
                MonsterBow.release(player);
                test.assertValueEqual(SkeletonArmsFixtures.arrowsFired(f), before + 1, "A release at once looses nothing");
            });
        }

        // 3. Cooling down: one arrow, nothing opens.
        sneakingFullDraw(test, sequence, f);
        sequence.thenExecute(() -> test.assertFalse(MonsterRoundRuntime.casting(f.monster.player), "A cooling quiver asks the round for nothing"))
                .thenIdle(2)
                .thenExecute(() -> test.assertValueEqual(SkeletonArmsFixtures.quiverLeft(f), 0, "A cooling quiver does not open"));

        // 4. Ready again, the quiver left alone closes when its time is up.
        sequence.thenWaitUntil(() -> {
            long left = MonsterRoundRuntime.skillRemaining(f.monster.player, MonsterSkill.SKELETON_QUIVER).orElse(0);
            // The cooldown runs on wall time: slow the ticks down rather than spend the test's tick budget on it.
            if (left > 0) java.util.concurrent.locks.LockSupport.parkNanos(Math.min(left, 50) * 1_000_000L);
            test.assertValueEqual(left, 0L, "The quiver's cooldown has run out");
        });
        sneakingFullDraw(test, sequence, f);
        sequence.thenWaitUntil(() -> f.await(SkeletonArmsFixtures.quiverLeft(f) == 4, "The quiver opens again"))
                .thenExecute(() -> opened[0] = f.server.getTickCount())
                .thenIdle(BowProfile.QUIVER_TICKS - 10)
                .thenExecute(() -> {
                    var player = f.monster.player;
                    test.assertValueEqual(SkeletonArmsFixtures.quiverLeft(f), 4, "Left alone, the quiver stays open until its time is up");
                    test.assertTrue(player.getCooldowns().isOnCooldown(player.getMainHandItem()), "The window's cooldown is still on the bow");
                    var shown = f.monster.client.packets(ClientboundSetExperiencePacket.class).getLast();
                    test.assertTrue(shown.getExperienceLevel() == 4 && shown.getExperienceProgress() < 0.2F,
                            "The bar's fill runs down with the time left: " + shown.getExperienceLevel() + " / " + shown.getExperienceProgress());
                })
                .thenWaitUntil(() -> f.await(SkeletonArmsFixtures.quiverLeft(f) == 0, "The quiver closes when its time is up"))
                .thenExecute(() -> {
                    var player = f.monster.player;
                    int after = f.server.getTickCount() - opened[0];
                    test.assertTrue(after >= BowProfile.QUIVER_TICKS - 1 && after <= BowProfile.QUIVER_TICKS + 1,
                            "The quiver closes " + BowProfile.QUIVER_TICKS + " ticks after it opened: " + after);
                    test.assertFalse(player.getCooldowns().isOnCooldown(player.getMainHandItem()), "The window's cooldown comes off the bow");
                    var shown = f.monster.client.packets(ClientboundSetExperiencePacket.class).getLast();
                    test.assertTrue(shown.getExperienceLevel() == player.experienceLevel && shown.getExperienceProgress() == player.experienceProgress,
                            "The owner's bar shows the real experience again: " + shown.getExperienceLevel() + " / " + shown.getExperienceProgress());
                    test.assertFalse(MonsterBow.raised(player), "The native body lowers its bow");
                });
    }

    /**
     * M draws fully facing away from T and releases while sneaking; the released arrow leaves at once whatever the
     * quiver does. The owner's packets are cleared first, so the experience bar read afterwards is this release's.
     */
    private static void sneakingFullDraw(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        SkeletonArmsFixtures.startDraw(test, sequence, f, -90, 0);
        sequence.thenIdle(25).thenExecute(() -> {
            var player = f.monster.player;
            f.monster.client.clearPackets();
            int before = SkeletonArmsFixtures.arrowsFired(f);
            player.setShiftKeyDown(true);
            MonsterBow.release(player);
            player.setShiftKeyDown(false);
            test.assertValueEqual(SkeletonArmsFixtures.arrowsFired(f), before + 1, "A sneaking full draw looses its own arrow at once");
        });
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
                .thenWaitUntil(() -> f.await(!f.session.damageCreditPending() && !f.session.mutationPending(), "The hit's credit is committed"))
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
     * T at five stars: nine seconds of overdraw, and the held breath beside the quiver. M stands 4 blocks east of T,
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
     * Every draw here stands upright, so the held breath never speeds it; {@link #heldBreathBesideTheQuiver} sneaks.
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
            test.assertValueEqual(bow.skills(), Set.of(BowSkill.values()), "Heavy at the top brings the held breath beside the quiver");
            var lore = SkeletonArmsFixtures.shownLore(test, f, f.monster.player.getInventory().getSelectedSlot());
            test.assertValueEqual(lore.subList(0, 3), List.of(QUIVER_LINE, BREATH_LINE, GATHER_LINE),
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
     * The held breath beside the quiver (docs/plan/骷髅专武.md §5, §5.3), every direction at the top against five stars,
     * M facing away from T. Once the quiver is ready again, M draws while sneaking: the owner's bar reads about twice
     * the charge the ticks held alone would bring. Released still sneaking, the overdrawn arrow leaves as drawn, crits
     * and all, and opens the quiver; its four arrows then close it again, leaving the bow as the later steps expect.
     */
    private static void heldBreathBesideTheQuiver(GameTestHelper test, GameTestSequence sequence, LobbyRuntimeGameTest.Fixture f) {
        int held = 40;
        sequence.thenWaitUntil(() -> {
            long left = MonsterRoundRuntime.skillRemaining(f.monster.player, MonsterSkill.SKELETON_QUIVER).orElse(0);
            // The cooldown runs on wall time: slow the ticks down rather than spend the test's tick budget on it.
            if (left > 0) java.util.concurrent.locks.LockSupport.parkNanos(Math.min(left, 50) * 1_000_000L);
            test.assertValueEqual(left, 0L, "The quiver's cooldown has run out");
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
                    MonsterBow.release(player);
                    player.setShiftKeyDown(false);
                    test.assertValueEqual(SkeletonArmsFixtures.arrowsFired(f), before + 1, "The sneaking release looses its own arrow at once");
                    var arrows = f.level.getEntitiesOfClass(AbstractArrow.class, player.getBoundingBox().inflate(4),
                            arrow -> arrow.getOwner() == player && !arrow.isRemoved());
                    test.assertTrue(arrows.size() == 1 && arrows.getFirst().isCritArrow(), "The quiver's first arrow keeps its overdraw");
                    arrows.forEach(AbstractArrow::discard);
                })
                .thenWaitUntil(() -> f.await(SkeletonArmsFixtures.quiverLeft(f) == BowProfile.QUIVER_ARROWS - 1,
                        "A sneaking release of an overdrawn draw opens the quiver"));
        for (int arrow = 2; arrow <= BowProfile.QUIVER_ARROWS; arrow++)
            sequence.thenIdle(1).thenExecute(() ->
                    test.assertTrue(MonsterRoles.useControl(f.monster.player, InteractionHand.MAIN_HAND), "A use in the open quiver looses an arrow"));
        sequence.thenExecute(() -> test.assertValueEqual(SkeletonArmsFixtures.quiverLeft(f), 0, "Its last arrow closes the quiver"))
                .thenIdle(2);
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
