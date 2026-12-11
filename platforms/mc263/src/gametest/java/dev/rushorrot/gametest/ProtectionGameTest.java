package dev.rushorrot.gametest;

import dev.rushorrot.protection.ProtectionRuntime;
import dev.rushorrot.protection.ProtectionOriginHolder;
import dev.rushorrot.protection.SeatAccess;
import java.util.*;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.Cushion;
import net.minecraft.world.entity.decoration.LeashFenceKnotEntity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.boat.AbstractChestBoat;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.entity.ChiseledBookShelfBlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.entity.ShelfBlockEntity;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.HitResult;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/** Native, headless protection fixtures for a sealed level; no client or computer use. */
public final class ProtectionGameTest {
    @GameTest(maxTicks=200)
    public void nativeDamageEffectsIgnitionKnockbackAndInventoryAreProtected(GameTestHelper test) {
        var fixture = new Fixture(test);
        var protectedPlayer = fixture.player(0);
        var outside = fixture.player(3);
        try (var ignored = fixture.install()) {
            float before = protectedPlayer.getHealth();
            test.assertTrue(!protectedPlayer.hurtServer(fixture.level, fixture.level.damageSources().playerAttack(outside), 5), "Melee into protected player is rejected before damage");
            test.assertValueEqual(protectedPlayer.getHealth(), before, "Protected health is unchanged");
            test.assertTrue(!outside.hurtServer(fixture.level, fixture.level.damageSources().playerAttack(protectedPlayer), 5), "Melee from a protected player is rejected too");
            protectedPlayer.setRemainingFireTicks(200);
            test.assertTrue(protectedPlayer.getRemainingFireTicks() <= 0, "Flaming arrows and ignition cannot leave fire on protected entities");
            test.assertTrue(!protectedPlayer.addEffect(new MobEffectInstance(MobEffects.POISON, 200), outside), "Harmful splash and source-free effects cannot be applied in protection");
            test.assertTrue(!outside.addEffect(new MobEffectInstance(MobEffects.POISON, 200), protectedPlayer), "Harmful effects cannot originate in protection");
            protectedPlayer.setDeltaMovement(Vec3.ZERO);
            protectedPlayer.knockback(3, 1, 0, fixture.level.damageSources().playerAttack(outside), 1, false);
            test.assertValueEqual(protectedPlayer.getDeltaMovement(), Vec3.ZERO, "Native knockback is rejected");
            test.assertTrue(protectedPlayer.ignoreExplosion(new ServerExplosion(fixture.level, null, null, null,
                    fixture.center.add(3, 0, 0), 4, false, Explosion.BlockInteraction.DESTROY)), "Native explosion admission rejects protected targets before blast impulse");
            protectedPlayer.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
            protectedPlayer.drop(false);
            test.assertValueEqual(protectedPlayer.getInventory().getItem(0).getCount(), 3, "Q drop cannot remove a protected inventory stack");
            click(protectedPlayer, 36, 0, net.minecraft.world.inventory.ContainerInput.THROW);
            test.assertValueEqual(protectedPlayer.getInventory().getItem(0).getCount(), 3, "Native inventory THROW packet cannot discard a protected stack");
            click(protectedPlayer, 36, 0, net.minecraft.world.inventory.ContainerInput.PICKUP);
            test.assertTrue(protectedPlayer.getInventory().getItem(0).isEmpty(), "Personal inventory normal PICKUP remains available");
            test.assertValueEqual(protectedPlayer.inventoryMenu.getCarried().getCount(), 3, "Normal pickup moves the stack to the native cursor");
            click(protectedPlayer, -999, 0, net.minecraft.world.inventory.ContainerInput.PICKUP);
            test.assertValueEqual(protectedPlayer.inventoryMenu.getCarried().getCount(), 3, "Clicking outside cannot discard the carried stack");
            for (int header : new int[]{0, 1, 2}) {
                click(protectedPlayer, header == 1 ? 37 : -999,
                        net.minecraft.world.inventory.AbstractContainerMenu.getQuickcraftMask(header, 0),
                        net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT);
            }
            test.assertTrue(protectedPlayer.inventoryMenu.getCarried().isEmpty(), "Native drag begin/end control packets remain available");
            test.assertValueEqual(protectedPlayer.getInventory().getItem(1).getCount(), 3, "Native drag sorts the owned stack into another personal slot");
            click(protectedPlayer, 37, 2, net.minecraft.world.inventory.ContainerInput.SWAP);
            test.assertValueEqual(protectedPlayer.getInventory().getItem(2).getCount(), 3, "Personal hotbar SWAP remains available");
            var external = net.minecraft.world.inventory.ChestMenu.threeRows(71, protectedPlayer.getInventory(), new net.minecraft.world.SimpleContainer(27));
            external.getSlot(0).set(new ItemStack(Items.EMERALD));
            protectedPlayer.containerMenu = external;
            click(protectedPlayer, 0, 0, net.minecraft.world.inventory.ContainerInput.PICKUP);
            test.assertTrue(external.getSlot(0).getItem().is(Items.EMERALD), "A stale external loot-container click remains sealed in protection");
            protectedPlayer.containerMenu = protectedPlayer.inventoryMenu;
            var item = new ItemEntity(fixture.level, fixture.center.x, fixture.center.y, fixture.center.z, new ItemStack(Items.EMERALD));
            item.setNoPickUpDelay(); item.playerTouch(protectedPlayer);
            test.assertTrue(!item.getItem().isEmpty(), "Native collision cannot pick up loot in protection"); item.discard();
        }
        try (var ignored = fixture.empty()) {
            outside.setInvulnerableTime(0);
            test.assertTrue(outside.hurtServer(fixture.level, fixture.level.damageSources().generic(), 1), "Unprotected levels keep native environmental damage");
        } finally { fixture.close(); }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void projectileLaunchSnapshotAndNativeImpactsAreSealed(GameTestHelper test) {
        var fixture = new Fixture(test);
        var inside = fixture.player(0);
        var other = fixture.player(3);
        Arrow reloaded;
        try (var ignored = fixture.install()) {
            var protectedArrow = new Arrow(fixture.level, inside, new ItemStack(Items.ARROW), new ItemStack(Items.BOW));
            var output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
            protectedArrow.saveWithoutId(output);
            reloaded = new Arrow(EntityTypes.ARROW, fixture.level);
            reloaded.load(TagValueInput.create(ProblemReporter.DISCARDING, fixture.level.registryAccess(), output.buildResult()));
            test.assertTrue(((ProtectionOriginHolder)reloaded).ror$protectedOrigin(), "Protected launch snapshot survives native NBT reload");
            var incoming = new TestArrow(fixture.level, other);
            incoming.impact(new EntityHitResult(inside));
            test.assertTrue(incoming.isRemoved(), "Native projectile impact is discarded in a protected level");
            test.assertValueEqual(inside.getHealth(), 20f, "The impact applies no damage");
            test.assertTrue(ProtectionRuntime.rejectProjectilePath(incoming), "Projectile movement in a protected level is rejected");
            protectedArrow.discard();
        }
        try (var ignored = fixture.empty()) {
            test.assertTrue(!other.hurtServer(fixture.level, fixture.level.damageSources().arrow(reloaded, inside), 5), "Lifting protection after a protected launch cannot legitimize the old arrow");
            reloaded.discard();
        } finally { fixture.close(); }
        test.succeed();
    }

    @GameTest(maxTicks=200)
    public void fullHeightBlocksFluidAndExplosionAreSealed(GameTestHelper test) {
        var fixture = new Fixture(test);
        var source = BlockPos.containing(fixture.center.add(3, 0, 0));
        // Setup belongs to an explicit unprotected test scope, never a production bypass.
        try (var setup = fixture.empty()) { fixture.level.setBlock(source, Blocks.WATER.defaultBlockState(), 3); }
        try (var ignored = fixture.install()) {
            var protectedBlock = BlockPos.containing(fixture.center.add(4, 0, 0));
            test.assertTrue(ProtectionRuntime.protectedLevel(fixture.level), "Protection covers the entire level");
            test.assertTrue(!fixture.level.setBlock(protectedBlock, Blocks.DIAMOND_BLOCK.defaultBlockState(), 3), "Player and native block mutations cannot place blocks");
            test.assertTrue(!fixture.level.destroyBlock(protectedBlock.below(), true), "Breaking cannot remove the floor or drop its loot");
            test.assertTrue(!fixture.level.setBlock(protectedBlock.atY(fixture.level.getMaxY() - 2), Blocks.STONE.defaultBlockState(), 3), "Protection extends to maximum build height");
            fixture.level.getFluidState(source).tick(fixture.level, source, fixture.level.getBlockState(source));
            test.assertTrue(fixture.level.getFluidState(protectedBlock).isEmpty(), "Native water cannot spread");
            var explosion = new ServerExplosion(fixture.level, null, null, null, fixture.center, 5, true, Explosion.BlockInteraction.DESTROY);
            test.assertValueEqual(explosion.explode(), 0, "A protected explosion cannot damage or modify anything");
            test.assertTrue(fixture.level.getBlockState(BlockPos.containing(fixture.center).below()).is(Blocks.STONE), "The floor survives native explosion processing");
        } finally { fixture.close(); }
        test.succeed();
    }

    /** Lobby decoration (doors, buttons, levers, lamps, plates, note blocks) stays usable in a sealed level; everything else stays refused. */
    @GameTest(maxTicks=200)
    public void interactiveDecorationWorksInSealedLevel(GameTestHelper test) {
        var fixture = new Fixture(test);
        var base = BlockPos.containing(fixture.center);
        BlockPos oakDoor = base.offset(-6, 0, 0), ironDoor = base.offset(-8, 0, 0);
        BlockPos button = base.offset(-4, 0, 0), wire = base.offset(-3, 0, 0), lamp = base.offset(-2, 0, 0);
        BlockPos lever = base.offset(0, 0, 0), leverLamp = base.offset(1, 0, 0);
        BlockPos noteBlock = base.offset(3, 0, 0), plate = test.absolutePos(new BlockPos(1, 2, 1)), piston = base.offset(7, 0, 0);
        BlockPos redstoneBlock = base.offset(8, 0, 0);
        try (var setup = fixture.empty()) {
            for (var door : List.of(oakDoor, ironDoor)) {
                var block = door == oakDoor ? Blocks.OAK_DOOR : Blocks.IRON_DOOR;
                fixture.level.setBlock(door, block.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER), 3);
                fixture.level.setBlock(door.above(), block.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), 3);
            }
            fixture.level.setBlock(lamp, Blocks.REDSTONE_LAMP.defaultBlockState(), 3);
            fixture.level.setBlock(wire, Blocks.REDSTONE_WIRE.defaultBlockState(), 3);
            fixture.level.setBlock(button, Blocks.STONE_BUTTON.defaultBlockState().setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR), 3);
            fixture.level.setBlock(leverLamp, Blocks.REDSTONE_LAMP.defaultBlockState(), 3);
            fixture.level.setBlock(lever, Blocks.LEVER.defaultBlockState().setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR), 3);
            fixture.level.setBlock(noteBlock, Blocks.NOTE_BLOCK.defaultBlockState(), 3);
            // Chunks around the arena do not expose entities to block queries, so the plate sits inside the test structure.
            fixture.level.setBlock(plate.below(), Blocks.STONE.defaultBlockState(), 3);
            fixture.level.setBlock(plate, Blocks.OAK_PRESSURE_PLATE.defaultBlockState(), 3);
            fixture.level.setBlock(piston, Blocks.PISTON.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.UP), 3);
        }
        var player = fixture.player(0);
        // Entities only become visible to block queries a few ticks after spawning, so the plate is checked in a second step.
        var plateItem = fixture.player(5);
        // It has to stay on the plate until the second step, so it moves by a teleport its client accepts.
        plateItem.teleportTo(plate.getX() + 0.5, plate.getY(), plate.getZ() + 0.5);
        try (var ignored = fixture.install()) {
            // Right click opens and closes a door; sneaking keeps the block untouched.
            test.assertTrue(!fixture.level.getBlockState(oakDoor).getValue(DoorBlock.OPEN), "Door starts closed");
            use(player, oakDoor, Direction.SOUTH, false);
            test.assertTrue(fixture.level.getBlockState(oakDoor).getValue(DoorBlock.OPEN), "Right click opens the door");
            use(player, oakDoor, Direction.SOUTH, false);
            test.assertTrue(!fixture.level.getBlockState(oakDoor).getValue(DoorBlock.OPEN), "Right click closes the door again");
            use(player, oakDoor, Direction.SOUTH, true);
            test.assertTrue(!fixture.level.getBlockState(oakDoor).getValue(DoorBlock.OPEN), "Sneaking right click leaves the door alone");

            // Held items never act on the world: neither through a sneaking click nor through a block that ignores the hand.
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STONE, 4));
            use(player, oakDoor, Direction.EAST, true);
            test.assertTrue(fixture.level.getBlockState(oakDoor.east()).isAir(), "Sneaking with a block does not place it beside the door");
            use(player, base.below().offset(-1, 0, 0), Direction.UP, false);
            test.assertTrue(fixture.level.getBlockState(base.offset(-1, 0, 0)).isAir(), "A block cannot be placed on the floor");
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.PIG_SPAWN_EGG));
            use(player, ironDoor, Direction.EAST, false);
            test.assertTrue(fixture.level.getBlockState(ironDoor).is(Blocks.IRON_DOOR) && !fixture.level.getBlockState(ironDoor).getValue(DoorBlock.OPEN), "Vanilla ignores a hand click on an iron door");
            test.assertTrue(fixture.level.getEntitiesOfClass(net.minecraft.world.entity.animal.pig.Pig.class, new net.minecraft.world.phys.AABB(ironDoor).inflate(3)).isEmpty(),
                    "A spawn egg passing through an iron door click does not act on the sealed level");
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);

            // Button to lamp through redstone dust; the button pops back by its own scheduled tick.
            use(player, button, Direction.UP, false);
            test.assertTrue(fixture.level.getBlockState(button).getValue(ButtonBlock.POWERED), "Button is pressed");
            test.assertTrue(fixture.level.getBlockState(lamp).getValue(RedstoneLampBlock.LIT), "Dust carries the press to the lamp");
            fixture.level.getBlockState(button).tick(fixture.level, button, fixture.level.getRandom());
            fixture.level.getBlockState(lamp).tick(fixture.level, lamp, fixture.level.getRandom());
            test.assertTrue(!fixture.level.getBlockState(button).getValue(ButtonBlock.POWERED), "Button pops back");
            test.assertTrue(!fixture.level.getBlockState(lamp).getValue(RedstoneLampBlock.LIT), "Lamp goes out after the button releases");

            use(player, lever, Direction.UP, false);
            test.assertTrue(fixture.level.getBlockState(leverLamp).getValue(RedstoneLampBlock.LIT), "Lever lights the lamp next to it");

            int note = fixture.level.getBlockState(noteBlock).getValue(NoteBlock.NOTE);
            use(player, noteBlock, Direction.UP, false);
            test.assertValueEqual(fixture.level.getBlockState(noteBlock).getValue(NoteBlock.NOTE), note + 1, "Right click tunes the note block");


            // Everything that replaces, removes or moves blocks stays sealed.
            ProtectionRuntime.ownedWrite(fixture.level, () -> fixture.level.setBlock(redstoneBlock, Blocks.REDSTONE_BLOCK.defaultBlockState(), 3));
            test.assertTrue(!fixture.level.getBlockState(piston).getValue(BlockStateProperties.EXTENDED), "A powered piston does not extend");
            test.assertTrue(fixture.level.getBlockState(piston.above()).isAir(), "No piston head appears");
            test.assertTrue(!fixture.level.setBlock(oakDoor, Blocks.STONE.defaultBlockState(), 3), "A door cannot be turned into another block");
            test.assertTrue(fixture.level.getBlockState(oakDoor).is(Blocks.OAK_DOOR), "The door is still a door");
            test.assertTrue(!fixture.level.setBlock(lamp, Blocks.AIR.defaultBlockState(), 3), "A lamp cannot be removed by a write");
            test.assertTrue(!fixture.level.destroyBlock(oakDoor, true), "destroyBlock stays refused for interactive blocks");
            player.setGameMode(GameType.CREATIVE);
            player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, oakDoor, Direction.SOUTH, 20));
            test.assertTrue(fixture.level.getBlockState(oakDoor).is(Blocks.OAK_DOOR), "A player cannot break the door");
        } catch (RuntimeException | Error failure) { fixture.close(); throw failure; }
        test.runAfterDelay(20, () -> {
            try (var ignored = fixture.install()) {
                // The standing player may already have pressed it while the level was unprotected: reset, then press under protection.
                ProtectionRuntime.ownedWrite(fixture.level, () -> fixture.level.setBlock(plate, Blocks.OAK_PRESSURE_PLATE.defaultBlockState(), 3));
                fixture.level.getBlockState(plate).entityInside(fixture.level, plate, plateItem, InsideBlockEffectApplier.NOOP, true);
                test.assertTrue(fixture.level.getBlockState(plate).getValue(PressurePlateBlock.POWERED), "An entity on a plate presses it");
            } finally { fixture.close(); }
            test.succeed();
        });
    }

    /**
     * Issue #159: in a sealed level a plain right click sits on cushions, boats, rafts, chest boats and plain minecarts,
     * as in vanilla, and nothing else does: the seats stay put under their riders and in the air, cannot be broken,
     * and their chests stay shut.
     */
    /**
     * The mobs a pack brings into the camp are part of the scenery: a zombie's blow and a creeper's blast hurt nobody and
     * break nothing, a zombie picks up no item lying there (a monster coin would be lost), an idle boat takes no mob in
     * (it is a seat) and a villager lies down in no bed. The same zombie and boat outside the sealed level do take, so the
     * test sees the protection and not an idle mob. Every tick a test checks is driven by hand, within one step; the
     * arena's chunks are forced only so that they are entity-ticking, as a camp's are around its players: a living
     * entity elsewhere is not pushable ({@code LivingEntity.isPushable}), and no boat would take it in anyway.
     */
    @GameTest(maxTicks=200)
    public void campMobsHurtBreakTakeAndOccupyNothing(GameTestHelper test) {
        var fixture = new Fixture(test);
        var chunks = fixture.arena.chunks();
        test.startSequence().thenWaitUntil(fixture::ready)
                .thenExecute(() -> {
                    for (var chunk : chunks) fixture.level.setChunkForced(chunk.x(), chunk.z(), true);
                    dev.rushorrot.gametest.TestTeardown.atEnd(test, () -> { for (var chunk : chunks) fixture.level.setChunkForced(chunk.x(), chunk.z(), false); });
                })
                .thenWaitUntil(() -> test.assertTrue(fixture.level.isPositionEntityTicking(BlockPos.containing(fixture.center)), "The arena is entity-ticking"))
                .thenExecute(() -> campMobs(test, fixture)).thenSucceed();
    }
    private static void campMobs(GameTestHelper test, Fixture fixture) {
        var level = fixture.level;
        test.assertTrue(level.getGameRules().get(net.minecraft.world.level.gamerules.GameRules.MOB_GRIEFING), "Mobs may grief here by the rules");
        net.minecraft.world.entity.monster.zombie.Zombie zombie, outsider;
        net.minecraft.world.entity.monster.Creeper creeper;
        AbstractBoat boat, freeBoat;
        net.minecraft.world.entity.animal.pig.Pig pig, freePig;
        net.minecraft.world.entity.npc.villager.Villager villager;
        ItemEntity sword, freeSword;
        var bed = BlockPos.containing(fixture.center.add(7, 0, -1));
        try (var setup = fixture.empty()) {
            zombie = fixture.spawn(EntityTypes.ZOMBIE, fixture.center.add(-7, 0, 0));
            outsider = fixture.spawn(EntityTypes.ZOMBIE, fixture.center.add(-7, 0, 2));
            for (var z : List.of(zombie, outsider)) z.setCanPickUpLoot(true);
            sword = loose(level, zombie.position());
            freeSword = loose(level, outsider.position());
            boat = fixture.spawn(EntityTypes.OAK_BOAT, fixture.center.add(-3, 0, 0));
            pig = fixture.spawn(EntityTypes.PIG, fixture.center.add(-3, 0, 0));
            freeBoat = fixture.spawn(EntityTypes.OAK_BOAT, fixture.center.add(-3, 0, 2));
            freePig = fixture.spawn(EntityTypes.PIG, fixture.center.add(-3, 0, 2));
            creeper = fixture.spawn(EntityTypes.CREEPER, fixture.center.add(2, 0, 0));
            villager = fixture.spawn(EntityTypes.VILLAGER, fixture.center.add(7, 0, 1));
            placeBed(level, bed.south(), Direction.NORTH);
            // Outside the sealed level, the zombie takes its sword and the boat its pig.
            outsider.aiStep();
            freeBoat.tick();
        }
        test.assertTrue(freeSword.isRemoved() && outsider.getMainHandItem().is(Items.DIAMOND_SWORD), "Unsealed, a zombie picks up a sword");
        test.assertTrue(freePig.getVehicle() == freeBoat, "Unsealed, an idle boat takes in a pig");
        var victim = fixture.player(3);
        var floor = BlockPos.containing(creeper.position()).below();
        try (var ignored = fixture.install()) {
            zombie.aiStep();
            test.assertTrue(!sword.isRemoved() && zombie.getMainHandItem().isEmpty(), "A camp zombie picks up nothing");
            zombie.doHurtTarget(level, victim);
            test.assertValueEqual(victim.getHealth(), 20f, "A camp zombie's blow hurts nobody");
            boat.tick();
            test.assertTrue(!pig.isPassenger(), "A camp boat takes no pig in");
            test.assertTrue(!villager.startSleeping(bed) && !villager.isSleeping(), "A camp villager does not lie down in a bed");
            test.assertTrue(!level.getBlockState(bed).getValue(AbstractBedBlock.OCCUPIED), "…and the bed stays free");
            creeper.ignite();
            for (int tick = 0; tick < 60 && creeper.isAlive(); tick++) creeper.tick();
            test.assertTrue(!creeper.isAlive(), "The creeper's fuse ran out");
            test.assertTrue(level.getBlockState(floor).is(Blocks.STONE), "Its blast breaks nothing");
            test.assertValueEqual(victim.getHealth(), 20f, "…and hurts nobody");
        } finally {
            for (var e : List.<Entity>of(zombie, outsider, sword, freeSword, boat, freeBoat, pig, freePig, villager)) e.discard();
            fixture.close();
        }
    }
    private static ItemEntity loose(ServerLevel level, Vec3 at) {
        var item = new ItemEntity(level, at.x, at.y, at.z, new ItemStack(Items.DIAMOND_SWORD));
        item.setDeltaMovement(Vec3.ZERO);
        item.setNoPickUpDelay();
        level.addFreshEntity(item);
        return item;
    }

    @GameTest(maxTicks=200)
    public void campSeatsSitButStayPutAndKeepTheirChestsShut(GameTestHelper test) {
        var fixture = new Fixture(test);
        test.startSequence().thenWaitUntil(fixture::ready).thenExecute(() -> campSeats(test, fixture)).thenSucceed();
    }
    private static void campSeats(GameTestHelper test, Fixture fixture) {
        Cushion cushion; AbstractBoat boat, raft, leashedBoat, hovering; AbstractChestBoat chestBoat;
        AbstractMinecart minecart, chestMinecart, hoveringCart; LeashFenceKnotEntity knot;
        var fence = BlockPos.containing(fixture.center.add(-7, 0, 2));
        try (var setup = fixture.empty()) {
            cushion = fixture.spawn(EntityTypes.CUSHION, fixture.center.add(-6, 0, -1));
            boat = fixture.spawn(EntityTypes.OAK_BOAT, fixture.center.add(-4, 0, -1));
            chestBoat = fixture.spawn(EntityTypes.OAK_CHEST_BOAT, fixture.center.add(-1, 0, -1));
            raft = fixture.spawn(EntityTypes.BAMBOO_RAFT, fixture.center.add(2, 0, -1));
            minecart = fixture.spawn(EntityTypes.MINECART, fixture.center.add(5, 0, -1));
            chestMinecart = fixture.spawn(EntityTypes.CHEST_MINECART, fixture.center.add(7, 0, -1));
            leashedBoat = fixture.spawn(EntityTypes.OAK_BOAT, fixture.center.add(-4, 0, 2));
            hovering = fixture.spawn(EntityTypes.OAK_BOAT, fixture.center.add(4, 3, 2));
            hoveringCart = fixture.spawn(EntityTypes.MINECART, fixture.center.add(7, 3, 2));
            fixture.level.setBlock(fence, Blocks.OAK_FENCE.defaultBlockState(), 3);
            knot = LeashFenceKnotEntity.getOrCreateKnot(fixture.level, fence);
            leashedBoat.setLeashedTo(knot, true);
        }
        var sitter = fixture.player(0);
        var first = fixture.client(1);
        var second = fixture.player(2);
        var third = fixture.player(3);
        var captain = fixture.player(4);
        var stowaway = fixture.player(5);
        var rafter = fixture.player(6);
        var carter = fixture.player(7);
        var holder = fixture.player(8);
        try (var ignored = fixture.install()) {
            test.assertTrue(ProtectionRuntime.protectedLevel(fixture.level), "The seats stand in a sealed level");
            interact(sitter, cushion, true);
            test.assertTrue(!sitter.isPassenger(), "Sneaking does not sit down on a cushion");
            interact(sitter, cushion, false);
            test.assertTrue(sitter.getVehicle() == cushion, "A plain right click sits on a cushion");

            var driver = first.player();
            interact(driver, boat, false);
            interact(second, boat, false);
            interact(third, boat, false);
            test.assertTrue(driver.getVehicle() == boat && second.getVehicle() == boat, "A boat seats two");
            test.assertTrue(!third.isPassenger(), "A third player finds the boat full");

            // A chest boat: sneaking (vanilla's way into its chest) neither opens it nor seats anyone.
            interact(captain, chestBoat, true);
            test.assertTrue(!captain.isPassenger() && captain.containerMenu == captain.inventoryMenu, "Sneaking leaves the chest boat shut");
            interact(captain, chestBoat, false);
            test.assertTrue(captain.getVehicle() == chestBoat, "A plain right click sits in a chest boat");
            interact(stowaway, chestBoat, false);
            test.assertTrue(!stowaway.isPassenger() && stowaway.containerMenu == stowaway.inventoryMenu,
                    "A full chest boat neither seats nor opens for a second player");
            captain.connection.handlePlayerCommand(new ServerboundPlayerCommandPacket(captain, ServerboundPlayerCommandPacket.Action.OPEN_INVENTORY));
            test.assertTrue(captain.containerMenu == captain.inventoryMenu, "The inventory key does not open the chest of the boat one sits in");
            test.assertTrue(stowaway.openMenu(chestBoat).isEmpty(), "No path opens a sealed chest boat's menu");

            interact(rafter, raft, false);
            test.assertTrue(rafter.getVehicle() == raft, "A raft seats like a boat");
            interact(carter, minecart, false);
            test.assertTrue(carter.getVehicle() == minecart, "A plain minecart seats");
            interact(stowaway, chestMinecart, false);
            test.assertTrue(!stowaway.isPassenger() && stowaway.containerMenu == stowaway.inventoryMenu, "A chest minecart neither seats nor opens");
            test.assertTrue(stowaway.openMenu((net.minecraft.world.MenuProvider) chestMinecart).isEmpty(), "No path opens a sealed chest minecart's menu");

            // What vanilla would do with a lead or shears in hand comes before seating, so those clicks stay sealed.
            holder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.LEAD));
            interact(holder, hovering, false);
            test.assertTrue(!holder.isPassenger() && !hovering.isLeashed(), "A lead in hand neither seats nor ties the boat");
            holder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.SHEARS));
            interact(holder, leashedBoat, false);
            test.assertTrue(!holder.isPassenger() && leashedBoat.getLeashHolder() == knot, "Shears neither seat nor cut the boat's leash");
            holder.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);

            // Seats cannot be broken: neither by the attack packet nor by native damage.
            for (var seat : List.<Entity>of(cushion, boat, chestBoat, raft, minecart, chestMinecart)) {
                holder.setGameMode(GameType.CREATIVE);
                attack(holder, seat);
                holder.setGameMode(GameType.SURVIVAL);
                attack(holder, seat);
                test.assertTrue(!seat.hurtOrSimulate(fixture.level.damageSources().playerAttack(holder), 100), "Native damage is refused: " + seat);
                test.assertTrue(seat.isAlive(), "A seat survives attacks: " + seat);
            }

            // The rider's client moves the boat it steers (vanilla trusts it): the server keeps the boat and puts the client back.
            var position = boat.position();
            first.clearPackets();
            driver.connection.handleMoveVehicle(new ServerboundMoveVehiclePacket(PositionAndRotation.of(position.add(2, 0, 1), boat.getYRot() + 30, 0), false));
            test.assertTrue(boat.position().equals(position), "A paddling rider does not move a sealed boat: " + boat.position());
            test.assertTrue(first.packets(ClientboundMoveVehiclePacket.class).stream().anyMatch(packet -> packet.movingTo().position().equals(position)),
                    "The rider's client is put back where the boat stands");
            first.clearPackets();
            driver.connection.handleMoveVehicle(ServerboundMoveVehiclePacket.fromEntity(boat));
            test.assertTrue(first.packets(ClientboundMoveVehiclePacket.class).isEmpty(), "A rider keeping still gets no correction");

            // The server's own vehicle physics: a boat and a minecart in the air do not fall, nor slide on the floor.
            var boatAt = hovering.position(); var cartAt = hoveringCart.position();
            hovering.setDeltaMovement(.5, 0, .5); hoveringCart.setDeltaMovement(.5, 0, .5);
            for (int tick = 0; tick < 5; tick++) { hovering.tick(); hoveringCart.tick(); }
            test.assertTrue(hovering.position().equals(boatAt) && hoveringCart.position().equals(cartAt),
                    "Sealed vehicles stay where they stand: " + hovering.position() + ", " + hoveringCart.position());
            for (var seat : List.<Entity>of(cushion, boat, chestBoat, raft, minecart)) test.assertTrue(seat.isVehicle(), "Riders stay seated: " + seat);
        } catch (RuntimeException | Error failure) { fixture.close(); throw failure; }
        try (var ignored = fixture.empty()) {
            var boatAt = hovering.position(); var cartAt = hoveringCart.position();
            for (int tick = 0; tick < 5; tick++) { hovering.tick(); hoveringCart.tick(); }
            test.assertTrue(hovering.getY() < boatAt.y && hoveringCart.getY() < cartAt.y, "Outside a sealed level the same vehicles fall as in vanilla");
        } finally {
            for (var player : List.of(sitter, first.player(), second, captain, rafter, carter)) player.stopRiding();
            for (var entity : List.<Entity>of(cushion, boat, chestBoat, raft, minecart, chestMinecart, leashedBoat, hovering, hoveringCart, knot)) entity.discard();
            fixture.close();
        }
    }

    /**
     * Seats and hung decoration break in vanilla without anyone hitting them: fire and lava call {@code hurtServer}
     * directly, lightning ({@code Entity.thunderHit}) too, or kills a cushion outright, and a hung entity whose support
     * is gone falls off on its next check. In a sealed level none of it breaks or drops anything; outside, all of it does.
     */
    @GameTest(maxTicks=200)
    public void campSeatsAndFramesSurviveFireLavaAndLightning(GameTestHelper test) {
        var fixture = new Fixture(test);
        test.startSequence().thenWaitUntil(fixture::ready).thenExecute(() -> environmentalDamage(test, fixture)).thenSucceed();
    }
    private static void environmentalDamage(GameTestHelper test, Fixture fixture) {
        var level = fixture.level;
        var area = new net.minecraft.world.phys.AABB(fixture.center, fixture.center).inflate(9, 4, 3);
        record Decoration(Cushion cushion, AbstractBoat boat, AbstractMinecart minecart, net.minecraft.world.entity.decoration.ItemFrame frame) {
            List<Entity> all() { return List.of(cushion, boat, minecart, frame); }
        }
        java.util.function.IntFunction<Decoration> place = z -> {
            var frame = new net.minecraft.world.entity.decoration.ItemFrame(level, BlockPos.containing(fixture.center.add(6, 0, z)), Direction.UP);
            frame.setItem(new ItemStack(Items.DIAMOND));
            if (!level.addFreshEntity(frame)) throw new IllegalStateException("Could not hang the frame");
            return new Decoration(fixture.spawn(EntityTypes.CUSHION, fixture.center.add(-6, 0, z)), fixture.spawn(EntityTypes.OAK_BOAT, fixture.center.add(-2, 0, z)),
                    fixture.spawn(EntityTypes.MINECART, fixture.center.add(2, 0, z)), frame);
        };
        var bolt = Objects.requireNonNull(EntityTypes.LIGHTNING_BOLT.create(level, EntitySpawnReason.COMMAND));
        var sources = level.damageSources();
        // A frame on a block that is then taken away: it no longer survives.
        var support = BlockPos.containing(fixture.center.add(0, 1, 1));
        Decoration sealed, open;
        net.minecraft.world.entity.decoration.ItemFrame hanging;
        try (var setup = fixture.empty()) {
            sealed = place.apply(-1);
            open = place.apply(1);
            level.setBlock(support, Blocks.STONE.defaultBlockState(), 3);
            hanging = new net.minecraft.world.entity.decoration.ItemFrame(level, support.above(), Direction.UP);
            hanging.setItem(new ItemStack(Items.EMERALD));
            level.addFreshEntity(hanging);
            level.setBlock(support, Blocks.AIR.defaultBlockState(), 3);
        }
        try {
            try (var ignored = fixture.install()) {
                for (var entity : sealed.all()) {
                    test.assertFalse(entity.hurtServer(level, sources.inFire(), 100), "Fire is refused: " + entity);
                    test.assertFalse(entity.hurtServer(level, sources.lava(), 100), "Lava is refused: " + entity);
                    entity.lavaHurt();
                    entity.thunderHit(level, bolt);
                    test.assertTrue(entity.isAlive(), "Fire, lava and lightning leave it standing: " + entity);
                }
                test.assertTrue(sealed.frame().getItem().is(Items.DIAMOND), "The frame keeps what it shows");
                for (int tick = 0; tick <= 100; tick++) hanging.tick();
                test.assertTrue(hanging.isAlive() && hanging.getItem().is(Items.EMERALD), "A frame with nothing under it stays hung");
                test.assertTrue(level.getEntitiesOfClass(ItemEntity.class, area).isEmpty(), "Nothing dropped");
            }
            try (var ignored = fixture.empty()) {
                open.cushion().thunderHit(level, bolt);
                test.assertTrue(open.boat().hurtServer(level, sources.lava(), 100), "Lava breaks a boat outside");
                test.assertTrue(open.minecart().hurtServer(level, sources.inFire(), 100), "Fire breaks a minecart outside");
                // 26.3's BlockAttachedEntity.thunderHit does nothing: lightning leaves frames and paintings alone.
                open.frame().thunderHit(level, bolt);
                test.assertTrue(open.frame().getItem().is(Items.DIAMOND), "Lightning leaves a frame alone even outside");
                test.assertTrue(open.frame().hurtServer(level, sources.inFire(), 1), "Fire reaches a frame outside");
                test.assertTrue(open.cushion().isRemoved() && open.boat().isRemoved() && open.minecart().isRemoved(), "Outside, all three break");
                test.assertTrue(open.frame().getItem().isEmpty(), "Outside, fire knocks the frame's item out");
                for (int tick = 0; tick <= 100; tick++) hanging.tick();
                test.assertTrue(hanging.isRemoved(), "Outside, a frame with nothing under it falls");
                test.assertTrue(level.getEntitiesOfClass(ItemEntity.class, area).size() >= 5, "Outside, they drop as vanilla: "
                        + level.getEntitiesOfClass(ItemEntity.class, area));
            }
        } finally {
            try (var cleanup = fixture.empty()) {
                for (var entity : sealed.all()) entity.discard();
                for (var entity : open.all()) entity.discard();
                hanging.discard();
                for (var item : level.getEntitiesOfClass(ItemEntity.class, area)) item.discard();
            }
            fixture.close();
        }
    }

    /**
     * Issue #159 point 6: the decoration packs bring into the camp (#158) opens no hole in its protection. Nothing is
     * brushed, broken by a projectile, taken from or put into a shelf, bookshelf, pot, lectern, jukebox or campfire,
     * nothing knocked down or undressed (armor stands, mannequins), and no lead comes off a knot.
     */
    @GameTest(maxTicks=200)
    public void campDecorationKeepsItsItemsAndShape(GameTestHelper test) {
        var fixture = new Fixture(test);
        test.startSequence().thenWaitUntil(fixture::ready).thenExecute(() -> campDecoration(test, fixture)).thenSucceed();
    }
    private static void campDecoration(GameTestHelper test, Fixture fixture) {
        var base = BlockPos.containing(fixture.center);
        var sand = base.offset(-7, 0, -2); var gravel = base.offset(-6, 0, -2);
        var shelf = base.offset(-4, 0, -2); var bookshelf = base.offset(-2, 0, -2);
        var pot = base.offset(0, 0, -2); var lectern = base.offset(2, 0, -2);
        var jukebox = base.offset(4, 0, -2); var campfire = base.offset(6, 0, -2);
        var fence = base.offset(-6, 0, 2);
        ArmorStand stand; Mannequin mannequin; LeashFenceKnotEntity knot; net.minecraft.world.entity.animal.pig.Pig pig;
        try (var setup = fixture.empty()) {
            fixture.level.setBlock(sand, Blocks.SUSPICIOUS_SAND.defaultBlockState(), 3);
            fixture.level.setBlock(gravel, Blocks.SUSPICIOUS_GRAVEL.defaultBlockState(), 3);
            fixture.level.setBlock(shelf, Blocks.OAK_SHELF.defaultBlockState(), 3);
            fixture.level.setBlock(bookshelf, Blocks.CHISELED_BOOKSHELF.defaultBlockState(), 3);
            fixture.level.setBlock(pot, Blocks.DECORATED_POT.defaultBlockState(), 3);
            fixture.level.setBlock(lectern, Blocks.LECTERN.defaultBlockState(), 3);
            fixture.level.setBlock(jukebox, Blocks.JUKEBOX.defaultBlockState(), 3);
            fixture.level.setBlock(campfire, Blocks.CAMPFIRE.defaultBlockState(), 3);
            fixture.level.setBlock(fence, Blocks.OAK_FENCE.defaultBlockState(), 3);
            ((ShelfBlockEntity) fixture.level.getBlockEntity(shelf)).getItems().set(1, new ItemStack(Items.EMERALD));
            ((ChiseledBookShelfBlockEntity) fixture.level.getBlockEntity(bookshelf)).setItem(0, new ItemStack(Items.BOOK));
            ((DecoratedPotBlockEntity) fixture.level.getBlockEntity(pot)).setTheItem(new ItemStack(Items.DIAMOND));
            LecternBlock.tryPlaceBook(null, fixture.level, lectern, fixture.level.getBlockState(lectern), new ItemStack(Items.WRITABLE_BOOK));
            ((JukeboxBlockEntity) fixture.level.getBlockEntity(jukebox)).setSongItemWithoutPlaying(new ItemStack(Items.MUSIC_DISC_CAT));
            stand = fixture.spawn(EntityTypes.ARMOR_STAND, fixture.center.add(-2, 0, 2));
            stand.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
            mannequin = fixture.spawn(EntityTypes.MANNEQUIN, fixture.center.add(1, 0, 2));
            mannequin.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.GOLDEN_HELMET));
            knot = LeashFenceKnotEntity.getOrCreateKnot(fixture.level, fence);
            pig = fixture.spawn(EntityTypes.PIG, fixture.center.add(-4, 0, 2));
            pig.setLeashedTo(knot, true);
        }
        var player = fixture.player(0);
        var archer = fixture.player(3);
        try (var ignored = fixture.install()) {
            // Brushing starts as a use on the block: sealed, so it never begins and no loot falls out.
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.BRUSH));
            for (var buried : List.of(sand, gravel)) {
                use(player, buried, Direction.SOUTH, false);
                test.assertTrue(!player.isUsingItem(), "A brush does not start brushing " + fixture.level.getBlockState(buried));
            }
            player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
            test.assertTrue(!player.isUsingItem(), "A brush used in the air does not start either");
            test.assertTrue(fixture.level.getBlockState(sand).is(Blocks.SUSPICIOUS_SAND) && fixture.level.getBlockState(gravel).is(Blocks.SUSPICIOUS_GRAVEL),
                    "Suspicious blocks stay as they are");

            // A projectile breaks no pot: the hit is dropped, and the pot's own reaction cannot destroy it either.
            var arrow = new TestArrow(fixture.level, archer);
            var potHit = new BlockHitResult(Vec3.atCenterOf(pot), Direction.SOUTH, pot, false);
            arrow.impact(potHit);
            fixture.level.getBlockState(pot).onProjectileHit(fixture.level, fixture.level.getBlockState(pot), potHit, arrow);
            test.assertTrue(fixture.level.getBlockState(pot).is(Blocks.DECORATED_POT), "A projectile does not break a decorated pot");

            // Right clicks with an empty hand (take) and with an item (put) leave every container as it was.
            for (var held : List.of(ItemStack.EMPTY, new ItemStack(Items.BOOK), new ItemStack(Items.MUSIC_DISC_13), new ItemStack(Items.BEEF), new ItemStack(Items.WRITABLE_BOOK))) {
                for (var block : List.of(shelf, bookshelf, pot, lectern, jukebox, campfire)) {
                    player.setItemInHand(InteractionHand.MAIN_HAND, held.copy());
                    use(player, block, Direction.SOUTH, false);
                    use(player, block, Direction.SOUTH, true);
                    test.assertTrue(ItemStack.matches(player.getMainHandItem(), held), "The hand keeps " + held + " after clicking " + fixture.level.getBlockState(block));
                    test.assertTrue(player.containerMenu == player.inventoryMenu, "No menu opens on " + fixture.level.getBlockState(block));
                }
            }
            var shelfItems = ((ShelfBlockEntity) fixture.level.getBlockEntity(shelf)).getItems();
            test.assertTrue(shelfItems.get(1).is(Items.EMERALD) && shelfItems.get(0).isEmpty() && shelfItems.get(2).isEmpty(), "The shelf keeps its items: " + shelfItems);
            var books = (ChiseledBookShelfBlockEntity) fixture.level.getBlockEntity(bookshelf);
            test.assertTrue(books.getItem(0).is(Items.BOOK) && books.getItems().stream().skip(1).allMatch(ItemStack::isEmpty), "The bookshelf keeps its books");
            test.assertTrue(((DecoratedPotBlockEntity) fixture.level.getBlockEntity(pot)).getTheItem().is(Items.DIAMOND), "The pot keeps its item");
            test.assertTrue(((LecternBlockEntity) fixture.level.getBlockEntity(lectern)).getBook().is(Items.WRITABLE_BOOK), "The lectern keeps its book");
            test.assertTrue(((JukeboxBlockEntity) fixture.level.getBlockEntity(jukebox)).getTheItem().is(Items.MUSIC_DISC_CAT), "The jukebox keeps its disc");
            test.assertTrue(((CampfireBlockEntity) fixture.level.getBlockEntity(campfire)).getItems().stream().allMatch(ItemStack::isEmpty), "Nothing is cooked on the campfire");
            test.assertTrue(fixture.level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(Vec3.atLowerCornerOf(sand), Vec3.atLowerCornerOf(campfire.above())).inflate(2)).isEmpty(),
                    "Nothing dropped");

            // Armor stands and mannequins: neither dressed, undressed, knocked down nor broken.
            for (var held : List.of(ItemStack.EMPTY, new ItemStack(Items.DIAMOND_HELMET))) {
                for (var figure : List.<LivingEntity>of(stand, mannequin)) {
                    player.setItemInHand(InteractionHand.MAIN_HAND, held.copy());
                    interact(player, figure, false);
                    interact(player, figure, true);
                    test.assertTrue(ItemStack.matches(player.getMainHandItem(), held), "The hand keeps " + held + " after clicking " + figure);
                }
            }
            test.assertTrue(stand.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET) && mannequin.getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET),
                    "Figures keep what they wear");

            // A lead on a knot stays tied: neither right click (vanilla hands the leash over) nor left click (vanilla breaks the knot).
            for (var held : List.of(ItemStack.EMPTY, new ItemStack(Items.SHEARS), new ItemStack(Items.LEAD))) {
                player.setItemInHand(InteractionHand.MAIN_HAND, held.copy());
                interact(player, knot, false);
                interact(player, knot, true);
                interact(player, pig, false);
            }
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            test.assertTrue(pig.getLeashHolder() == knot, "The pig stays tied to the knot: " + pig.getLeashHolder());

            for (var target : List.<Entity>of(stand, mannequin, knot)) {
                for (var mode : List.of(GameType.SURVIVAL, GameType.CREATIVE)) { player.setGameMode(mode); attack(player, target); }
                test.assertTrue(!target.hurtOrSimulate(fixture.level.damageSources().playerAttack(player), 100), "Native damage is refused: " + target);
                test.assertTrue(target.isAlive(), "Left clicks leave " + target + " in place");
            }
            player.setGameMode(GameType.SURVIVAL);
            test.assertTrue(pig.getLeashHolder() == knot, "The knot still holds the lead after left clicks");
        } catch (RuntimeException | Error failure) { fixture.close(); throw failure; }
        try (var cleanup = fixture.empty()) {
            for (var entity : List.<Entity>of(stand, mannequin, knot, pig)) entity.discard();
        } finally { fixture.close(); }
    }

    /**
     * Issue #159: a {@link SeatAccess} rule is asked before anyone sits or lies down, with the seat entity or the bed's
     * head; a refusal keeps the player standing and tells them why on the action bar, once per click.
     */
    @GameTest(maxTicks=200)
    public void seatAccessRulesRefuseSeatsAndBedsWithReason(GameTestHelper test) {
        var fixture = new Fixture(test);
        test.startSequence().thenWaitUntil(fixture::ready).thenExecute(() -> seatAccessRules(test, fixture)).thenSucceed();
    }
    private static void seatAccessRules(GameTestHelper test, Fixture fixture) {
        var foot = BlockPos.containing(fixture.center.add(-3, 0, 1));
        var head = foot.north();
        Cushion cushion;
        try (var setup = fixture.empty()) {
            cushion = fixture.spawn(EntityTypes.CUSHION, fixture.center.add(3, 0, 1));
            placeBed(fixture.level, foot, Direction.NORTH);
        }
        var client = fixture.client(0);
        var player = client.player();
        var asked = new ArrayList<SeatAccess.Seat>();
        try (var ignored = fixture.install()) {
            try (var rule = SeatAccess.register(fixture.level.getServer(), (who, seat) -> {
                asked.add(seat);
                return who == player ? Optional.of("测试规则：先别坐") : Optional.empty();
            })) {
                client.clearPackets();
                interact(player, cushion, false);
                test.assertTrue(!player.isPassenger(), "A refused player does not sit down");
                test.assertTrue(!asked.isEmpty() && asked.stream().allMatch(seat -> seat instanceof SeatAccess.Ride ride && ride.vehicle() == cushion),
                        "The rule is asked about the cushion: " + asked);
                test.assertValueEqual(refusals(client), 1, "The refusal is told once");

                asked.clear(); client.clearPackets();
                use(player, foot, Direction.UP, false);
                test.assertTrue(!player.isSleeping(), "A refused player does not lie down");
                test.assertTrue(!asked.isEmpty() && asked.stream().allMatch(seat -> seat instanceof SeatAccess.Bed bed && bed.head().equals(head)),
                        "The rule is asked about the bed's head, whichever half was clicked: " + asked);
                test.assertValueEqual(refusals(client), 1, "The refusal is told once, however many guards ask about the click");
                // Without the camp's hint router the line goes straight to the action bar (the camp suite checks the routed one).
                if (dev.rushorrot.lobby.LobbyInteractions.get(fixture.level.getServer()).isEmpty())
                    test.assertTrue(client.packets(ClientboundSetActionBarTextPacket.class).stream().anyMatch(packet -> packet.text().getString().contains("先别坐")),
                            "The reason shows on the action bar");
            }
            asked.clear();
            interact(player, cushion, false);
            test.assertTrue(asked.isEmpty() && player.getVehicle() == cushion, "Once the rule is closed, the cushion seats again");
            player.stopRiding();

            // The bed's own flag is a state change of the same block, which a sealed level lets through; nothing else is.
            var state = fixture.level.getBlockState(head);
            test.assertTrue(fixture.level.setBlock(head, state.setValue(AbstractBedBlock.OCCUPIED, true), 3), "A bed can be marked occupied");
            test.assertTrue(fixture.level.setBlock(head, state.setValue(AbstractBedBlock.OCCUPIED, false), 3), "and freed again");
            test.assertTrue(!fixture.level.setBlock(head, Blocks.AIR.defaultBlockState(), 3) && !fixture.level.destroyBlock(foot, true),
                    "A bed cannot be removed");
        } catch (RuntimeException | Error failure) { fixture.close(); throw failure; }
        try (var cleanup = fixture.empty()) { cushion.discard(); } finally { fixture.close(); }
    }

    /** The rejection notes {@code Notices.refuse} played (one sound per refusal, whichever way the line itself goes). */
    private static int refusals(TestClient client) {
        return (int) client.packets(ClientboundSoundPacket.class).stream().filter(packet -> packet.getSound().value() == SoundEvents.NOTE_BLOCK_BASS.value()).count();
    }
    static void placeBed(ServerLevel level, BlockPos foot, Direction facing) {
        var bed = Blocks.BED.pick(DyeColor.RED).defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, facing);
        level.setBlock(foot, bed.setValue(AbstractBedBlock.PART, BedPart.FOOT), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        level.setBlock(foot.relative(facing), bed.setValue(AbstractBedBlock.PART, BedPart.HEAD), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
    }
    private static void interact(ServerPlayer player, Entity target, boolean sneaking) {
        // Moved within the same step as the click, as for block clicks.
        if (!player.isPassenger()) player.setPos(target.getX(), target.getY(), target.getZ() + 1.5);
        player.connection.handleInteract(new ServerboundInteractPacket(target.getId(), InteractionHand.MAIN_HAND, Vec3.ZERO, sneaking));
    }
    private static void attack(ServerPlayer player, Entity target) {
        if (!player.isPassenger()) player.setPos(target.getX(), target.getY(), target.getZ() + 1.5);
        player.connection.handleAttack(new ServerboundAttackPacket(target.getId()));
    }
    private static void use(ServerPlayer player, BlockPos pos, Direction face, boolean sneaking) {
        player.setShiftKeyDown(sneaking);
        // Moved within the same step as the click: the client's next position report comes only at the end of the tick.
        player.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 1.5);
        player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(pos), face, pos, false), 0));
    }
    private static void click(ServerPlayer player, int slot, int button, net.minecraft.world.inventory.ContainerInput input) {
        var menu = player.containerMenu;
        player.connection.handleContainerClick(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(
                menu.containerId, menu.getStateId(), (short)slot, (byte)button, input,
                new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(), net.minecraft.network.HashedStack.EMPTY));
    }
    private static final class TestArrow extends Arrow {
        TestArrow(ServerLevel level, ServerPlayer owner) { super(level, owner, new ItemStack(Items.ARROW), new ItemStack(Items.BOW)); }
        void impact(HitResult hit) { hitTargetOrDeflectSelf(hit); }
    }
    private static final class Fixture implements AutoCloseable {
        final GameTestHelper test;
        final ServerLevel level;
        final Vec3 center;
        final List<ServerPlayer> players = new ArrayList<>();
        /**
         * A stone strip 17 by 5 for the players and the decoration. The explosions (power 5 at most) and the water stay
         * within the default clearance. Loaded only, as the old arena was: every native reaction the tests check is
         * driven by hand (fluid and button ticks) or refused before a tick would run it.
         */
        private static final TestArenas.Arena.Spec ARENA = TestArenas.Arena.Spec.box(-8, 8, -2, 2).loadedOnly();
        final TestArenas.Arena arena;
        Fixture(GameTestHelper test) {
            this.test = test; level = test.getLevel();
            // The players stand at the height of the test structure's sixth layer, as they always have.
            int y = (int) test.absoluteVec(new Vec3(0, 6, 0)).y;
            // The floor is laid in an explicit unprotected scope, as every other setup write here.
            try (var ignored = empty()) { arena = TestArenas.claim(test, ARENA.floor(y - 1, Blocks.STONE.defaultBlockState())); center = arena.center(); }
        }
        /**
         * For fixtures that spawn entities: a level finds an entity by id (as the interaction packet does) only once
         * its chunk's entities have loaded, a few ticks after the chunk itself. Nothing needs them to tick: every
         * vehicle tick a test checks is driven by hand.
         */
        void ready() {
            test.assertTrue(arena.chunks().stream().allMatch(chunk -> level.areEntitiesLoaded(chunk.pack())), "The arena's entities are loaded");
        }
        ServerPlayer player(int x) {
            var player = TestClient.mockPlayer(test); players.add(player);
            player.setGameMode(GameType.SURVIVAL); player.getAbilities().invulnerable = false; player.setHealth(20);
            player.setPosRaw(center.x+x, center.y, center.z);
            return player;
        }
        /** As {@link #player}, through a client of its own whose received packets a test reads. */
        TestClient client(int x) {
            var client = TestClient.named(level.getServer(), "Seat");
            var player = client.place(test); players.add(player);
            player.setGameMode(GameType.SURVIVAL); player.getAbilities().invulnerable = false; player.setHealth(20);
            player.setPosRaw(center.x+x, center.y, center.z);
            return client;
        }
        /** An entity of {@code type} standing at {@code at}; call within a setup scope. */
        <T extends Entity> T spawn(EntityType<T> type, Vec3 at) {
            var entity = Objects.requireNonNull(type.create(level, EntitySpawnReason.COMMAND), type::toString);
            entity.snapTo(at.x, at.y, at.z, 0, 0);
            if (!level.addFreshEntity(entity)) throw new IllegalStateException("Could not add " + entity);
            return entity;
        }
        dev.rushorrot.gametest.RuntimeFixtures.Scope empty() {
            return dev.rushorrot.gametest.RuntimeFixtures.protection(level.getServer(), candidate -> false);
        }
        dev.rushorrot.gametest.RuntimeFixtures.Scope install() {
            return dev.rushorrot.gametest.RuntimeFixtures.protection(level.getServer(), candidate -> candidate == level);
        }
        @Override public void close() { for (var player : players) level.getServer().getPlayerList().remove(player); }
    }
}
