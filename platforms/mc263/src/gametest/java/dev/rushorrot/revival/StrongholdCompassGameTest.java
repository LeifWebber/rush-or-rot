package dev.rushorrot.revival;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.player.ClientLevelLoad;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.player.Spills;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 要塞指针 (docs/plan/要塞指针.md): the waypoint compasses an altar revival writes into the revived body, where they go in
 * the hotbar, what they displace, and the spill warning's count. Runs the real profile service and round worlds like
 * {@link RevivalSpilloverGameTest}, without an altar.
 */
public final class StrongholdCompassGameTest {
    private static final StructurePlace FOUND = new StructurePlace(1_204, 27, -660);
    private static final StructurePlace FORTRESS = new StructurePlace(-120, 70, 340);
    /** The stronghold reached, and the 要塞指针 bought for the revived life. */
    private static final Deeds STRONGHOLD_ONLY = Deeds.NONE.with(Deeds.Note.reached(Deed.STRONGHOLD, FOUND));

    /** The round worlds and the one player whose first life is kept and whose second is revived. */
    private record Fixture(GameTestHelper test, RoundWorldBundle bundle, TestClient client, UUID roundId) {
        ServerPlayer player() { return client.player(); }
        Inventory inventory() { return client.player().getInventory(); }
        GlobalPos stronghold() {
            return GlobalPos.of(bundle.level(Level.OVERWORLD).dimension(), new BlockPos(FOUND.x(), FOUND.y(), FOUND.z()));
        }
        GlobalPos fortress() {
            return GlobalPos.of(bundle.level(Level.NETHER).dimension(), new BlockPos(FORTRESS.x(), FORTRESS.y(), FORTRESS.z()));
        }
        List<ItemEntity> spilled() {
            return bundle.level(Level.OVERWORLD).getEntitiesOfClass(ItemEntity.class, new AABB(bundle.spawn()).inflate(4));
        }
    }

    @GameTest(maxTicks = 24000)
    public void aBoughtCompassTakesTheLeftmostFreeHotbarSlot(GameTestHelper test) {
        revive(test, "HRHoldFree", STRONGHOLD_ONLY, true, (f, player) -> player.getInventory().setItem(0, new ItemStack(Items.IRON_SWORD)), (f, player) -> {
            var inventory = f.inventory();
            test.assertTrue(inventory.getItem(0).is(Items.IRON_SWORD), "The kept sword is back in its slot");
            test.assertTrue(WaypointCompass.is(WaypointCompass.Kind.STRONGHOLD, inventory.getItem(1)), "The compass takes the leftmost free slot: " + inventory.getItem(1));
            test.assertValueEqual(WaypointCompass.target(WaypointCompass.Kind.STRONGHOLD, inventory.getItem(1)), Optional.of(f.stronghold()),
                    "It points at the recorded stronghold, in the round's overworld");
            test.assertValueEqual(WaypointCompass.targets(inventory.getItem(1)),
                    Optional.of(new WaypointCompass.Targets(Optional.of(f.stronghold()), Optional.empty())), "No fortress reached");
            test.assertValueEqual(count(inventory, WaypointCompass.Kind.STRONGHOLD), 1, "Exactly one");
            test.assertValueEqual(count(inventory, WaypointCompass.Kind.FALLEN), 0, "No death was recorded, so no 遗落之地");
        }, null);
    }

    /** The compass is a purchase now (docs/plan/复生补给解锁与商人对话.md 2): reaching a stronghold alone gives none. */
    @GameTest(maxTicks = 24000)
    public void aReachedStrongholdGivesNoCompassUnlessOneWasBought(GameTestHelper test) {
        revive(test, "HRHoldUnbought", STRONGHOLD_ONLY, false, (f, player) -> { }, (f, player) ->
                test.assertValueEqual(count(f.inventory(), WaypointCompass.Kind.STRONGHOLD), 0, "Nothing bought, nothing given"), null);
    }

    /**
     * One compass, two targets: it lands pointing at the stronghold, and a kept one whose needle pointed elsewhere is
     * turned to the stronghold as its holder comes from the camp into the round's overworld (the level change).
     */
    @GameTest(maxTicks = 24000)
    public void aCompassHoldsBothTargetsAndFollowsItsHoldersLevel(GameTestHelper test) {
        var both = STRONGHOLD_ONLY.with(Deeds.Note.reached(Deed.NETHER_FORTRESS, FORTRESS));
        revive(test, "HRHoldBothTargets", both, true, (f, player) -> {
            // Kept from the previous life, its needle last on the fortress, as it would be in the nether.
            var kept = WaypointCompass.strongholdCompass(player.getName().getString(),
                    new WaypointCompass.Targets(Optional.of(f.stronghold()), Optional.of(f.fortress())), f.fortress().dimension());
            test.assertValueEqual(WaypointCompass.target(WaypointCompass.Kind.STRONGHOLD, kept), Optional.of(f.fortress()), "Set up in the nether");
            player.getInventory().setItem(20, kept);
        }, (f, player) -> {
            var inventory = f.inventory();
            var targets = new WaypointCompass.Targets(Optional.of(f.stronghold()), Optional.of(f.fortress()));
            test.assertValueEqual(WaypointCompass.targets(inventory.getItem(0)), Optional.of(targets), "The bought one holds both");
            test.assertValueEqual(WaypointCompass.target(WaypointCompass.Kind.STRONGHOLD, inventory.getItem(0)), Optional.of(f.stronghold()),
                    "Landing in the overworld, it points at the stronghold");
            test.assertValueEqual(count(inventory, WaypointCompass.Kind.STRONGHOLD), 2, "The kept one is no reason to withhold a bought one");
            test.assertValueEqual(WaypointCompass.target(WaypointCompass.Kind.STRONGHOLD, inventory.getItem(20)), Optional.of(f.stronghold()),
                    "The kept one turned to the overworld's target as its holder arrived there");
            var dropped = inventory.getItem(0).copy();
            // Into the nether: the fortress; anywhere without a target (here, the test level): nowhere.
            WaypointCompass.retarget(dropped, f.fortress().dimension());
            test.assertValueEqual(WaypointCompass.target(WaypointCompass.Kind.STRONGHOLD, dropped), Optional.of(f.fortress()), "In the nether, the fortress");
            WaypointCompass.retarget(dropped, test.getLevel().dimension());
            test.assertValueEqual(WaypointCompass.target(WaypointCompass.Kind.STRONGHOLD, dropped), Optional.<GlobalPos>empty(),
                    "No target in this dimension: it points nowhere");
            test.assertValueEqual(WaypointCompass.targets(dropped), Optional.of(targets), "Both targets are kept");
            // One taken out of an ender chest after arriving: no level change tells of it, the round's own check does.
            // Nobody stands in a structure here, so the check never asks its session.
            inventory.setItem(21, WaypointCompass.strongholdCompass(player.getName().getString(), targets, f.fortress().dimension()));
            StrongholdCompass.check(player.level().getServer(), round(f.client(), f.roundId(), ParticipantRole.HUMAN_ACTIVE, 2, both, true), null);
            test.assertValueEqual(WaypointCompass.target(WaypointCompass.Kind.STRONGHOLD, inventory.getItem(21)), Optional.of(f.stronghold()),
                    "A compass that came into the hands later follows its holder's level too");
        }, null);
    }

    @GameTest(maxTicks = 24000)
    public void theFallenCompassStandsLeftOfTheStrongholdCompass(GameTestHelper test) {
        revive(test, "HRHoldBoth", STRONGHOLD_ONLY, true, (f, player) -> {
            // The previous life fell well away from the landing.
            var spawn = Vec3.atBottomCenterOf(f.bundle().spawn());
            player.setPos(spawn.add(40, 0, 0));
            FallenCompass.died(player, f.roundId(), 1);
            player.setPos(spawn);
        }, (f, player) -> {
            var inventory = f.inventory();
            test.assertTrue(WaypointCompass.is(WaypointCompass.Kind.FALLEN, inventory.getItem(0)), "遗落之地 first: " + inventory.getItem(0));
            test.assertTrue(WaypointCompass.is(WaypointCompass.Kind.STRONGHOLD, inventory.getItem(1)), "The 要塞指针 after it: " + inventory.getItem(1));
            var fell = WaypointCompass.target(WaypointCompass.Kind.FALLEN, inventory.getItem(0)).orElseThrow();
            test.assertValueEqual(fell.pos(), f.bundle().spawn().offset(40, 0, 0), "The 遗落之地 points where the previous life fell");
        }, null);
    }

    /** Neither compass pushes the other out of a full hotbar: each takes the rightmost slot that holds no compass. */
    @GameTest(maxTicks = 24000)
    public void aFullHotbarKeepsBothCompasses(GameTestHelper test) {
        revive(test, "HRHoldBothFull", STRONGHOLD_ONLY, true, (f, player) -> {
            var spawn = Vec3.atBottomCenterOf(f.bundle().spawn());
            player.setPos(spawn.add(40, 0, 0));
            FallenCompass.died(player, f.roundId(), 1);
            player.setPos(spawn);
            for (int slot = 0; slot < 9; slot++) player.getInventory().setItem(slot, new ItemStack(Items.STONE_SWORD));
        }, (f, player) -> {
            var inventory = f.inventory();
            test.assertTrue(WaypointCompass.is(WaypointCompass.Kind.FALLEN, inventory.getItem(8)), "遗落之地 takes the last slot: " + inventory.getItem(8));
            test.assertTrue(WaypointCompass.is(WaypointCompass.Kind.STRONGHOLD, inventory.getItem(7)), "The 要塞指针 the one before it: " + inventory.getItem(7));
            for (int slot = 0; slot < 7; slot++) test.assertTrue(inventory.getItem(slot).is(Items.STONE_SWORD), "The rest of the hotbar stays: " + slot);
        }, null);
    }

    @GameTest(maxTicks = 24000)
    public void aFullHotbarMovesItsLastItemIntoTheBackpack(GameTestHelper test) {
        revive(test, "HRHoldShift", STRONGHOLD_ONLY, true, (f, player) -> {
            var inventory = player.getInventory();
            for (int slot = 0; slot < 8; slot++) inventory.setItem(slot, new ItemStack(Items.STONE_SWORD));
            inventory.setItem(8, new ItemStack(Items.DIAMOND_PICKAXE));
            for (int slot = 9; slot < 35; slot++) inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
        }, (f, player) -> {
            var inventory = f.inventory();
            test.assertTrue(WaypointCompass.is(WaypointCompass.Kind.STRONGHOLD, inventory.getItem(8)), "The compass takes the last hotbar slot");
            test.assertTrue(inventory.getItem(35).is(Items.DIAMOND_PICKAXE), "The pickaxe it displaced moved into the backpack's free slot");
            for (int slot = 0; slot < 8; slot++) test.assertTrue(inventory.getItem(slot).is(Items.STONE_SWORD), "The rest of the hotbar stays: " + slot);
        }, f -> test.assertTrue(f.spilled().isEmpty(), "Nothing spills: " + f.spilled()));
    }

    @GameTest(maxTicks = 24000)
    public void aFullBackpackSpillsTheDisplacedItemButNeverTheCompass(GameTestHelper test) {
        revive(test, "HRHoldSpill", STRONGHOLD_ONLY, true, (f, player) -> {
            var inventory = player.getInventory();
            for (int slot = 0; slot < 8; slot++) inventory.setItem(slot, new ItemStack(Items.STONE_SWORD));
            inventory.setItem(8, new ItemStack(Items.DIAMOND_PICKAXE));
            for (int slot = 9; slot < 36; slot++) inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
        }, (f, player) -> {
            var inventory = f.inventory();
            test.assertTrue(WaypointCompass.is(WaypointCompass.Kind.STRONGHOLD, inventory.getItem(8)), "The compass takes the last hotbar slot");
            test.assertFalse(java.util.stream.IntStream.range(0, inventory.getContainerSize()).anyMatch(i -> inventory.getItem(i).is(Items.DIAMOND_PICKAXE)),
                    "The displaced pickaxe found no room and waits to be set down at the landing");
        }, f -> {
            var items = f.spilled().stream().map(ItemEntity::getItem).toList();
            test.assertTrue(items.size() == 1 && items.getFirst().is(Items.DIAMOND_PICKAXE), "Only the pickaxe lies at the landing: " + items);
            test.assertTrue(WaypointCompass.is(WaypointCompass.Kind.STRONGHOLD, f.inventory().getItem(8)), "The compass is still in hand");
        });
    }

    /** Spills: what found no room lies at the feet, counted once per stack, and the warning forgets the count. */
    @GameTest(maxTicks = 2400)
    public void spillsCountTheStacksAtTheFeetUntilTheWarning(GameTestHelper test) {
        var client = TestClient.named(test.getLevel().getServer(), "HRSpillCount");
        var player = client.place(test);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(ClientLevelLoad.loaded(player), "Past the loading screen")).thenExecute(() -> {
            // A creative body swallows what does not fit (Inventory.add empties the stack), so nothing would spill.
            player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            var inventory = player.getInventory();
            for (int slot = 0; slot < 36; slot++) inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            Spills.give(player, new ItemStack(Items.BREAD, 4));
            test.assertValueEqual(Spills.pending(player), 1, "One stack found no room");
            Spills.drop(player, List.of(new ItemStack(Items.COAL, 8), ItemStack.EMPTY, new ItemStack(Items.TORCH, 3)));
            test.assertValueEqual(Spills.pending(player), 3, "Empty stacks are not counted");
            // That the stacks really lie at the feet is asserted where a body lands in a round world
            // (aFullBackpackSpillsTheDisplacedItemButNeverTheCompass); a fixture-only player's spot holds no entities to query.
            Spills.tick(test.getLevel().getServer());
            test.assertValueEqual(Spills.pending(player), 0, "Warned once, the count is forgotten");
        }).thenSucceed();
    }

    /** Discovery: the point recorded is the portal room's centre, else the whole stronghold's, and only in a round overworld. */
    @GameTest
    public void aStrongholdIsRecordedAtItsPortalRoomElseItsCentre(GameTestHelper test) {
        var structure = test.getLevel().registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.STRONGHOLD).value();
        var random = RandomSource.create(1);
        StructurePiece library = new StrongholdPieces.Library(1, random, new BoundingBox(0, 10, 0, 13, 20, 14), Direction.NORTH);
        StructurePiece portal = new StrongholdPieces.PortalRoom(2, new BoundingBox(100, 20, 100, 110, 27, 115), Direction.NORTH);
        var withRoom = new StructureStart(structure, new ChunkPos(0, 0), 0, new PiecesContainer(List.of(library, portal)));
        test.assertValueEqual(StrongholdCompass.centre(withRoom), new StructurePlace(105, 24, 108), "The portal room's centre");
        var without = new StructureStart(structure, new ChunkPos(0, 0), 0, new PiecesContainer(List.of(library)));
        test.assertValueEqual(StrongholdCompass.centre(without), new StructurePlace(7, 15, 7), "Without one, the whole stronghold's centre");
        test.assertValueEqual(StrongholdCompass.within(test.getLevel(), test.absolutePos(BlockPos.ZERO)), Optional.<StructurePlace>empty(),
                "Outside a round's overworld nothing is recorded");
        test.succeed();
    }

    /** A nether fortress is recorded at its blaze spawner platform's centre, else its own, and only in a round nether. */
    @GameTest
    public void aNetherFortressIsRecordedAtItsBlazePlatformElseItsCentre(GameTestHelper test) {
        var structure = test.getLevel().registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.FORTRESS).value();
        StructurePiece bridge = new NetherFortressPieces.BridgeStraight(1, RandomSource.create(1), new BoundingBox(0, 60, 0, 4, 70, 18), Direction.NORTH);
        StructurePiece throne = new NetherFortressPieces.MonsterThrone(2, new BoundingBox(40, 64, 40, 46, 72, 48), Direction.NORTH);
        var withThrone = new StructureStart(structure, new ChunkPos(0, 0), 0, new PiecesContainer(List.of(bridge, throne)));
        test.assertValueEqual(StrongholdCompass.fortressCentre(withThrone), new StructurePlace(43, 68, 44), "The blaze platform's centre");
        var without = new StructureStart(structure, new ChunkPos(0, 0), 0, new PiecesContainer(List.of(bridge)));
        test.assertValueEqual(StrongholdCompass.fortressCentre(without), new StructurePlace(2, 65, 9), "Without one, the whole fortress's centre");
        test.assertValueEqual(StrongholdCompass.fortressWithin(test.getLevel(), test.absolutePos(BlockPos.ZERO)), Optional.<StructurePlace>empty(),
                "Outside a round's nether nothing is recorded");
        test.succeed();
    }

    private static int count(Inventory inventory, WaypointCompass.Kind kind) {
        return (int) java.util.stream.IntStream.range(0, inventory.getContainerSize()).filter(i -> WaypointCompass.is(kind, inventory.getItem(i))).count();
    }

    /**
     * A first life admitted to fresh round worlds is {@code prepare}d and keeps its belongings (as a monster player's kill
     * does), becomes a camp monster, then revives as a second life that found {@code found}; {@code revived} checks the
     * body right after the revival, {@code landed} (optional) once its write landed and the spillover was set down.
     */
    private static void revive(GameTestHelper test, String name, Deeds found, boolean bought, BiConsumer<Fixture, ServerPlayer> prepare,
                               BiConsumer<Fixture, ServerPlayer> revived, java.util.function.Consumer<Fixture> landed) {
        var server = test.getLevel().getServer();
        var bundle = RoundWorldBundle.open(server, RoundEngine.create(UUID.randomUUID(), 1, 12345, RulesConfig.defaults(), () -> 0).committed());
        var round = new Object() { RoundSnapshot now, camp, revived; };
        var position = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 3, 2)));
        test.getLevel().setBlockAndUpdate(BlockPos.containing(position).below(), Blocks.STONE.defaultBlockState());
        var profiles = new PlayerProfiles(server, server.getWorldPath(LevelResource.ROOT).resolve("rush_or_rot/profile-tests/" + UUID.randomUUID()),
                test::getLevel, () -> position);
        var client = new TestClient(server, new GameProfile(UUID.randomUUID(), name)).viewDistance(2);
        var id = UUID.randomUUID();
        var fixture = new Fixture(test, bundle, client, id);
        var closed = new CompletableFuture<?>[1];
        TestTeardown.atEnd(test, () -> {
            client.close();
            try { profiles.close(); } catch (Exception error) { throw new IllegalStateException(error); }
            if (closed[0] == null) bundle.saveAndClose();
        });
        Runnable ready = () -> {
            pace();
            test.assertTrue(profiles.isReady(client.id(), round.now), "Profile verified: " + profiles.failure(client.id()));
        };
        var sequence = test.startSequence().thenWaitUntil(() -> {
            bundle.tick();
            if (bundle.failure().isPresent()) throw new IllegalStateException(bundle.failure().orElseThrow());
            pace();
            test.assertTrue(bundle.ready(), "The round worlds are prepared");
        }).thenExecute(() -> {
            client.place(test.getLevel());
            round.now = round(client, id, ParticipantRole.HUMAN_ACTIVE, 1, Deeds.NONE, false);
            round.camp = round(client, id, ParticipantRole.MONSTER_LOBBY, 1, found, false);
            round.revived = round(client, id, ParticipantRole.HUMAN_ACTIVE, 2, found, bought);
            profiles.onLogin(client.player());
            profiles.tick(round.now);
        }).thenWaitUntil(ready).thenExecute(() -> {
            test.assertTrue(profiles.admit(client.player(), round.now, bundle.level(Level.OVERWORLD),
                    Vec3.atBottomCenterOf(bundle.spawn()), RoundWorldBundle::owns), "The first life enters: " + profiles.failure(client.id()));
            prepare.accept(fixture, client.player());
            test.assertTrue(profiles.keepBelongings(client.player(), id, 1), "The backpack is kept for the next life");
            round.now = round.camp;
            test.assertTrue(profiles.enterMonsterLobby(client.player(), round.camp), "A camp monster: " + profiles.failure(client.id()));
        }).thenWaitUntil(ready).thenExecute(() -> {
            round.now = round.revived;
            test.assertTrue(profiles.revive(client.player(), round.revived, bundle.level(Level.OVERWORLD), Vec3.atBottomCenterOf(bundle.spawn())),
                    "The body revives: " + profiles.failure(client.id()));
            revived.accept(fixture, client.player());
        });
        if (landed != null) {
            // Ready again once the revival's write landed; the same callback sets the spillover down at the landing.
            sequence = sequence.thenWaitUntil(ready).thenExecute(() -> landed.accept(fixture));
        }
        sequence.thenExecute(() -> {
            fixture.spilled().forEach(net.minecraft.world.entity.Entity::discard);
            client.close();
            closed[0] = bundle.saveAndClose().toCompletableFuture();
        }).thenWaitUntil(() -> {
            bundle.tick();
            if (closed[0].isCompletedExceptionally()) closed[0].join();
            pace();
            test.assertTrue(closed[0].isDone(), "The disposable round closes");
        }).thenSucceed();
    }

    /** Gives native asynchronous chunk and region IO time between accelerated GameTest ticks. */
    private static void pace() {
        try { Thread.sleep(4); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }

    /** {@code bought}: the life's revival supplies hold the 要塞指针 (an altar revival of a camp monster that bought one). */
    private static RoundSnapshot round(TestClient client, UUID id, ParticipantRole role, int life, Deeds found, boolean bought) {
        var players = new LinkedHashMap<UUID, Participant>();
        players.put(client.id(), Participant.of(client.id(), client.name(), d -> {
            d.role = role; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = life; d.deeds = found;
            if (bought) d.merchant = MerchantRecord.NONE.supplied(life, Map.of(ShopOffer.STRONGHOLD_COMPASS, 1));
        }));
        return new RoundSnapshot(id, 1, 12345, 1, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 0, 0, players, false, false, null);
    }
}
