package dev.rushorrot.monster;

import static dev.rushorrot.gametest.MonsterRoleGameTest.actor;
import static dev.rushorrot.gametest.MonsterRoleGameTest.client;
import static dev.rushorrot.gametest.MonsterRoleGameTest.remove;
import static dev.rushorrot.gametest.MonsterRoleGameTest.whenArenaTicking;

import dev.rushorrot.gametest.TestTeardown;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

/**
 * A monster player's melee (docs/plan/怪物近战.md): reach from the eyes, a click that stays ready for half a second,
 * humans first and allies spared, the whiff its owner alone hears, a zombie's spear turned to its target and a
 * skeleton's spear swung at the spear's mob reach.
 */
public final class MonsterMeleeGameTest {
    /** Facing +Z; a human straight ahead at {@code dz} blocks between centres stands {@code dz - 0.3} from the eyes. */
    private static void face(ServerPlayer monster) { monster.setYRot(0); monster.setYHeadRot(0); monster.setXRot(0); }

    private static void place(ServerPlayer monster, Entity entity, double dx, double dz) {
        entity.teleportTo(monster.getX() + dx, monster.getY(), monster.getZ() + dz);
        if (entity instanceof ServerPlayer player) player.setGameMode(GameType.SURVIVAL);
    }

    private static Mob still(ServerPlayer monster, net.minecraft.world.entity.EntityType<? extends Mob> type, double dx, double dz) {
        var mob = type.create(monster.level(), EntitySpawnReason.COMMAND);
        mob.setNoAi(true);
        mob.snapTo(monster.getX() + dx, monster.getY(), monster.getZ() + dz);
        monster.level().addFreshEntity(mob);
        return mob;
    }

    private static void clean(ServerPlayer player) {
        for (var entity : player.level().getEntitiesOfClass(Entity.class, player.getBoundingBox().inflate(8)))
            if (!(entity instanceof ServerPlayer)) entity.discard();
    }

    private static boolean whiffed(ServerPlayer player) {
        return client(player).packets(ClientboundSoundPacket.class).stream()
                .anyMatch(packet -> packet.getSound().value() == SoundEvents.PLAYER_ATTACK_NODAMAGE);
    }

    /**
     * 1.7 blocks from the eyes is past a native zombie's reach (1.13 straight ahead) and within 1.8; 2.0 is not. A click
     * at 2.0 lands nothing, but stays ready: the human stepping in lands it, and the others see the swing then.
     */
    @GameTest(maxTicks = 300)
    public void reachFromTheEyesAndAReadyClick(GameTestHelper test) {
        var zombie = actor(test); var human = actor(test);
        TestTeardown.atEnd(test, () -> { remove(zombie); remove(human); });
        whenArenaTicking(test, zombie, () -> {
            clean(zombie);
            MonsterRoles.select(zombie, "zombie"); face(zombie);
            place(zombie, human, 0, 2.3);
            // The swing is only seen by a client that tracks the zombie: wait for it, as a busy server may take a while.
            test.startSequence().thenWaitUntil(() -> test.assertTrue(client(human).sawEntity(zombie), "The human tracks the zombie"))
                    .thenExecute(() -> {
                        float full = human.getHealth();
                        test.assertFalse(MonsterRoles.attack(zombie, human), "2.0 blocks from the eyes is out of reach");
                        test.assertValueEqual(human.getHealth(), full, "Nothing lands out of reach");
                        place(zombie, human, 0, 2.0);
                        client(human).clearPackets();
                        test.runAfterDelay(3, () -> {
                            test.assertTrue(human.getHealth() < full, "The ready click lands once the human is 1.7 blocks away");
                            test.assertTrue(client(human).packets(ClientboundSwingAnimationPacket.class).stream()
                                    .anyMatch(packet -> packet.entityId() == zombie.getId()), "A late blow swings where the others see it");
                            float hurt = human.getHealth();
                            place(zombie, human, 0, 1.6);
                            test.runAfterDelay(15, () -> {
                                // Fifteen ticks after the blow: the click waits out the 20-tick interval within its window.
                                test.assertFalse(MonsterMelee.click(zombie, null), "The interval holds a click back");
                                test.assertTrue(human.getHealth() >= hurt, "Nothing lands within the interval (a human only heals)");
                                float waiting = human.getHealth();
                                test.runAfterDelay(7, () -> {
                                    test.assertTrue(human.getHealth() < waiting, "The held click lands as the interval ends");
                                    test.succeed();
                                });
                            });
                        });
                    });
        });
    }

    /** A click that readied nothing whiffs for its owner when a human stood just out of reach, and only then. */
    @GameTest(maxTicks = 300)
    public void aClickJustShortWhiffsForItsOwnerAlone(GameTestHelper test) {
        var zombie = actor(test); var human = actor(test);
        TestTeardown.atEnd(test, () -> { remove(zombie); remove(human); });
        whenArenaTicking(test, zombie, () -> {
            clean(zombie);
            MonsterRoles.select(zombie, "zombie"); face(zombie);
            place(zombie, human, 0, 3.0);
            client(zombie).clearPackets(); client(human).clearPackets();
            test.assertFalse(MonsterMelee.click(zombie, null), "2.7 blocks away lands nothing");
            test.runAfterDelay(MonsterMelee.READY_TICKS + 2, () -> {
                test.assertTrue(whiffed(zombie), "Just short: its owner hears the whiff");
                test.assertFalse(whiffed(human), "The human hears no whiff");
                place(zombie, human, 0, 5.5);
                client(zombie).clearPackets();
                MonsterMelee.click(zombie, null);
                test.runAfterDelay(MonsterMelee.READY_TICKS + 2, () -> {
                    test.assertFalse(whiffed(zombie), "Nobody near: a click is silent");
                    test.succeed();
                });
            });
        });
    }

    /** A click by itself picks a human before a nearer pig, never a monster, and a creature only in front. */
    @GameTest(maxTicks = 300)
    public void aReadyClickPicksHumansFirstAndSparesMonsters(GameTestHelper test) {
        var zombie = actor(test); var human = actor(test);
        TestTeardown.atEnd(test, () -> { clean(zombie); remove(zombie); remove(human); });
        whenArenaTicking(test, zombie, () -> {
            clean(zombie);
            MonsterRoles.select(zombie, "zombie"); face(zombie);
            var pig = still(zombie, EntityTypes.PIG, 0, 1.2);
            place(zombie, human, 1.0, 1.6);
            float pigFull = pig.getHealth(), humanFull = human.getHealth();
            test.assertTrue(MonsterMelee.click(zombie, null), "A click lands at once");
            test.assertTrue(human.getHealth() < humanFull, "The human is struck");
            test.assertValueEqual(pig.getHealth(), pigFull, "The nearer pig is not");
            place(zombie, human, 0, -1.5);
            pig.discard();
            // A husk: a native monster that daylight does not burn.
            var nativeMonster = still(zombie, EntityTypes.HUSK, 0, 1.2);
            float nativeFull = nativeMonster.getHealth(), humanAfter = human.getHealth();
            test.runAfterDelay(25, () -> {
                test.assertFalse(MonsterMelee.click(zombie, null), "A native zombie ahead and a human behind: no blow");
                test.runAfterDelay(MonsterMelee.READY_TICKS + 2, () -> {
                    test.assertValueEqual(nativeMonster.getHealth(), nativeFull, "A native monster is never picked");
                    test.assertTrue(human.getHealth() >= humanAfter, "Nor a human behind (a human only heals)");
                    test.assertTrue(MonsterRoles.attack(zombie, nativeMonster), "Aimed at, a native monster is struck");
                    test.succeed();
                });
            });
        });
    }

    /** A zombie's spear looking 40 degrees off turns to the human in front and stabs it at the spear's mob reach. */
    @GameTest(maxTicks = 300)
    public void aZombieSpearTurnsToTheHumanInFront(GameTestHelper test) {
        var zombie = actor(test); var human = actor(test);
        TestTeardown.atEnd(test, () -> { remove(zombie); remove(human); });
        whenArenaTicking(test, zombie, () -> {
            clean(zombie);
            MonsterRoles.select(zombie, "zombie");
            zombie.getInventory().setItem(4, new ItemStack(Items.IRON_SPEAR)); zombie.getInventory().setSelectedSlot(4);
            zombie.setYRot(40); zombie.setYHeadRot(40); zombie.setXRot(0);
            place(zombie, human, 0, 2.3);
            float full = human.getHealth();
            test.assertTrue(MonsterNativeWeapons.stabbing(zombie), "The stab lands");
            test.assertTrue(human.getHealth() < full, "2.0 blocks away, off the aim, the spear finds the human");
            test.succeed();
        });
    }

    /** A skeleton's spear swings natively at the spear's mob reach, 0.875 to 2.375 from the eyes, past the hand's 1.8. */
    @GameTest(maxTicks = 300)
    public void aSkeletonSpearSwingsAtTheSpearsReach(GameTestHelper test) {
        var skeleton = actor(test); var human = actor(test);
        TestTeardown.atEnd(test, () -> { remove(skeleton); remove(human); });
        whenArenaTicking(test, skeleton, () -> {
            clean(skeleton);
            MonsterRoles.select(skeleton, "skeleton");
            skeleton.getInventory().setItem(4, new ItemStack(Items.IRON_SPEAR)); skeleton.getInventory().setSelectedSlot(4);
            face(skeleton);
            place(skeleton, human, 0, 0.9);
            float full = human.getHealth();
            test.assertFalse(MonsterNativeWeapons.stabbing(skeleton), "0.6 blocks away is inside the spear's least reach");
            place(skeleton, human, 0, 2.4);
            test.runAfterDelay(3, () -> {
                test.assertTrue(human.getHealth() < full, "2.1 blocks away the ready spear lands");
                test.succeed();
            });
        });
    }
}
