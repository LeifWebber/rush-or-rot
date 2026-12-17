package dev.rushorrot.gametest;

import dev.rushorrot.RushOrRotProperties;
import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.round.*;
import dev.rushorrot.lobby.CampKit;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.world.LobbyWorld;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.RoundWorldBundle;
import dev.rushorrot.protection.ProtectionRuntime;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Dedicated opt-in server run: production listeners and storage, with an embedded native peer. */
public final class IdentityRuntimeGameTest {
    @GameTest(maxTicks = 40000)
    public void nativeRuntimeAllowsSpawnSurvivalAndExtremeDeathBeforeMonsterReconnect(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.IDENTITY_RUNTIME)) { test.succeed(); return; }
        test.assertTrue(RushOrRotProperties.competitionEnabled(), "The dedicated run requires the real enabled runtime");
        var fixture = new Fixture(test);
        var offlineHuman = new Fixture(test, "IdentityOffline");
        test.onEachTick(() -> {
            if (fixture.clock != null) fixture.clock.accumulateAndGet(System.nanoTime(), Math::max);
            fixture.client.acknowledge();
            offlineHuman.client.acknowledge();
            test.assertFalse(RoundRuntime.sessionState(fixture.server).filter(state -> state == RoundSession.State.FAILED).isPresent(),
                    "Production runtime failed: " + RoundRuntime.status(fixture.server));
        });
        var sequence = test.startSequence()
                .thenWaitUntil(() -> fixture.await(RoundRuntime.sessionState(fixture.server)
                        .filter(state -> state == RoundSession.State.OPEN).isPresent(), "Runtime bootstrap"))
                .thenExecute(fixture::installClock)
                .thenExecute(() -> {
                    offlineHuman.session = fixture.session;
                    offlineHuman.profiles = fixture.profiles;
                });
        fixture.login(sequence);
        offlineHuman.login(sequence);
        sequence.thenWaitUntil(() -> fixture.await(fixture.round().phase() == RoundPhase.WAITING
                        && !fixture.session.mutationPending(), "Independent round is ready"))
                .thenExecute(() -> SpatialInputFixtures.enterAssembly(fixture.player))
                .thenWaitUntil(() -> fixture.await(fixture.participant() != null && !fixture.session.mutationPending(), "Circle entry is durable"))
                .thenExecute(() -> SpatialInputFixtures.enterAssembly(offlineHuman.player))
                .thenWaitUntil(() -> fixture.await(offlineHuman.participant() != null && !fixture.session.mutationPending(), "Second circle entry is durable"))
                .thenWaitUntil(() -> fixture.await(fixture.round().phase() == RoundPhase.COUNTDOWN && !fixture.session.mutationPending(), "Hardcore countdown is admitted"))
                .thenWaitUntil(() -> fixture.await(offlineHuman.participant().ready() && !fixture.session.mutationPending(), "Second human is ready"))
                .thenExecute(() -> fixture.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> fixture.await(fixture.round().phase() == RoundPhase.RUNNING && !fixture.session.mutationPending()
                        && !PlayerProfiles.isLocked(fixture.player) && !PlayerProfiles.isLocked(offlineHuman.player), "Production runtime unlocks both hardcore humans"))
                .thenExecute(offlineHuman::disconnect)
                .thenWaitUntil(() -> fixture.await(!offlineHuman.participant().online()
                        && offlineHuman.participant().role() == ParticipantRole.HUMAN_ACTIVE && !fixture.session.mutationPending(),
                        "A genuinely admitted offline human preserves the round during this identity-only regression"))
                .thenExecute(fixture::testUnprotectedSpawn)
                .thenExecute(fixture::leaveAndDie)
                .thenWaitUntil(() -> fixture.await(fixture.campReady(), "Production death listener replaces the dead human in the monster lobby"))
                .thenExecute(() -> {
                    fixture.player = fixture.server.getPlayerList().getPlayer(fixture.profile.id());
                    fixture.assertMonster("after native respawn");
                    fixture.assertStoredIdentity();
                    fixture.disconnect();
                })
                .thenWaitUntil(() -> fixture.await(!fixture.participant().online() && !fixture.session.mutationPending(), "Native disconnect preserves an offline monster identity"));
        fixture.login(sequence);
        sequence.thenWaitUntil(() -> fixture.await(fixture.campReady() && fixture.participant().online(),
                        "Native UUID reconnect restores the committed monster lobby"))
                .thenExecute(fixture::rejectMidroundGate)
                .thenWaitUntil(() -> fixture.await(!fixture.session.mutationPending(), "Rejected middle gate preserves the committed identity"))
                .thenExecute(() -> {
                    fixture.assertMonster("after native reconnect");
                    fixture.assertStoredIdentity();
                    fixture.disconnect();
                }).thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final GameProfile profile;
        final TestClient client;
        RoundSession session;
        PlayerProfiles profiles;
        AtomicLong clock;
        ServerPlayer player;
        ServerPlayer dead;
        ServerLevel roundLevel;
        Vec3 outside;
        AABB drops;
        Fixture(GameTestHelper test) { this(test, "IdentityHuman"); }
        Fixture(GameTestHelper test, String name) {
            this.test = test; server = test.getLevel().getServer();
            profile = new GameProfile(UUID.randomUUID(), name);
            client = new TestClient(server, profile);
        }

        void installClock() {
            session = service("SESSIONS", RoundSession.class);
            profiles = service("PROFILES", PlayerProfiles.class);
            test.assertValueEqual(round().sequence(), 1L, "Dedicated storage starts at its first round");
            clock = new AtomicLong(System.nanoTime());
            try {
                var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true);
                field.set(session, (MonotonicClock) clock::get);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }

        RoundSnapshot round() { return RoundRuntime.snapshot(server).orElseThrow(); }
        Participant participant() { return round().participants().get(profile.id()); }
        void await(boolean condition, String message) {
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, message + ": " + RoundRuntime.status(server));
        }

        void login(GameTestSequence sequence) {
            sequence.thenExecute(client::beginLogin)
                    .thenWaitUntil(() -> await(client.finishLogin(), "Native UUID player-data load"))
                    .thenExecute(() -> {
                        player = client.player();
                        client.acknowledge();
                        test.assertTrue(player.level() == LobbyWorld.open(server).holdingLevel() && PlayerProfiles.isLocked(player),
                                "Production native login remains in the lobby while the profile is verified");
                    }).thenWaitUntil(() -> await(profiles.isReady(profile.id(), round()), "Production profile journal is ready"));
        }

        void testUnprotectedSpawn() {
            var worlds = service("WORLDS", RoundWorldBundle.class);
            roundLevel = worlds.level(Level.OVERWORLD);
            test.assertTrue(player.level() == roundLevel && !ProtectionRuntime.protectedEntity(player), "The native human starts on unprotected natural terrain");
            test.assertTrue(ProtectionRuntime.protectedLevel(LobbyWorld.open(server).holdingLevel()), "The long-lived lobby remains protected");
            for (var dimension : java.util.List.of(Level.OVERWORLD, Level.NETHER, Level.END)) {
                test.assertFalse(ProtectionRuntime.protectedLevel(worlds.level(dimension)), "No formal round dimension is protected");
            }
            test.assertFalse(ProtectionRuntime.rejectInteraction(player, roundLevel), "Spawn building and interactions use ordinary survival rules");
            float health = player.getHealth();
            test.assertTrue(player.hurtServer(roundLevel, player.damageSources().genericKill(), 1), "Native damage is allowed immediately at spawn");
            test.assertValueEqual(player.getHealth(), health - 1, "Spawn has no area-based damage immunity");
            test.assertValueEqual(participant().role(), ParticipantRole.HUMAN_ACTIVE, "Nonlethal spawn damage preserves the human identity");
            player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
            player.getEnderChestInventory().setItem(0, new ItemStack(Items.EMERALD, 6));
            player.awardStat(net.minecraft.stats.Stats.CUSTOM.get(net.minecraft.stats.Stats.JUMP), 11);
            var advancement = server.getAdvancements().get(Identifier.parse("minecraft:story/mine_stone"));
            advancement.value().criteria().keySet().forEach(criterion -> player.getAdvancements().award(advancement, criterion));
            outside = findNaturalStanding(worlds);
            move(outside);
            test.assertTrue(player.position().distanceTo(outside) < .01, "Leaving spawn needs no durable exit permission");
        }

        Vec3 findNaturalStanding(RoundWorldBundle worlds) {
            for (int distance = 2; distance <= 12; distance++) for (var direction : Direction.Plane.HORIZONTAL) {
                var column = worlds.spawn().relative(direction, distance);
                for (int dy = -12; dy <= 12; dy++) {
                    BlockPos feet = column.offset(0, dy, 0);
                    if (RoundWorldBundle.safeStanding(roundLevel, feet)) return Vec3.atBottomCenterOf(feet);
                }
            }
            throw new IllegalStateException("The round has no nearby loaded natural standing point");
        }

        void leaveAndDie() {
            move(outside);
            test.assertTrue(player.position().distanceTo(outside) < .01 && !ProtectionRuntime.protectedEntity(player), "Movement reaches a natural standing point");
            var worlds = service("WORLDS", RoundWorldBundle.class);
            move(Vec3.atBottomCenterOf(worlds.spawn()));
            test.assertTrue(player.position().distanceTo(Vec3.atBottomCenterOf(worlds.spawn())) < .01, "The same human life can freely return to spawn");
            clock.addAndGet(TimeUnit.SECONDS.toNanos(2));
            drops = new AABB(BlockPos.containing(player.position())).inflate(4);
            dead = player;
            test.assertTrue(player.hurtServer(roundLevel, player.damageSources().genericKill(), Float.MAX_VALUE), "Native lethal damage at spawn actually kills the human");
            test.assertTrue(dead.isDeadOrDying() && PlayerProfiles.isLocked(dead), "Production AFTER_DEATH immediately holds the dead native body");
            test.assertValueEqual(diamonds(), 3, "Vanilla drops all three human diamonds before the committed monster conversion");
            dead.connection.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
            test.assertTrue(server.getPlayerList().getPlayer(profile.id()) == dead && dead.connection.player == dead
                            && dead.isDeadOrDying(),
                    "A real respawn packet cannot replace the dead human before its hardcore identity commits");
        }

        boolean monsterReady() {
            var current = server.getPlayerList().getPlayer(profile.id());
            return participant() != null && participant().role() == ParticipantRole.MONSTER_LOBBY && current != null
                    && current != dead && current.isAlive() && current.level() == LobbyWorld.open(server).holdingLevel()
                    && profiles.isReady(profile.id(), round()) && !session.mutationPending();
        }

        /**
         * The camp kit projects the committed wallet into the backpack on its own tick, after the replacement body's
         * profile write lands; until then an empty backpack says nothing about what the body holds. A fresh monster's
         * death money waits at the merchants (docs/plan/复生补给解锁与商人对话.md 4.1), so nothing in the backpack can
         * signal the projection: once the body is ready, the projection is run on it here instead of awaited.
         */
        boolean campReady() {
            if (!monsterReady()) return false;
            CampKit.tick(server);
            return true;
        }

        int coins() {
            return occupied(server.getPlayerList().getPlayer(profile.id())).values().stream()
                    .filter(CampKit::isCoin).mapToInt(ItemStack::getCount).sum();
        }

        /** {@code stage} names which of the two checkpoints is asserting, so a failure says where the body changed. */
        void assertMonster(String stage) {
            player = server.getPlayerList().getPlayer(profile.id());
            test.assertValueEqual(round().phase(), RoundPhase.RESCUE, "An offline human turns the last death into a rescue, not an elimination");
            test.assertTrue(round().awaitingReconnect(), "The rescue waits for the offline human to reconnect");
            test.assertValueEqual(participant().role(), ParticipantRole.MONSTER_LOBBY, "The committed UUID remains a monster");
            test.assertValueEqual(participant().lifeSequence(), 1, "Death and reconnect do not create another human life");
            test.assertTrue(player.isAlive() && player.level() == LobbyWorld.open(server).holdingLevel() && PlayerProfiles.isLocked(player), "A living native monster remains isolated in the actual lobby");
            test.assertTrue(PlayerProfiles.canMoveInLobby(player), "The verified monster lobby permits native movement");
            test.assertValueEqual(player.gameMode.getGameModeForPlayer(), net.minecraft.world.level.GameType.ADVENTURE,
                    "Native monster respawn and reconnect use adventure mode");
            test.assertTrue(player.connection.player == player,
                    "The native connection must bind the replacement monster, not the removed dead human: listed="
                            + identity(player) + ",listener=" + identity(player.connection.player) + ",dead=" + identity(dead));
            // A one-star human (only mine_stone scored) leaves its coin fund at the witch and its emeralds at the trader,
            // waiting to be claimed (docs/plan/复生补给解锁与商人对话.md 4.1); nothing reaches the wallet on its own.
            var dues = participant().wallet().dues();
            test.assertTrue(dues.starterCoins() == MonsterCoins.starter(round().rules(), 1)
                            && dues.starterEmeralds() == dev.rushorrot.core.round.Emeralds.starter(round().rules(), 1),
                    "Becoming a monster leaves the death's coins and emeralds waiting exactly once (" + stage + "): " + dues);
            test.assertTrue(participant().wallet().coins() == 0 && participant().wallet().emeralds() == 0,
                    "Nothing is paid out before it is claimed (" + stage + ")");
            test.assertValueEqual(coins(), 0, "The backpack shows the committed wallet's coins (" + stage + "): " + inventory(player));
            test.assertValueEqual(occupied(player).values().stream().filter(CampKit::isEmerald).mapToInt(ItemStack::getCount).sum(), 0,
                    "The backpack shows the committed wallet's emeralds (" + stage + "): " + inventory(player));
            test.assertTrue(occupied(player).values().stream().allMatch(stack -> CampKit.isCoin(stack) || CampKit.isEmerald(stack)),
                    "Native respawn and reconnect cannot duplicate the dropped human inventory (" + stage + "): " + inventory(player));
            var ender = player.getEnderChestInventory().getItem(0);
            test.assertTrue(ender.is(Items.EMERALD) && !CampKit.isCoin(ender) && !CampKit.isEmerald(ender),
                    "The ender storage keeps the human's plain emeralds, neither coins nor camp emeralds");
            test.assertFalse(CampKit.isCoin(new ItemStack(Items.AMETHYST_SHARD, 6)) || CampKit.isCoinBag(new ItemStack(Items.AMETHYST_SHARD, 6)),
                    "Plain amethyst shards are not coins");
            test.assertValueEqual(ender.getCount(), 6, "This round's ender storage survives death and native reconnect");
            var advancement = server.getAdvancements().get(Identifier.parse("minecraft:story/mine_stone"));
            test.assertTrue(player.getAdvancements().getOrStartProgress(advancement).isDone(), "This round's native completed advancement survives");
            test.assertValueEqual(player.getStats().getValue(net.minecraft.stats.Stats.CUSTOM.get(net.minecraft.stats.Stats.JUMP)), 11,
                    "Actual native cumulative statistics survive monster conversion and PrepareSpawnTask reconnect");
            test.assertValueEqual(diamonds(), 3, "Exactly one set of native death drops remains in the original round");
        }

        /** Every occupied slot of {@code value}'s inventory, armour and offhand included. */
        Map<Integer, ItemStack> occupied(ServerPlayer value) {
            var items = new TreeMap<Integer, ItemStack>();
            var inventory = value.getInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                var stack = inventory.getItem(slot);
                if (!stack.isEmpty()) items.put(slot, stack);
            }
            return items;
        }

        /** {@link #occupied} for failure messages, with each stack's component patch. */
        String inventory(ServerPlayer value) {
            return occupied(value).entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue().getCount() + "x"
                    + entry.getValue().getItem() + entry.getValue().getComponentsPatch()).toList().toString();
        }

        void assertStoredIdentity() {
            try (var store = new SqliteRoundStore(server.getWorldPath(LevelResource.ROOT).resolve(dev.rushorrot.storage.RoundStoragePaths.DATABASE), "test", "test")) {
                var saved = RoundSnapshotCodec.decode(store.load(round().roundId()).orElseThrow().payload()).participants().get(profile.id());
                test.assertValueEqual(saved.role(), ParticipantRole.MONSTER_LOBBY, "The real SQLite snapshot stores the monster role");
                test.assertValueEqual(saved.lifeSequence(), 1, "The real SQLite snapshot preserves the human life count");
                var record = store.participantRecord(round().roundId(), profile.id()).orElseThrow();
                test.assertValueEqual(record.deathCount(), 1, "Actual death listeners produce one persisted death");
                test.assertValueEqual(record.revivalCount(), 0, "A monster respawn is never a human revival");
                test.assertTrue(record.humanNanos() >= TimeUnit.SECONDS.toNanos(2), "The final human interval remains in persisted history");
                test.assertTrue(record.advancementCount() >= 1, "The actual progress listener retains admitted human history");
            } catch (Exception error) { throw new IllegalStateException(error); }
        }

        int diamonds() {
            return roundLevel.getEntitiesOfClass(ItemEntity.class, drops).stream().map(ItemEntity::getItem)
                    .filter(stack -> stack.is(Items.DIAMOND)).mapToInt(ItemStack::getCount).sum();
        }
        void rejectMidroundGate() {
            player = server.getPlayerList().getPlayer(profile.id());
            var before = participant();
            SpatialInputFixtures.standInAssembly(player);
            client.acknowledge();
            test.assertFalse(dev.rushorrot.lobby.HumanEntry.guiding(player), "A committed monster cannot start human admission");
            test.assertTrue(LobbyWorld.open(server).presence(player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, true).isPresent(), "The circle never relocates the monster");
            test.assertValueEqual(participant().role(), before.role(), "Rejected admission preserves the monster role");
            test.assertValueEqual(participant().lifeSequence(), before.lifeSequence(), "Rejected admission cannot create another human life");
        }
        void move(Vec3 target) { player.teleport(new TeleportTransition(roundLevel, target, Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING)); client.acknowledge(); }
        void disconnect() {
            if (player == null) return;
            client.disconnect(Component.literal("Identity headless native reconnect"));
            var listed = server.getPlayerList().getPlayer(profile.id());
            boolean managed = profiles.manages(player);
            String details = ": listed=" + identity(listed) + ",expected=" + identity(player)
                    + ",listener=" + identity(player.connection.player) + ",profileManaged=" + managed;
            test.assertTrue(listed == null, "Native disconnect removes the UUID from PlayerList" + details);
            test.assertFalse(managed, "Native disconnect removes the replacement's profile binding" + details);
            player = null;
        }
        String identity(ServerPlayer value) {
            return value == null ? "null" : Integer.toHexString(System.identityHashCode(value)) + "[alive="
                    + value.isAlive() + ",removed=" + value.isRemoved() + ",level=" + value.level().dimension().identifier() + "]";
        }
        <T> T service(String name, Class<T> type) {
            try {
                var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true);
                return type.cast(((Map<?, ?>) field.get(null)).get(server));
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
    }

}
