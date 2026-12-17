package dev.rushorrot.monster;

import static dev.rushorrot.gametest.MonsterRoleGameTest.actor;
import static dev.rushorrot.gametest.MonsterRoleGameTest.remove;
import static dev.rushorrot.monster.MonsterDifficultyFixtures.*;

import dev.rushorrot.gametest.DifficultyProbe;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.monster.mixin.MonsterArrowAccessor;
import dev.rushorrot.monster.mixin.MonsterSkeletonAccessor;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.hurtingprojectile.WitherSkull;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * How far the monster side's difficulty reaches ({@link MonsterDifficulty}): through the world's own entity ticks,
 * vehicle and rider apart; on what its creatures loose, after the shooter is gone; on creatures a soulcatcher lets out;
 * onto what a wild blow leaves on a monster; and into the arrows a skeleton player's native model rolls.
 */
public final class MonsterDifficultyReachGameTest {
    /** A wither skull's wither on hard, 40 seconds, and on normal, 10 (WitherSkull.onHitEntity). */
    private static final int HARD_WITHER = 40 * 20, NORMAL_WITHER = 10 * 20;

    /** Ticks {@code skull} through {@code ServerLevel.tickNonPassenger}, as the world does, until it hits or 20 ticks pass. */
    private static void fly(ServerLevel level, WitherSkull skull) {
        for (int tick = 0; tick < 20 && !skull.isRemoved(); tick++) level.tickNonPassenger(skull);
        if (!skull.isRemoved()) skull.discard();
    }

    /** A skull loosed by {@code owner}, a block and a half in front of {@code victim}'s chest and flying at it. */
    private static WitherSkull skull(ServerLevel level, Entity owner, LivingEntity victim) {
        var skull = EntityTypes.WITHER_SKULL.create(level, EntitySpawnReason.COMMAND);
        skull.setOwner(owner);
        skull.snapTo(victim.getX(), victim.getY() + 1, victim.getZ() - 1.5);
        skull.setDeltaMovement(0, 0, .5);
        return skull;
    }

    /** The ticks left of {@code effect} on {@code entity}, 0 without it. */
    private static int ticks(LivingEntity entity, Holder<MobEffect> effect) {
        var instance = entity.getEffect(effect);
        return instance == null ? 0 : instance.getDuration();
    }

    private static Zombie wild(ServerLevel level, Vec3 at) {
        var zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
        zombie.setNoAi(true); zombie.snapTo(at.x, at.y, at.z);
        level.addFreshEntity(zombie);
        return zombie;
    }

    /**
     * A wither skull ticked by the world: one a companion loosed withers a human for hard's 40 seconds on normal and on
     * easy, read in the skull's own tick ({@code MonsterDifficultyTickMixin}); one a wild zombie loosed withers for
     * normal's 10 and on easy not at all.
     */
    @GameTest(maxTicks = 300)
    public void aCompanionsSkullWithersAsOnHardInTheWorldsTick(GameTestHelper test) {
        var owner = actor(test); var human = actor(test);
        var level = test.getLevel();
        TestTeardown.atEnd(test, () -> { human.getAttribute(Attributes.MAX_HEALTH).setBaseValue(20); remove(owner); remove(human); });
        test.runAfterDelay(80, () -> {
            MonsterRoles.select(owner, "zombie");
            var companion = hatch(test, owner);
            var wild = wild(level, owner.position().add(-3, 0, 3));
            human.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
            boolean griefing = level.getGameRules().get(GameRules.MOB_GRIEFING);
            try {
                level.getGameRules().set(GameRules.MOB_GRIEFING, false, level.getServer());
                human.teleportTo(owner.getX() - 3, owner.getY(), owner.getZ() - 3);
                across(level, List.of(Difficulty.NORMAL, Difficulty.EASY), mode -> {
                    ready(human);
                    var loosed = skull(level, companion, human);
                    test.assertTrue(MonsterDifficulty.side(loosed), "A companion's skull is the monster side's");
                    fly(level, loosed);
                    test.assertValueEqual(ticks(human, MobEffects.WITHER), HARD_WITHER, "A companion's skull withers as on hard on " + mode);
                    ready(human);
                    var native_ = skull(level, wild, human);
                    test.assertFalse(MonsterDifficulty.side(native_), "A wild zombie's skull is not");
                    fly(level, native_);
                    test.assertValueEqual(ticks(human, MobEffects.WITHER), mode == Difficulty.NORMAL ? NORMAL_WITHER : 0,
                            "A wild skull withers as the world says on " + mode);
                });
            } finally {
                level.getGameRules().set(GameRules.MOB_GRIEFING, griefing, level.getServer());
                wild.discard(); companion.discard();
            }
            test.succeed();
        });
    }

    /**
     * A rider is ticked through its vehicle ({@code ServerLevel.tickPassenger}): a companion riding a wild pig reads hard
     * on normal while the pig reads normal, and a wild zombie riding another pig reads normal. The creatures record what
     * they read as their own tick begins ({@link DifficultyProbe}).
     */
    @GameTest(maxTicks = 300)
    public void aCompanionRidingAWildMountReadsHardInItsOwnTick(GameTestHelper test) {
        var owner = actor(test);
        var level = test.getLevel();
        TestTeardown.atEnd(test, () -> remove(owner));
        test.runAfterDelay(80, () -> {
            MonsterRoles.select(owner, "zombie");
            var companion = hatch(test, owner);
            var wildRider = wild(level, owner.position().add(-3, 0, 0));
            var mounts = List.of(EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND), EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND));
            try {
                for (int i = 0; i < 2; i++) {
                    var pig = mounts.get(i);
                    pig.setNoAi(true); pig.snapTo(owner.getX() + (i == 0 ? 2 : -3), owner.getY(), owner.getZ() + 3);
                    level.addFreshEntity(pig);
                    pig.entityTags().add(DifficultyProbe.TAG);
                }
                companion.setNoAi(true);
                for (var rider : List.of(companion, wildRider)) rider.entityTags().add(DifficultyProbe.TAG);
                test.assertTrue(companion.startRiding(mounts.get(0), true, false), "The companion mounts a pig");
                test.assertTrue(wildRider.startRiding(mounts.get(1), true, false), "The wild zombie mounts another");
                across(level, List.of(Difficulty.NORMAL), mode -> {
                    for (var entity : List.<Entity>of(companion, wildRider, mounts.get(0), mounts.get(1))) DifficultyProbe.take(entity);
                    level.tickNonPassenger(mounts.get(0));
                    level.tickNonPassenger(mounts.get(1));
                    test.assertValueEqual(DifficultyProbe.take(mounts.get(0)), Difficulty.NORMAL, "A wild pig reads the world's difficulty");
                    test.assertValueEqual(DifficultyProbe.take(companion), Difficulty.HARD, "The companion riding it reads hard");
                    test.assertValueEqual(DifficultyProbe.take(wildRider), Difficulty.NORMAL, "A wild rider reads the world's");
                });
            } finally {
                companion.discard(); wildRider.discard();
                mounts.forEach(Entity::discard);
            }
            test.succeed();
        });
    }

    /**
     * A skull keeps the side it was loosed for: a companion's withers as on hard after the companion is gone, and a
     * companion's skull handed to a wild zombie ({@code setOwner}, as a deflection does) withers as the world says.
     */
    @GameTest(maxTicks = 300)
    public void aLoosedSkullKeepsItsSideAfterItsShooterIsGoneAndTakesItsNewOwners(GameTestHelper test) {
        var owner = actor(test); var human = actor(test);
        var level = test.getLevel();
        TestTeardown.atEnd(test, () -> { human.getAttribute(Attributes.MAX_HEALTH).setBaseValue(20); remove(owner); remove(human); });
        test.runAfterDelay(80, () -> {
            MonsterRoles.select(owner, "zombie");
            var companion = hatch(test, owner);
            var wild = wild(level, owner.position().add(-3, 0, 3));
            human.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
            boolean griefing = level.getGameRules().get(GameRules.MOB_GRIEFING);
            try {
                level.getGameRules().set(GameRules.MOB_GRIEFING, false, level.getServer());
                human.teleportTo(owner.getX() - 3, owner.getY(), owner.getZ() - 3);
                across(level, List.of(Difficulty.NORMAL), mode -> {
                    ready(human);
                    var deflected = skull(level, companion, human);
                    deflected.setOwner(wild);
                    test.assertFalse(MonsterDifficulty.side(deflected), "A skull handed to a wild zombie takes its side");
                    fly(level, deflected);
                    test.assertValueEqual(ticks(human, MobEffects.WITHER), NORMAL_WITHER, "…and withers as the world says");
                    ready(human);
                    var orphan = skull(level, companion, human);
                    companion.discard();
                    test.assertTrue(orphan.getOwner() == null, "The shooter no longer resolves");
                    fly(level, orphan);
                    test.assertValueEqual(ticks(human, MobEffects.WITHER), HARD_WITHER, "A companion's skull withers as on hard after it is gone");
                });
            } finally {
                level.getGameRules().set(GameRules.MOB_GRIEFING, griefing, level.getServer());
                wild.discard(); companion.discard();
            }
            test.succeed();
        });
    }

    /**
     * Wild creatures a soulcatcher lets out in a round fight for the monster side: on normal, a released skeleton rests
     * hard's 20 ticks and hits a human for its attack × 1.5, a released zombie too; a skeleton never caught rests normal's
     * 40 and hits for its attack.
     */
    @GameTest(maxTicks = 300)
    public void creaturesASoulcatcherLetsOutFightAsOnHard(GameTestHelper test) {
        var owner = actor(test); var human = actor(test);
        var level = test.getLevel();
        TestTeardown.atEnd(test, () -> { remove(owner); remove(human); });
        test.runAfterDelay(80, () -> {
            var skeleton = EntityTypes.SKELETON.create(level, EntitySpawnReason.COMMAND);
            var untouched = EntityTypes.SKELETON.create(level, EntitySpawnReason.COMMAND);
            Mob[] released = new Mob[2];
            try (var round = formalRound(level, owner, human)) {
                MonsterRoles.select(owner, "zombie");
                var inventory = owner.getInventory();
                test.assertTrue(MonsterItems.matches(owner, inventory.getItem(3), MonsterSoulcatcher.PURPOSE), "A zombie sortie carries a soulcatcher");
                inventory.setSelectedSlot(3);
                human.teleportTo(owner.getX() - 3, owner.getY(), owner.getZ() - 3);
                var floor = owner.blockPosition().east(2).below();
                var hit = new BlockHitResult(Vec3.atCenterOf(floor).add(0, .5, 0), Direction.UP, floor, false);
                across(level, List.of(Difficulty.NORMAL), mode -> {
                    // A zombie the native way: caught by a right-click, let out on the floor.
                    var zombie = wild(level, owner.position().add(0, 0, 2));
                    test.assertTrue(MonsterSoulcatcher.capture(owner, InteractionHand.MAIN_HAND, zombie), "The bag catches a wild zombie");
                    test.assertTrue(MonsterSoulcatcher.releaseOn(owner, InteractionHand.MAIN_HAND, hit), "The bag lets it out");
                    released[0] = level.getEntitiesOfClass(Zombie.class, owner.getBoundingBox().inflate(8), MonsterSoulcatcher::released)
                            .stream().findFirst().orElseThrow(() -> new AssertionError("A released zombie carries the round's mark"));
                    // A skeleton needs a better bag than a sortie starts with: its egg goes in as a rare bag's catch would.
                    for (var each : List.of(skeleton, untouched)) {
                        each.snapTo(owner.getX() + 3, owner.getY(), owner.getZ() - 2);
                        each.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.BOW));
                    }
                    var bag = owner.getMainHandItem().getOrDefault(DataComponents.BUNDLE_CONTENTS, BundleContents.EMPTY).asMutable();
                    bag.tryInsert(MonsterSoulcatcher.egg(owner, skeleton, Items.SKELETON_SPAWN_EGG));
                    owner.getMainHandItem().set(DataComponents.BUNDLE_CONTENTS, bag.toImmutable());
                    test.assertTrue(MonsterSoulcatcher.releaseOn(owner, InteractionHand.MAIN_HAND, hit), "The bag lets the skeleton out");
                    released[1] = level.getEntitiesOfClass(AbstractSkeleton.class, owner.getBoundingBox().inflate(8), MonsterSoulcatcher::released)
                            .stream().findFirst().orElseThrow(() -> new AssertionError("A released skeleton carries the round's mark"));
                    var archer = (AbstractSkeleton) released[1];
                    test.assertTrue(MonsterCompanions.owner(archer) == null, "Released, it is no companion");
                    int hard = ((MonsterSkeletonAccessor) archer).ror$getHardAttackInterval();
                    test.assertValueEqual(interval(archer), hard, "A released skeleton rests hard's interval on normal");
                    test.assertValueEqual(interval(untouched), 40, "A skeleton never caught rests normal's 40 ticks");
                    for (var striker : List.<Mob>of(released[0], archer, untouched)) {
                        ready(human);
                        double attack = striker.getAttributeValue(Attributes.ATTACK_DAMAGE);
                        float dealt = taken(human, () -> test.assertTrue(striker.doHurtTarget(level, human), "The blow lands: " + striker));
                        test.assertValueEqual(dealt, scaled(attack, striker == untouched ? Difficulty.NORMAL : Difficulty.HARD),
                                (striker == untouched ? "An untouched" : "A released") + " " + striker.getType().getDescriptionId() + "'s blow on normal");
                    }
                });
            } finally {
                skeleton.discard(); untouched.discard();
                for (var mob : released) if (mob != null) mob.discard();
            }
            test.succeed();
        });
    }

    /**
     * What a wild blow leaves on a monster player follows the monster side ({@code MonsterDifficulty.striking}): a wild
     * cave spider poisons a creeper player for hard's 15 seconds on normal and on easy, and a human for normal's 7 and on
     * easy not at all (CaveSpider.doHurtTarget). A creeper, because undead bodies ignore poison
     * ({@code #ignores_poison_and_regen}, and a monster player is affected as its native model is).
     */
    @GameTest(maxTicks = 300)
    public void aWildCaveSpiderPoisonsAMonsterAsOnHard(GameTestHelper test) {
        var monster = actor(test); var human = actor(test);
        var level = test.getLevel();
        TestTeardown.atEnd(test, () -> { remove(monster); remove(human); });
        test.runAfterDelay(80, () -> {
            MonsterRoles.select(monster, "creeper");
            var spider = EntityTypes.CAVE_SPIDER.create(level, EntitySpawnReason.COMMAND);
            spider.setNoAi(true);
            try {
                across(level, List.of(Difficulty.NORMAL, Difficulty.EASY), mode -> {
                    ready(monster); spider.snapTo(monster.getX(), monster.getY(), monster.getZ() - 1);
                    test.assertTrue(spider.doHurtTarget(level, monster), "The spider bites the creeper player on " + mode);
                    test.assertValueEqual(ticks(monster, MobEffects.POISON), 15 * 20, "A monster is poisoned as on hard on " + mode);
                    ready(human); spider.snapTo(human.getX(), human.getY(), human.getZ() - 1);
                    test.assertTrue(spider.doHurtTarget(level, human), "The spider bites the human on " + mode);
                    test.assertValueEqual(ticks(human, MobEffects.POISON), mode == Difficulty.NORMAL ? 7 * 20 : 0,
                            "A human is poisoned as the world says on " + mode);
                });
            } finally { spider.discard(); }
            test.succeed();
        });
    }

    /** Arrows a statistic counts per difficulty: the mean of 1 000 base damages wanders by about 0.0074. */
    private static final int ARROWS = 1000;

    /**
     * A skeleton player's arrows are rolled as on hard on every difficulty (AbstractArrow.setBaseDamageFromMob:
     * {@code 2 × power + triangle(0.11 × difficulty id, 0.57425)}, whose mean is its first argument). 1 000 shots through
     * the real draw and release on easy, normal and hard average within 0.05 of each other; 1 000 arrows of a wild
     * skeleton on easy and on hard, the control, average about 0.22 apart.
     */
    @GameTest(maxTicks = 300)
    public void aSkeletonPlayersArrowsAreRolledAsOnHardOnEveryDifficulty(GameTestHelper test) {
        var skeleton = actor(test);
        var level = test.getLevel();
        TestTeardown.atEnd(test, () -> remove(skeleton));
        test.runAfterDelay(80, () -> {
            MonsterRoles.select(skeleton, "skeleton");
            skeleton.getInventory().setSelectedSlot(0);
            java.lang.reflect.Field chargeTick;
            try {
                chargeTick = MonsterBow.State.class.getDeclaredField("chargeTick");
                chargeTick.setAccessible(true);
            } catch (NoSuchFieldException missing) { throw new AssertionError("MonsterBow.State.chargeTick", missing); }
            var player = new double[3];
            var wild = new double[3];
            var control = EntityTypes.SKELETON.create(level, EntitySpawnReason.COMMAND);
            control.snapTo(skeleton.getX() + 3, skeleton.getY(), skeleton.getZ());
            across(level, EVERY, mode -> {
                double sum = 0;
                for (int i = 0; i < ARROWS; i++) {
                    var cooldowns = skeleton.getCooldowns();
                    cooldowns.removeCooldown(cooldowns.getCooldownGroup(skeleton.getMainHandItem()));
                    test.assertTrue(MonsterRoles.useControl(skeleton, InteractionHand.MAIN_HAND), "The bow draws");
                    // As if drawn a full second ago: release looses a full draw at once.
                    try { chargeTick.setInt(MonsterRoles.body(skeleton).bow(), level.getServer().getTickCount() - 25); }
                    catch (IllegalAccessException denied) { throw new AssertionError(denied); }
                    MonsterBow.release(skeleton);
                    var arrows = level.getEntitiesOfClass(AbstractArrow.class, skeleton.getBoundingBox().inflate(3),
                            arrow -> arrow.getOwner() == skeleton && !arrow.isRemoved());
                    test.assertValueEqual(arrows.size(), 1, "One arrow per release");
                    sum += ((MonsterArrowAccessor) arrows.getFirst()).ror$getBaseDamage();
                    arrows.getFirst().discard();
                }
                player[mode.getId() - 1] = sum / ARROWS;
                double native_ = 0;
                for (int i = 0; i < ARROWS; i++)
                    native_ += ((MonsterArrowAccessor) ((MonsterSkeletonAccessor) control).ror$getArrow(new ItemStack(Items.ARROW), 1, new ItemStack(Items.BOW)))
                            .ror$getBaseDamage();
                wild[mode.getId() - 1] = native_ / ARROWS;
            });
            control.discard();
            String means = "skeleton player easy/normal/hard " + java.util.Arrays.toString(player) + ", wild " + java.util.Arrays.toString(wild);
            test.assertTrue(wild[2] - wild[0] > .15, "The control tells easy from hard: " + means);
            double spread = Math.max(player[0], Math.max(player[1], player[2])) - Math.min(player[0], Math.min(player[1], player[2]));
            test.assertTrue(spread < .05, "A skeleton player's arrows roll alike on every difficulty: " + means);
            test.succeed();
        });
    }

    /**
     * An arrow already loosed when its skeleton player leaves the role (the native model unbound) still hits a human as
     * on hard: {@code ceil(speed × base damage) × 1.5} on normal, where a wild arrow's hit would not be scaled at all.
     */
    @GameTest(maxTicks = 300)
    public void anArrowLoosedBeforeItsSkeletonLeftHitsAsOnHard(GameTestHelper test) {
        var skeleton = actor(test); var human = actor(test);
        var level = test.getLevel();
        TestTeardown.atEnd(test, () -> {
            for (var arrow : level.getEntitiesOfClass(AbstractArrow.class, skeleton.getBoundingBox().inflate(40))) if (arrow.getOwner() == skeleton) arrow.discard();
            remove(skeleton); remove(human);
        });
        test.startSequence().thenIdle(80).thenExecute(() -> {
            MonsterRoles.select(skeleton, "skeleton");
            plainBow(skeleton);
            skeleton.setYRot(0); skeleton.setYHeadRot(0); skeleton.setXRot(0);
            human.teleportTo(skeleton.getX() + 4, skeleton.getY(), skeleton.getZ());
            test.assertTrue(MonsterRoles.useControl(skeleton, InteractionHand.MAIN_HAND), "The bow draws");
        }).thenIdle(25).thenExecute(() -> across(level, List.of(Difficulty.NORMAL), mode -> {
            ready(human);
            skeleton.setKnownMovement(Vec3.ZERO);
            MonsterBow.release(skeleton);
            var arrows = level.getEntitiesOfClass(AbstractArrow.class, skeleton.getBoundingBox().inflate(3),
                    arrow -> arrow.getOwner() == skeleton && !arrow.isRemoved());
            test.assertValueEqual(arrows.size(), 1, "One arrow");
            var arrow = arrows.getFirst();
            MonsterRoles.clear(skeleton);
            test.assertTrue(MonsterRoles.nativeModel(skeleton) == null && !MonsterRoles.isMonster(skeleton), "The role and its model are gone");
            // Turned onto the human, two blocks short of it.
            arrow.snapTo(human.getX(), human.getY() + 1.2, human.getZ() - 2);
            arrow.setDeltaMovement(0, 0, 1.6);
            double base = ((MonsterArrowAccessor) arrow).ror$getBaseDamage();
            double[] speed = {0};
            float dealt = taken(human, () -> {
                for (int tick = 0; tick < 10 && !arrow.isRemoved(); tick++) {
                    speed[0] = arrow.getDeltaMovement().length();
                    level.tickNonPassenger(arrow);
                }
            });
            if (!arrow.isRemoved()) arrow.discard();
            int low = (int) Math.ceil(speed[0] * base * .95), high = (int) Math.ceil(speed[0] * base * 1.01);
            boolean hard = false;
            for (int k = low; k <= high; k++) hard |= dealt == k * 1.5f;
            test.assertTrue(hard, "The orphaned arrow hits as on hard: " + dealt + " for ceil(" + speed[0] + " × " + base + ") × 1.5");
        })).thenSucceed();
    }
}
