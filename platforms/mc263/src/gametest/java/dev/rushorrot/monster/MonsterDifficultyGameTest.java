package dev.rushorrot.monster;

import static dev.rushorrot.monster.MonsterDifficultyFixtures.*;

import static dev.rushorrot.gametest.MonsterRoleGameTest.actor;
import static dev.rushorrot.gametest.MonsterRoleGameTest.client;
import static dev.rushorrot.gametest.MonsterRoleGameTest.emptyHanded;
import static dev.rushorrot.gametest.MonsterRoleGameTest.remove;

import dev.rushorrot.gametest.TestArenas;
import dev.rushorrot.gametest.TestEnvironments;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.gametest.mixin.RangedBowAttackGoalAccessor;
import dev.rushorrot.gametest.mixin.SkeletonBowGoalAccessor;
import dev.rushorrot.monster.mixin.MonsterArrowAccessor;
import dev.rushorrot.monster.mixin.MonsterLivingAccessor;
import dev.rushorrot.monster.mixin.MonsterSkeletonAccessor;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundCooldownPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The monster side fights as on hard whatever the world's difficulty, and the wild still follows it
 * ({@link MonsterDifficulty}). Every case runs on easy, normal and hard and expects the same of the monster side.
 *
 * <p>The difficulty is the server's, shared by every test of a batch. A test here switches it only inside one callback
 * and puts it back before that callback returns (MonsterDifficultyFixtures.across), so no other test ever runs while it differs
 * (TestEnvironments). What has to happen over ticks (a bow's draw, light settling) happens between callbacks, on the
 * world's own difficulty; a draw's profile is fixed when it starts and so is drawn inside such a callback too.
 */
public final class MonsterDifficultyGameTest {

    /** The switch itself: what a level's difficulty reads inside and outside each scope, on easy and on peaceful. */
    @GameTest
    public void theMonsterSideReadsHardAndEveryoneElseTheWorlds(GameTestHelper test) {
        var level = test.getLevel();
        var pos = test.absolutePos(BlockPos.ZERO);
        var wild = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
        across(level, List.of(Difficulty.EASY), mode -> {
            test.assertValueEqual(level.getDifficulty(), Difficulty.EASY, "Outside any scope the world's difficulty");
            test.assertValueEqual(level.getCurrentDifficultyAt(pos).getDifficulty(), Difficulty.EASY, "…and its local difficulty");
            try (var hard = MonsterDifficulty.pin()) {
                test.assertValueEqual(level.getDifficulty(), Difficulty.HARD, "Pinned: hard");
                test.assertValueEqual(level.getCurrentDifficultyAt(pos).getDifficulty(), Difficulty.HARD, "Pinned: the local difficulty is hard's");
                try (var own = MonsterDifficulty.as(wild)) {
                    test.assertValueEqual(level.getDifficulty(), Difficulty.EASY, "A wild zombie acting inside reads the world's");
                    test.assertValueEqual(level.getCurrentDifficultyAt(pos).getDifficulty(), Difficulty.EASY, "…locally too");
                }
                test.assertValueEqual(level.getDifficulty(), Difficulty.HARD, "Its scope closed, hard again");
            }
            test.assertValueEqual(level.getDifficulty(), Difficulty.EASY, "The pin closed, the world's again");
        });
        across(level, List.of(Difficulty.PEACEFUL), mode -> {
            try (var hard = MonsterDifficulty.pin()) {
                test.assertValueEqual(level.getDifficulty(), Difficulty.PEACEFUL, "Peaceful stays peaceful even pinned");
            }
        });
        test.succeed();
    }

    /** A zombie player's bare hand on an unarmoured human deals its 3 × 1.5 on every difficulty, as a native zombie on hard. */
    @GameTest(maxTicks = 300)
    public void aZombiePlayersBlowIsHardsOnEveryDifficulty(GameTestHelper test) {
        var zombie = actor(test); var human = actor(test);
        TestTeardown.atEnd(test, () -> { remove(zombie); remove(human); });
        // A freshly placed player is natively invulnerable for a while.
        test.runAfterDelay(80, () -> {
            MonsterRoles.select(zombie, "zombie"); emptyHanded(zombie); face(zombie);
            double attack = MonsterRoles.nativeModel(zombie).getAttributeValue(Attributes.ATTACK_DAMAGE);
            test.assertValueEqual(attack, 3.0, "The zombie's native attack");
            across(test.getLevel(), EVERY, mode -> {
                ready(human); place(zombie, human, 0, 1.2); face(zombie);
                MonsterMelee.forget(zombie);
                float before = human.getHealth();
                float dealt = taken(human, () -> test.assertTrue(MonsterRoles.attack(zombie, human), "The blow lands on " + mode));
                test.assertValueEqual(dealt, 4.5f, "A zombie player's blow before armour on " + mode);
                test.assertValueEqual(before - human.getHealth(), dealt, "An unarmoured human loses all of it on " + mode);
            });
            test.succeed();
        });
    }

    /** An adult zombie hatched from the zombie player's egg hits a human as on hard, its attack × 1.5, on every difficulty. */
    @GameTest(maxTicks = 300)
    public void aHatchedCompanionsBlowIsHardsOnEveryDifficulty(GameTestHelper test) {
        var owner = actor(test); var human = actor(test);
        TestTeardown.atEnd(test, () -> { remove(owner); remove(human); });
        test.runAfterDelay(80, () -> {
            MonsterRoles.select(owner, "zombie");
            var companion = hatch(test, owner);
            try {
                double attack = companion.getAttributeValue(Attributes.ATTACK_DAMAGE);
                test.assertValueEqual(attack, 3.0, "A hatched zombie's attack, without weapon or bonus");
                across(test.getLevel(), EVERY, mode -> {
                    ready(human); human.teleportTo(companion.getX(), companion.getY(), companion.getZ() + 1);
                    float dealt = taken(human, () -> test.assertTrue(companion.doHurtTarget(test.getLevel(), human),
                            "The companion's blow lands on " + mode));
                    test.assertValueEqual(dealt, scaled(attack, Difficulty.HARD), "A companion's blow before armour on " + mode);
                });
            } finally { companion.discard(); }
            test.succeed();
        });
    }

    /** A wild zombie still hits a human as the world's difficulty says, and a monster player as on hard on every one. */
    @GameTest(maxTicks = 300)
    public void aWildZombieFollowsTheWorldAgainstHumansAndHardAgainstMonsters(GameTestHelper test) {
        var monster = actor(test); var human = actor(test);
        TestTeardown.atEnd(test, () -> { remove(monster); remove(human); });
        test.runAfterDelay(80, () -> {
            var level = test.getLevel();
            MonsterRoles.select(monster, "zombie");
            var wild = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
            wild.setNoAi(true);
            try {
                double attack = wild.getAttributeValue(Attributes.ATTACK_DAMAGE);
                test.assertValueEqual(attack, 3.0, "A plain zombie's attack");
                across(level, EVERY, mode -> {
                    ready(human); wild.snapTo(human.getX(), human.getY(), human.getZ() - 1);
                    float dealt = taken(human, () -> test.assertTrue(wild.doHurtTarget(level, human), "The wild blow lands on a human on " + mode));
                    test.assertValueEqual(dealt, scaled(attack, mode), "A wild zombie's blow on a human follows " + mode);
                    ready(monster); wild.snapTo(monster.getX(), monster.getY(), monster.getZ() - 1);
                    float onMonster = taken(monster, () -> test.assertTrue(wild.doHurtTarget(level, monster),
                            "The wild blow lands on a monster player on " + mode));
                    test.assertValueEqual(onMonster, scaled(attack, Difficulty.HARD), "A monster player takes a wild blow as on hard on " + mode);
                });
            } finally { wild.discard(); }
            test.succeed();
        });
    }

    /**
     * A skeleton player's arrow on an unarmoured human, drawn and loosed on each difficulty: the hit is hard's
     * ({@code ceil(speed × base damage) × 1.5}, AbstractArrow.onHitEntity and Player.hurtServer), the bow then rests the
     * native model's hard interval, and a bow never upgraded spreads as a native skeleton's on hard.
     */
    @GameTest(maxTicks = 600)
    public void aSkeletonPlayersArrowAndRestAreHardsOnEveryDifficulty(GameTestHelper test) {
        var skeleton = actor(test); var human = actor(test);
        var level = test.getLevel();
        TestTeardown.atEnd(test, () -> {
            for (var arrow : level.getEntitiesOfClass(AbstractArrow.class, skeleton.getBoundingBox().inflate(40))) if (arrow.getOwner() == skeleton) arrow.discard();
            remove(skeleton); remove(human);
        });
        test.assertValueEqual(dev.rushorrot.core.round.BowArms.NONE.profile(20, 0, 1).spread(), 2.0,
                "A bow never upgraded spreads as a native skeleton's on hard");
        // Projectile.getMovementToShoot adds a triangle of 0.0172275 × spread to each axis of the unit aim.
        double each = 0.0172275 * 2, offset = Math.sqrt(3) * each, widest = Math.asin(offset / (1 - offset)) + 1e-3;
        var sequence = test.startSequence().thenIdle(80).thenExecute(() -> { MonsterRoles.select(skeleton, "skeleton"); plainBow(skeleton); });
        for (var difficulty : EVERY) {
            sequence.thenExecute(() -> across(level, List.of(difficulty), mode -> {
                        ready(human); face(skeleton); place(skeleton, human, 0, 4);
                        skeleton.getInventory().setSelectedSlot(0);
                        test.assertTrue(MonsterRoles.useControl(skeleton, InteractionHand.MAIN_HAND), "The bow draws on " + mode);
                    }))
                    .thenIdle(25)
                    .thenExecute(() -> across(level, List.of(difficulty), mode -> {
                        ready(human); face(skeleton); place(skeleton, human, 0, 4);
                        skeleton.setKnownMovement(Vec3.ZERO);
                        client(skeleton).clearPackets();
                        MonsterBow.release(skeleton);
                        var arrows = level.getEntitiesOfClass(AbstractArrow.class, skeleton.getBoundingBox().inflate(3),
                                arrow -> arrow.getOwner() == skeleton && !arrow.isRemoved());
                        test.assertValueEqual(arrows.size(), 1, "One arrow on " + mode);
                        var arrow = arrows.getFirst();
                        double angle = Math.acos(Math.min(1, arrow.getDeltaMovement().normalize().dot(skeleton.getLookAngle())));
                        test.assertTrue(angle <= widest, "The arrow strays no further than spread 2 allows on " + mode + ": " + angle);
                        double base = ((MonsterArrowAccessor) arrow).ror$getBaseDamage();
                        double[] speed = {0};
                        float dealt = taken(human, () -> {
                            // The arrow flies within this callback, so it hits on this difficulty.
                            for (int tick = 0; tick < 10 && !arrow.isRemoved(); tick++) {
                                speed[0] = arrow.getDeltaMovement().length();
                                arrow.tick();
                            }
                        });
                        if (!arrow.isRemoved()) arrow.discard();
                        // The hit reads the speed it has in its last tick; drag and gravity change it by a few percent at most.
                        int low = (int) Math.ceil(speed[0] * base * .95), high = (int) Math.ceil(speed[0] * base * 1.01);
                        boolean hard = false;
                        for (int k = low; k <= high; k++) hard |= dealt == k * 1.5f;
                        test.assertTrue(hard, "The arrow hits as on hard on " + mode + ": " + dealt + " for ceil(" + speed[0] + " × " + base
                                + ") × 1.5");
                        var rest = client(skeleton).packets(ClientboundCooldownPacket.class);
                        int hardRest = ((MonsterSkeletonAccessor) MonsterRoles.nativeModel(skeleton)).ror$getHardAttackInterval();
                        test.assertTrue(!rest.isEmpty() && rest.getLast().duration() == hardRest,
                                "The bow rests the native hard interval " + hardRest + " on " + mode + ": " + rest);
                    }))
                    .thenIdle(30);
        }
        sequence.thenSucceed();
    }

    /** A creeper player's blast, from its own native model as its detonation makes it, hurts as a wild creeper's on hard. */
    @GameTest(maxTicks = 300)
    public void aCreeperPlayersBlastIsHardsOnEveryDifficulty(GameTestHelper test) {
        var owner = actor(test); var human = actor(test);
        TestTeardown.atEnd(test, () -> { remove(owner); remove(human); });
        test.runAfterDelay(80, () -> {
            var level = test.getLevel();
            boolean griefing = level.getGameRules().get(GameRules.MOB_GRIEFING);
            human.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
            var center = human.position();
            Runnable stand = () -> { ready(human); human.teleportTo(center.x, center.y, center.z + 4); human.setDeltaMovement(Vec3.ZERO); };
            try {
                level.getGameRules().set(GameRules.MOB_GRIEFING, false, level.getServer());
                MonsterRoles.select(owner, "creeper");
                var model = (Creeper) MonsterRoles.nativeModel(owner);
                float[] wild = new float[2];
                across(level, List.of(Difficulty.EASY, Difficulty.HARD), mode -> {
                    stand.run();
                    var creeper = EntityTypes.CREEPER.create(level, EntitySpawnReason.COMMAND);
                    creeper.setNoAi(true); creeper.setNoGravity(true); creeper.snapTo(center); creeper.ignite();
                    wild[mode == Difficulty.HARD ? 1 : 0] = taken(human, () -> {
                        for (int tick = 0; tick < 31 && !creeper.isRemoved(); tick++) creeper.tick();
                    });
                    creeper.discard();
                });
                test.assertTrue(wild[1] > 0 && wild[0] < wild[1], "A wild creeper still follows the world: easy " + wild[0] + ", hard " + wild[1]);
                across(level, EVERY, mode -> {
                    stand.run();
                    model.snapTo(center);
                    float dealt = taken(human, () -> MonsterRoles.nativeCreeperBlast(model, owner.getUUID(), center, 3));
                    test.assertValueEqual(dealt, wild[1], "The creeper player's blast on " + mode + " is a wild creeper's on hard");
                });
            } finally {
                level.getGameRules().set(GameRules.MOB_GRIEFING, griefing, level.getServer());
                human.getAttribute(Attributes.MAX_HEALTH).setBaseValue(20);
            }
            test.succeed();
        });
    }

    /** A zombie player knocks a wooden door down on easy and on normal; without mob griefing it still cannot. */
    @GameTest(maxTicks = 200, environment = TestEnvironments.HARD_MOB_GRIEFING)
    public void aZombiePlayerKnocksDoorsDownOnEveryDifficulty(GameTestHelper test) {
        var zombie = actor(test);
        var level = test.getLevel();
        TestTeardown.atEnd(test, () -> { remove(zombie); TestEnvironments.restoreHardMobGriefing(level); });
        TestEnvironments.requireHardMobGriefing(level);
        var lower = zombie.blockPosition().south();
        Runnable door = () -> {
            level.setBlockAndUpdate(lower.above(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(lower, Blocks.AIR.defaultBlockState());
            var state = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH);
            level.setBlockAndUpdate(lower, state.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
            level.setBlockAndUpdate(lower.above(), state.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        };
        Runnable hold = () -> { zombie.connection.handlePunch(ServerboundPunchPacket.INSTANCE); MonsterMining.tick(zombie); };
        MonsterRoles.select(zombie, "zombie");
        across(level, List.of(Difficulty.EASY, Difficulty.NORMAL), mode -> {
            door.run(); emptyHanded(zombie); face(zombie);
            test.assertTrue(MonsterMining.start(zombie, lower), "A zombie starts a knock on " + mode);
            for (int tick = 0; tick < 239; tick++) hold.run();
            test.assertTrue(level.getBlockState(lower).is(Blocks.OAK_DOOR), "The door holds through tick 239 on " + mode);
            hold.run();
            test.assertTrue(level.getBlockState(lower).isAir() && level.getBlockState(lower.above()).isAir(), "The door breaks at tick 240 on " + mode);
        });
        try {
            level.getGameRules().set(GameRules.MOB_GRIEFING, false, level.getServer());
            across(level, List.of(Difficulty.EASY), mode -> {
                door.run(); emptyHanded(zombie); face(zombie);
                test.assertFalse(MonsterMining.start(zombie, lower), "Without mob griefing no knock starts on " + mode);
            });
        } finally { TestEnvironments.restoreHardMobGriefing(level); }
        test.succeed();
    }

    /** Half the side of the Nether floor the reinforcement test stands on. */
    private static final int FLOOR = 33;

    /**
     * On normal a companion zombie hurt by a human calls reinforcements, which take its owner; a wild zombie hurt by the
     * monster side does not, its reinforcements being the world's (Zombie.hurtServer: hard only, 50 tries at a spot 7 to
     * 40 blocks off on each axis or none, where the zombie can stand, no player is within 7 and
     * {@code Monster.isDarkEnoughToSpawn} holds, while {@code isSpawningMonsters}).
     *
     * <p>Both stand on one wide floor in the Nether, so the same spots are open to both. The Nether has no sky light and
     * a monster spawn light level of 7 (dimension_type/the_nether), so with no block light around every spot is dark
     * enough at once and always: nothing waits on the light engine, the time of day or the weather. A third of the tries
     * land level with the floor, and most of those on it.
     */
    @GameTest(maxTicks = 400)
    public void aCompanionCallsReinforcementsOnNormalAndAWildZombieDoesNot(GameTestHelper test) {
        var nether = test.getLevel().getServer().getLevel(Level.NETHER);
        var room = TestArenas.claim(test, nether, TestArenas.Arena.Spec.square(FLOOR).floor(99, Blocks.SMOOTH_STONE.defaultBlockState()));
        var owner = actor(test); var human = actor(test);
        TestTeardown.atEnd(test, () -> { remove(owner); remove(human); });
        test.startSequence().thenIdle(80).thenExecute(() -> {
            var center = room.center();
            owner.teleportTo(nether, center.x, center.y, center.z, java.util.Set.of(), 0, 0, true);
            human.teleportTo(nether, center.x - 3, center.y, center.z, java.util.Set.of(), 0, 0, true);
        }).thenWaitUntil(() -> {
            test.assertTrue(room.entitiesTicking(), "The Nether floor ticks entities");
            test.assertTrue(owner.level() == nether && human.level() == nether, "Both players are in the Nether");
        }).thenExecute(() -> {
            var level = nether;
            var center = room.center();
            owner.teleportTo(center.x, center.y, center.z);
            human.teleportTo(center.x - 3, center.y, center.z);
            MonsterRoles.select(owner, "zombie");
            var companion = hatch(test, owner);
            emptyHanded(owner); face(owner);
            var wild = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
            wild.setNoAi(true); wild.snapTo(center.x, center.y, center.z + 1.2);
            level.addFreshEntity(wild);
            wild.getAttribute(Attributes.SPAWN_REINFORCEMENTS_CHANCE).setBaseValue(1);
            companion.getAttribute(Attributes.SPAWN_REINFORCEMENTS_CHANCE).setBaseValue(1);
            var rules = level.getGameRules();
            boolean mobs = rules.get(GameRules.SPAWN_MOBS), monsters = rules.get(GameRules.SPAWN_MONSTERS);
            var inside = AABB.of(room.box()).inflate(2);
            try {
                rules.set(GameRules.SPAWN_MOBS, true, level.getServer());
                rules.set(GameRules.SPAWN_MONSTERS, true, level.getServer());
                across(level, List.of(Difficulty.NORMAL), mode -> {
                    test.assertTrue(level.isSpawningMonsters(), "Monsters may spawn for this callback");
                    test.assertValueEqual(level.getBrightness(LightLayer.SKY, BlockPos.containing(center)), 0, "No sky light in the Nether");
                    int zombies = level.getEntitiesOfClass(Zombie.class, inside).size();
                    float health = wild.getHealth();
                    test.assertTrue(MonsterRoles.attack(owner, wild), "The zombie player strikes the wild zombie");
                    wild.damageCooldownTime = 0;
                    test.assertTrue(companion.doHurtTarget(level, wild), "Its companion strikes it too");
                    test.assertTrue(wild.getHealth() < health, "The wild zombie is hurt");
                    test.assertValueEqual(level.getEntitiesOfClass(Zombie.class, inside).size(), zombies,
                            "A wild zombie on normal calls no reinforcements, whoever hurts it");
                    wild.discard();
                    test.assertTrue(companion.hurtServer(level, level.damageSources().playerAttack(human), 1), "The human hurts the companion");
                    var called = level.getEntitiesOfClass(Zombie.class, inside, zombie -> zombie != companion && zombie != wild);
                    test.assertTrue(!called.isEmpty(), "A companion on normal calls reinforcements as on hard");
                    for (var reinforcement : called)
                        test.assertValueEqual(MonsterRoles.summonOwner(reinforcement), owner.getUUID(), "The reinforcement answers to the same owner");
                });
            } finally {
                rules.set(GameRules.SPAWN_MOBS, mobs, level.getServer());
                rules.set(GameRules.SPAWN_MONSTERS, monsters, level.getServer());
                wild.discard();
            }
        }).thenSucceed();
    }

    /** A husk player's bare hand starves a human for 140 ticks per point of hard's local difficulty, even on easy, where it is under 2. */
    @GameTest(maxTicks = 300)
    public void aHuskPlayersHungerIsHardsOnEveryDifficulty(GameTestHelper test) {
        var husk = actor(test); var human = actor(test);
        TestTeardown.atEnd(test, () -> { remove(husk); remove(human); });
        test.runAfterDelay(80, () -> {
            var level = test.getLevel();
            MonsterRoles.select(husk, "zombie");
            MonsterRoles.convert(husk, MonsterForm.HUSK);
            emptyHanded(husk); face(husk);
            across(level, EVERY, mode -> {
                ready(human); place(husk, human, 0, 1.2); face(husk);
                MonsterMelee.forget(husk);
                int ticks;
                try (var hard = MonsterDifficulty.pin()) {
                    ticks = 140 * (int) level.getCurrentDifficultyAt(husk.blockPosition()).getEffectiveDifficulty();
                }
                test.assertTrue(ticks > 0, "Hard's local difficulty is at least 2.25: " + ticks);
                test.assertTrue(MonsterRoles.attack(husk, human), "The husk's blow lands on " + mode);
                var hunger = human.getEffect(MobEffects.HUNGER);
                test.assertTrue(hunger != null && hunger.getDuration() <= ticks && hunger.getDuration() > ticks - 5,
                        "Hunger as on hard on " + mode + ": " + ticks + ", got " + hunger);
            });
            test.succeed();
        });
    }

    /**
     * A skeleton's rest between shots on normal: a wild one rests normal's 40 ticks; one adopted as a companion rests
     * hard's, also after a new bow, and back to normal's once released. One finalized for the monster side
     * ({@link MonsterDifficulty#finalizeSpawn}) is rolled against hard's local difficulty and rests hard's.
     */
    @GameTest(maxTicks = 200)
    public void aCompanionSkeletonRestsAsOnHardAndAWildOneAsTheWorldSays(GameTestHelper test) {
        var owner = actor(test);
        var level = test.getLevel();
        TestTeardown.atEnd(test, () -> remove(owner));
        MonsterRoles.select(owner, "zombie");
        var skeleton = EntityTypes.SKELETON.create(level, EntitySpawnReason.COMMAND);
        var finalized = EntityTypes.SKELETON.create(level, EntitySpawnReason.COMMAND);
        var plain = EntityTypes.SKELETON.create(level, EntitySpawnReason.COMMAND);
        try {
            int hard = ((MonsterSkeletonAccessor) skeleton).ror$getHardAttackInterval();
            test.assertValueEqual(hard, 20, "A skeleton's native rest on hard");
            across(level, List.of(Difficulty.NORMAL), mode -> {
                for (var each : List.of(skeleton, finalized, plain)) each.snapTo(owner.getX() + 2, owner.getY(), owner.getZ());
                skeleton.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.BOW));
                test.assertValueEqual(interval(skeleton), 40, "A wild skeleton rests normal's 40 ticks");
                MonsterCompanions.adopt(owner, skeleton);
                test.assertValueEqual(interval(skeleton), hard, "Adopted, it rests hard's");
                skeleton.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.BOW));
                test.assertValueEqual(interval(skeleton), hard, "A new bow in a companion's hand still rests hard's");
                MonsterCompanions.release(skeleton);
                test.assertValueEqual(interval(skeleton), 40, "Released, it rests normal's again");
                var difficulty = MonsterDifficulty.finalizeSpawn(finalized, level, EntitySpawnReason.COMMAND, null);
                test.assertValueEqual(difficulty.getDifficulty(), Difficulty.HARD, "The monster side's spawn is rolled against hard");
                test.assertTrue(finalized.getMainHandItem().is(Items.BOW), "A finalized skeleton holds its bow");
                test.assertValueEqual(interval(finalized), hard, "…and rests hard's");
                plain.finalizeSpawn(level, level.getCurrentDifficultyAt(plain.blockPosition()), EntitySpawnReason.COMMAND, null);
                test.assertValueEqual(interval(plain), 40, "A skeleton finalized for the world rests normal's");
            });
        } finally { skeleton.discard(); finalized.discard(); plain.discard(); }
        test.succeed();
    }
}
