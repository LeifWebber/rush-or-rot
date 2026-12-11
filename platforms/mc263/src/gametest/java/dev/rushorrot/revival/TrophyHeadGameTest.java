package dev.rushorrot.revival;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.MonsterRoleGameTest;
import dev.rushorrot.gametest.RuntimeFixtures;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.HashedStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** The items built from a victim's head, and the head a revival brings into the round (猎杀成功与阵亡播报 1.4, 3.5, 3.6). */
public final class TrophyHeadGameTest {
    private static final String EPITAPH = "{\"translate\":\"death.attack.mob\",\"with\":[{\"text\":\"Alice\",\"insertion\":\"Alice\","
            + "\"italic\":true,\"color\":\"red\",\"click_event\":{\"action\":\"suggest_command\",\"command\":\"/tell Alice \"},"
            + "\"hover_event\":{\"action\":\"show_text\",\"value\":\"secret\"}},\"Bob\"],\"extra\":[{\"text\":\"!\",\"insertion\":\"x\"}]}";
    private static final String SKIN = "{\"value\":\"c2tpbg==\",\"signature\":\"c2ln\"}";

    @GameTest
    public void theRoundItemIsAPlainHeadWithItsStory(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var trophy = trophy(4, "nether", EPITAPH, SKIN);
        var head = TrophyHead.item(trophy, registries);
        test.assertTrue(head.is(Items.PLAYER_HEAD) && head.getCount() == 1, "One vanilla player head");
        test.assertValueEqual(head.getHoverName().getString(), "Alice 的头颅", "Name");
        test.assertFalse(head.get(DataComponents.CUSTOM_NAME).getStyle().isItalic(), "The name is not italic");
        var lines = head.get(DataComponents.LORE).lines();
        test.assertValueEqual(lines.size(), 2, "Two lines");
        test.assertValueEqual(lines.get(0).getString(), "Alice was slain by Bob!", "The death message, translated by the reader");
        test.assertValueEqual(lines.get(1).getString(), "★★★★ · 下界 · 挑战第 1:23:45", "Stars, place and time");
        for (var line : lines) line.visit((style, text) -> {
            test.assertTrue(!style.isItalic() && style.getClickEvent() == null && style.getHoverEvent() == null && style.getInsertion() == null,
                    "Plain text only: " + text);
            return Optional.empty();
        }, Style.EMPTY);
        lines.get(0).visit((style, text) -> {
            test.assertValueEqual(style.getColor().toString(), "gray", "Gray like every description: " + text);
            return Optional.empty();
        }, Style.EMPTY);
        var profile = head.get(DataComponents.PROFILE).partialProfile();
        test.assertTrue(profile.id().equals(trophy.victim()) && profile.name().equals("Alice"), "The victim's profile");
        var textures = profile.properties().get("textures").iterator().next();
        test.assertTrue(textures.value().equals("c2tpbg==") && "c2ln".equals(textures.signature()), "The victim's skin");
        test.assertFalse(head.has(DataComponents.CUSTOM_DATA), "Nothing of Rush or Rot's");
        var vanilla = new ItemStack(Items.PLAYER_HEAD);
        for (var kept : List.of(DataComponents.ATTRIBUTE_MODIFIERS, DataComponents.EQUIPPABLE, DataComponents.MAX_STACK_SIZE))
            test.assertTrue(vanilla.has(kept) && Objects.equals(head.get(kept), vanilla.get(kept)), "Vanilla's own " + kept);
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        var read = ItemStack.CODEC.parse(ops, ItemStack.CODEC.encodeStart(ops, head).getOrThrow()).getOrThrow();
        test.assertTrue(ItemStack.isSameItemSameComponents(head, read), "It survives saving");

        test.assertValueEqual(lore(TrophyHead.item(trophy(0, "overworld", EPITAPH, ""), registries)).get(1), "主世界 · 挑战第 1:23:45",
                "No stars in a round without bounties");
        test.assertValueEqual(lore(TrophyHead.item(trophy(1, "end", EPITAPH, ""), registries)).get(1), "★ · 末地 · 挑战第 1:23:45", "The End");
        for (var broken : List.of("not json {", "{\"translate\":5}", "[]", "\"")) {
            var plain = TrophyHead.item(trophy(1, "end", broken, broken), registries);
            test.assertValueEqual(lore(plain).get(0), "Alice阵亡", "An unreadable message falls back: " + broken);
            test.assertTrue(plain.get(DataComponents.PROFILE).partialProfile().properties().get("textures").isEmpty(), "An unreadable skin is none");
        }
        test.assertValueEqual(TrophyHead.item(trophy(1, "end", EPITAPH, ""), registries).get(DataComponents.PROFILE).getClass(),
                head.get(DataComponents.PROFILE).getClass(), "A skinless head is resolved too, so nothing looks the name up");
        test.succeed();
    }

    @GameTest
    public void campAndFloorHeadsAreBoundAndNeitherWornNorStacked(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var trophy = trophy(2, "overworld", EPITAPH, SKIN);
        var data = new CompoundTag();
        data.putString("test", "x");
        var camp = TrophyHead.camp(trophy, registries, data);
        var floor = TrophyHead.floor(trophy, registries, data);
        test.assertValueEqual(lore(camp).subList(2, lore(camp).size()), List.of("复生时自动带走 · 丢出可送给其他怪物"), "The camp's line comes last");
        test.assertValueEqual(lore(floor).subList(2, lore(floor).size()), List.of("营地里的怪物捡起即可获得", "落地 5 分钟无人拾取即作废"), "The floor's lines");
        for (var stack : List.of(camp, floor)) {
            test.assertValueEqual(stack.getHoverName().getString(), "Alice 的头颅", "It names its victim");
            test.assertValueEqual(stack.get(DataComponents.CUSTOM_DATA).copyTag(), data, "Bound");
            test.assertTrue(stack.getMaxStackSize() == 1 && !stack.has(DataComponents.EQUIPPABLE) && !stack.has(DataComponents.DEATH_PROTECTION),
                    "Single, not wearable, no death guard");
        }
        test.succeed();
    }

    /** By right click, shift click, number key and cursor; and not put down either, under the camp's protection. */
    @GameTest
    public void aCampHeadIsNeitherWornNorPlaced(GameTestHelper test) {
        var player = MonsterRoleGameTest.actor(test);
        try {
            var level = player.level();
            var floor = player.blockPosition().below().relative(Direction.EAST);
            var camp = TrophyHead.camp(trophy(2, "overworld", EPITAPH, SKIN), level.registryAccess(), new CompoundTag());
            var plain = TrophyHead.item(trophy(2, "overworld", EPITAPH, SKIN), level.registryAccess());
            player.setGameMode(GameType.SURVIVAL);
            for (int way = 1; way < 4; way++) {
                wear(player, plain, way);
                test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).is(Items.PLAYER_HEAD), "A plain head is worn by the same clicks: way " + way);
            }
            try (var ignored = RuntimeFixtures.protection(level.getServer(), candidate -> candidate == level)) {
                for (var mode : List.of(GameType.SURVIVAL, GameType.ADVENTURE)) {
                    player.setGameMode(mode);
                    for (int way = 0; way < 4; way++) {
                        wear(player, camp, way);
                        test.assertTrue(player.getItemBySlot(EquipmentSlot.HEAD).isEmpty(), "Never worn: way " + way + " in " + mode);
                    }
                    player.getInventory().clearContent();
                    player.setItemInHand(InteractionHand.MAIN_HAND, camp.copy());
                    for (var block : List.of(Blocks.SMOOTH_STONE, Blocks.IRON_TRAPDOOR, Blocks.IRON_DOOR)) {
                        try (var unprotected = RuntimeFixtures.protection(level.getServer(), candidate -> false)) {
                            level.setBlock(floor, block.defaultBlockState(), 2);
                        }
                        player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                                new BlockHitResult(Vec3.atCenterOf(floor).add(0, .5, 0), Direction.UP, floor, false), 0));
                        test.assertTrue(level.getBlockState(floor).is(block) && level.getBlockState(floor.above()).isAir()
                                && player.getMainHandItem().is(Items.PLAYER_HEAD) && player.getMainHandItem().getCount() == 1,
                                "Never placed on " + block + " in " + mode);
                    }
                }
            }
            player.getInventory().clearContent();
        } finally { MonsterRoleGameTest.remove(player); }
        test.succeed();
    }

    private static void wear(ServerPlayer player, ItemStack head, int way) {
        player.getInventory().clearContent();
        player.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
        player.getInventory().setSelectedSlot(0);
        player.getInventory().setItem(0, head.copy());
        switch (way) {
            case 0 -> player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, 0, 0));
            case 1 -> click(player, 36, 0, ContainerInput.QUICK_MOVE);
            case 2 -> click(player, 5, 0, ContainerInput.SWAP);
            default -> {
                click(player, 36, 0, ContainerInput.PICKUP);
                click(player, 5, 0, ContainerInput.PICKUP);
                player.inventoryMenu.setCarried(ItemStack.EMPTY);
            }
        }
    }

    private static void click(ServerPlayer player, int slot, int button, ContainerInput input) {
        var menu = player.inventoryMenu;
        player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), (short) slot, (byte) button,
                input, new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
    }

    @GameTest
    public void aRevivalGivesPlainHeadsLastAndOnlyThoseOfItsLife(GameTestHelper test) {
        var player = MonsterRoleGameTest.actor(test);
        try {
            player.getInventory().clearContent();
            for (int slot = 0; slot < 35; slot++) player.getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            var first = trophy(2, "overworld", EPITAPH, SKIN);
            var second = trophy(3, "nether", EPITAPH, "");
            var life = human(player, 2, new Trophies(List.of(), 2, List.of(first, second)));
            var leftovers = new ArrayList<ItemStack>();
            TrophyHead.give(player, life, leftovers);
            test.assertTrue(ItemStack.isSameItemSameComponents(player.getInventory().getItem(35), TrophyHead.item(first, player.registryAccess())),
                    "The last free slot takes the first head");
            test.assertTrue(leftovers.size() == 1 && leftovers.getFirst().getCount() == 1
                    && ItemStack.isSameItemSameComponents(leftovers.getFirst(), TrophyHead.item(second, player.registryAccess())),
                    "The other one waits for the landing: " + leftovers);
            player.getInventory().setItem(35, ItemStack.EMPTY);
            leftovers.clear();
            TrophyHead.give(player, human(player, 3, life.trophies()), leftovers);
            test.assertTrue(player.getInventory().getItem(35).isEmpty() && leftovers.isEmpty(), "A later life brings no earlier life's heads");
        } finally { MonsterRoleGameTest.remove(player); }
        test.succeed();
    }

    @GameTest(maxTicks = 400)
    public void aPlacedHeadDropsWithNameDescriptionAndSkin(GameTestHelper test) {
        var player = MonsterRoleGameTest.actor(test);
        TestTeardown.atEnd(test, () -> MonsterRoleGameTest.remove(player));
        // The drops are only seen once the arena's chunk keeps its entities.
        test.startSequence().thenWaitUntil(() -> test.assertTrue(player.level().isPositionEntityTicking(player.blockPosition()), "The arena is loaded"))
                .thenExecute(() -> {
            var level = player.level();
            player.setGameMode(GameType.SURVIVAL);
            var floor = player.blockPosition().below().relative(Direction.EAST, 2);
            var wall = player.blockPosition().relative(Direction.SOUTH, 3);
            var renamed = new ItemStack(Items.PLAYER_HEAD);
            renamed.set(DataComponents.CUSTOM_NAME, Component.literal("x"));
            for (var head : List.of(TrophyHead.item(trophy(4, "nether", EPITAPH, SKIN), level.registryAccess()),
                    new ItemStack(Items.PLAYER_HEAD), renamed)) {
                for (boolean onWall : new boolean[] {false, true}) {
                    var support = onWall ? wall : floor;
                    var face = onWall ? Direction.NORTH : Direction.UP;
                    var at = support.relative(face);
                    level.setBlockAndUpdate(support, Blocks.SMOOTH_STONE.defaultBlockState());
                    player.getInventory().clearContent();
                    player.setItemInHand(InteractionHand.MAIN_HAND, head.copy());
                    player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND,
                            new BlockHitResult(Vec3.atCenterOf(support).add(face.getUnitVec3().scale(.5)), face, support, false));
                    var placed = level.getBlockState(at);
                    test.assertTrue(placed.is(onWall ? Blocks.PLAYER_WALL_HEAD : Blocks.PLAYER_HEAD), "Placed " + (onWall ? "on the wall" : "standing") + ": " + placed);
                    var area = new AABB(at).inflate(2);
                    level.getEntitiesOfClass(ItemEntity.class, area).forEach(ItemEntity::discard);
                    test.assertTrue(player.gameMode.destroyBlock(at), "Broken");
                    var drops = level.getEntitiesOfClass(ItemEntity.class, area);
                    test.assertTrue(drops.size() == 1 && drops.getFirst().getItem().getCount() == 1
                                    && ItemStack.isSameItemSameComponents(drops.getFirst().getItem(), head),
                            "Exactly what was placed: " + drops.stream().map(item -> item.getItem().getComponentsPatch()).toList()
                                    + " for " + head.getComponentsPatch());
                    drops.forEach(ItemEntity::discard);
                }
            }
        }).thenSucceed();
    }

    /**
     * The real profile service and round worlds. One body revives from the camp; the other disconnects first, with a
     * full backpack kept by its previous life, and is built on reconnection. The first one then reconnects once more.
     */
    @GameTest(maxTicks = 24000)
    public void theRevivedBodyHoldsItsHeadsOnceOnlineOrReconnected(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var bundle = RoundWorldBundle.open(server, RoundEngine.create(UUID.randomUUID(), 1, 12345, RulesConfig.defaults(), () -> 0).committed());
        var round = new Object() { RoundSnapshot now, camp, revived; };
        var position = Vec3.atBottomCenterOf(test.absolutePos(new BlockPos(2, 3, 2)));
        test.getLevel().setBlockAndUpdate(BlockPos.containing(position).below(), Blocks.STONE.defaultBlockState());
        var profiles = new PlayerProfiles(server, server.getWorldPath(LevelResource.ROOT).resolve("rush_or_rot/profile-tests/" + UUID.randomUUID()),
                test::getLevel, () -> position);
        var online = new TestClient(server, new GameProfile(UUID.randomUUID(), "HRHeadOnline")).viewDistance(2);
        var away = new TestClient(server, new GameProfile(UUID.randomUUID(), "HRHeadAway")).viewDistance(2);
        var clients = List.of(online, away);
        var first = trophy(2, "overworld", EPITAPH, SKIN);
        var second = trophy(3, "nether", EPITAPH, "");
        var closed = new CompletableFuture<?>[1];
        TestTeardown.atEnd(test, () -> {
            clients.forEach(TestClient::close);
            try { profiles.close(); } catch (Exception error) { throw new IllegalStateException(error); }
            if (closed[0] == null) bundle.saveAndClose();
        });
        Runnable ready = () -> {
            pace();
            for (var c : clients) test.assertTrue(profiles.isReady(c.id(), round.now), "Profile verified: " + c.name() + " " + profiles.failure(c.id()));
        };
        test.startSequence().thenWaitUntil(() -> {
            bundle.tick();
            if (bundle.failure().isPresent()) throw new IllegalStateException(bundle.failure().orElseThrow());
            pace();
            test.assertTrue(bundle.ready(), "The round worlds are prepared");
        }).thenExecute(() -> {
            for (var c : clients) c.place(test.getLevel());
            var id = UUID.randomUUID();
            round.now = round(clients, id, ParticipantRole.HUMAN_ACTIVE, 1, Trophies.NONE);
            round.camp = round(clients, id, ParticipantRole.MONSTER_LOBBY, 1, new Trophies(List.of(first, second), 0, List.of()));
            round.revived = round(clients, id, ParticipantRole.HUMAN_ACTIVE, 2, new Trophies(List.of(), 2, List.of(first, second)));
            for (var c : clients) profiles.onLogin(c.player());
            profiles.tick(round.now);
        }).thenWaitUntil(ready).thenExecute(() -> {
            for (var c : clients) test.assertTrue(profiles.admit(c.player(), round.now, bundle.level(Level.OVERWORLD),
                    Vec3.atBottomCenterOf(bundle.spawn()), RoundWorldBundle::owns), "The first life enters: " + profiles.failure(c.id()));
            for (int slot = 0; slot < 36; slot++) away.player().getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            test.assertTrue(profiles.keepBelongings(away.player(), round.now.roundId(), 1), "The full backpack is kept for the next life");
            round.now = round.camp;
            for (var c : clients) test.assertTrue(profiles.enterMonsterLobby(c.player(), round.camp), "A camp monster: " + profiles.failure(c.id()));
        }).thenWaitUntil(ready).thenExecute(() -> {
            for (var c : clients) c.player().getInventory().setItem(0, TrophyHead.camp(first, server.registryAccess(), new CompoundTag()));
            round.now = round.revived;
            test.assertTrue(profiles.revive(online.player(), round.revived, bundle.level(Level.OVERWORLD), Vec3.atBottomCenterOf(bundle.spawn())),
                    "The online body revives: " + profiles.failure(online.id()));
            heads(test, online, List.of(first, second));
            // The commit found the other one gone: its profile still holds the camp body.
            profiles.onDisconnect(away.player());
            profiles.onLogin(away.player());
            profiles.tick(round.revived);
        }).thenWaitUntil(ready).thenExecute(() -> {
            test.assertTrue(profiles.revivalBodyPending(away.player(), round.revived), "The revival waits for its body");
            test.assertTrue(profiles.revive(away.player(), round.revived, bundle.level(Level.OVERWORLD), Vec3.atBottomCenterOf(bundle.spawn())),
                    "The reconnected body revives: " + profiles.failure(away.id()));
            heads(test, away, List.of());
            test.assertValueEqual(away.player().getInventory().getItem(35).getCount(), 64, "The kept belongings come first");
        }).thenWaitUntil(ready).thenExecute(() -> {
            var dropped = away.player().level().getEntitiesOfClass(ItemEntity.class, away.player().getBoundingBox().inflate(4),
                    item -> item.getItem().is(Items.PLAYER_HEAD));
            test.assertTrue(dropped.size() == 2 && dropped.stream().allMatch(item -> !item.getItem().has(DataComponents.CUSTOM_DATA)),
                    "Both heads lie where the body landed, once its snapshot is written: " + dropped);
            // A restart whose vanilla file predates the admission resumes from the sealed suspension: no second spill.
            ((dev.rushorrot.player.ProfileTagged) away.player()).ror$isolated(true);
            for (var c : clients) {
                profiles.onDisconnect(c.player());
                profiles.onLogin(c.player());
            }
            profiles.tick(round.revived);
        }).thenWaitUntil(ready).thenExecute(() -> {
            test.assertTrue(profiles.admit(away.player(), round.revived, bundle.level(Level.OVERWORLD),
                    Vec3.atBottomCenterOf(bundle.spawn()), RoundWorldBundle::owns), "The spilled life resumes: " + profiles.failure(away.id()));
            var dropped = away.player().level().getEntitiesOfClass(ItemEntity.class, away.player().getBoundingBox().inflate(4),
                    item -> item.getItem().is(Items.PLAYER_HEAD));
            test.assertValueEqual(dropped.size(), 2, "The spilled heads are not set down again: " + dropped);
            test.assertFalse(profiles.revivalBodyPending(online.player(), round.revived), "The body was built already");
            test.assertTrue(profiles.admit(online.player(), round.revived, bundle.level(Level.OVERWORLD),
                    Vec3.atBottomCenterOf(bundle.spawn()), RoundWorldBundle::owns), "The revived life resumes: " + profiles.failure(online.id()));
            heads(test, online, List.of(first, second));
            clients.forEach(TestClient::close);
            closed[0] = bundle.saveAndClose().toCompletableFuture();
        }).thenWaitUntil(() -> {
            bundle.tick();
            if (closed[0].isCompletedExceptionally()) closed[0].join();
            pace();
            test.assertTrue(closed[0].isDone(), "The disposable round closes");
        }).thenSucceed();
    }

    /** The plain heads of {@code expected}, each exactly once, and no other head. */
    private static void heads(GameTestHelper test, TestClient client, List<Trophy> expected) {
        var inventory = client.player().getInventory();
        var found = new ArrayList<ItemStack>();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) if (inventory.getItem(slot).is(Items.PLAYER_HEAD)) found.add(inventory.getItem(slot));
        test.assertTrue(found.size() == expected.size() && expected.stream().allMatch(trophy -> found.stream().anyMatch(stack ->
                        stack.getCount() == 1 && ItemStack.isSameItemSameComponents(stack, TrophyHead.item(trophy, client.player().registryAccess())))),
                "Exactly the revived heads, plain: " + client.name() + " " + found);
    }

    /** Gives native asynchronous chunk and region IO time between accelerated GameTest ticks. */
    private static void pace() {
        try { Thread.sleep(4); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }

    private static RoundSnapshot round(List<TestClient> clients, UUID id, ParticipantRole role, int life, Trophies trophies) {
        var players = new LinkedHashMap<UUID, Participant>();
        for (var c : clients) players.put(c.id(), participant(c.id(), c.name(), role, life, trophies));
        return new RoundSnapshot(id, 1, 12345, 1, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 0, 0, players, false, false, null);
    }

    private static Participant human(ServerPlayer player, int life, Trophies trophies) {
        return participant(player.getUUID(), player.getScoreboardName(), ParticipantRole.HUMAN_ACTIVE, life, trophies);
    }

    private static Participant participant(UUID id, String name, ParticipantRole role, int life, Trophies trophies) {
        return new Participant(id, name, role, true, false, 0, 0, life, 0, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(),
                MonsterWallet.EMPTY, 0, false, HumanThreat.NONE, Map.of(), WitchRecord.NONE, Sortie.NONE, false, trophies);
    }

    private static Trophy trophy(int stars, String dimension, String epitaph, String skin) {
        return new Trophy(UUID.randomUUID(), UUID.randomUUID(), "Alice", stars, dimension, (3600L + 23 * 60 + 45) * 1_000_000_000L, epitaph, skin);
    }

    private static List<String> lore(ItemStack stack) {
        return stack.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines().stream().map(Component::getString).toList();
    }
}
