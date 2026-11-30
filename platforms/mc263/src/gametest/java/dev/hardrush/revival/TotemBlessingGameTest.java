package dev.hardrush.revival;

import com.mojang.authlib.GameProfile;
import dev.hardrush.HardRushProperties;
import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.round.*;
import dev.hardrush.gametest.TestClients;
import dev.hardrush.gametest.TestProperties;
import dev.hardrush.gametest.TestTeardown;
import dev.hardrush.revival.TotemProjection.Identity;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * The blessing revival totems give an active human (issue #110 §3): a real Looting I on the human copy only, vanilla
 * Luck by the count, reconciled every tick, and the attacker's Looting as vanilla's loot reads it. The round runtime is
 * scripted through {@link RevivalTotems.Access}, which is one per server, so the reconciling test only runs in its own
 * JVM: {@code -PhardrushTotemBlessing=true}. The item test touches no binding and also runs in the baseline.
 */
public final class TotemBlessingGameTest {
    private static final AtomicInteger ARENAS = new AtomicInteger();
    private static final int MAX_TICKS = 1200;

    @GameTest(maxTicks = 100)
    public void onlyTheHumanCopyCarriesLootingAndTheBlessingLines(GameTestHelper test) {
        if (HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var registries = test.getLevel().registryAccess();
        var looting = enchantment(test.getLevel(), Enchantments.LOOTING);
        var round = UUID.randomUUID();
        var human = RevivalTotems.held(registries, new Identity(round, ParticipantRole.HUMAN_ACTIVE, 1, 0), 2, 2);
        test.assertValueEqual(human.getEnchantments().getLevel(looting), 1, "The human copy carries a real Looting I");
        var lines = lore(human);
        test.assertValueEqual(lines.subList(lines.size() - 2, lines.size()), RevivalTotems.HUMAN_BLESSING,
                "Its description ends with the blessing");
        test.assertValueEqual(lines.get(0), "拿在手上阵亡时原地复生，消耗 1 个", "The usage line stays first");
        test.assertTrue(ItemStack.isSameItemSameComponents(human,
                RevivalTotems.held(registries, new Identity(round, ParticipantRole.HUMAN_ACTIVE, 1, 0), 2, 1)),
                "Two builds of the same copy match, so the projection never rebuilds it");

        var monster = RevivalTotems.held(registries, new Identity(round, ParticipantRole.MONSTER_LOBBY, 1, 0), 2, 2);
        test.assertFalse(monster.isEnchanted(), "The camp monster's copy carries no enchantment");
        test.assertFalse(lore(monster).stream().anyMatch(RevivalTotems.HUMAN_BLESSING::contains), "Nor the blessing lines");
        var shelf = RevivalTotems.offered(List.of("货架"));
        test.assertTrue(!shelf.isEnchanted() && !lore(shelf).stream().anyMatch(RevivalTotems.HUMAN_BLESSING::contains),
                "The witch's shelf copy neither");
        var floor = RevivalTotems.dropped(UUID.randomUUID(), round, new TotemDrops.Place(test.getLevel(), Vec3.ZERO));
        test.assertTrue(!floor.isEnchanted() && !lore(floor).stream().anyMatch(RevivalTotems.HUMAN_BLESSING::contains),
                "Nor a floor copy");
        test.succeed();
    }

    @GameTest(maxTicks = MAX_TICKS)
    public void carriedTotemsBlessActiveHumansWithLuckAndLooting(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.TOTEM_BLESSING)) { test.succeed(); return; }
        var f = new Fixture(test);
        TestTeardown.atEnd(test, f::close);
        var access = new ScriptedAccess();
        RevivalTotems.configure(f.server, access);
        TestTeardown.atEnd(test, () -> RevivalTotems.unconfigure(f.server));
        test.startSequence().thenWaitUntil(f::awaitArena).thenExecute(() -> {
            var human = f.join("HRLuckH");
            var monster = f.join("HRLuckM");
            access.put(monster, ParticipantRole.MONSTER_LOBBY, 3);

            // Luck follows the count, up to III.
            for (int charges = 1; charges <= 4; charges++) {
                access.put(human, ParticipantRole.HUMAN_ACTIVE, charges);
                f.tick();
                var luck = human.getEffect(MobEffects.LUCK);
                test.assertTrue(luck != null, "A human with " + charges + " totems is lucky");
                test.assertValueEqual(luck.getAmplifier(), Math.min(charges, 3) - 1, "Luck level for " + charges + " totems");
                test.assertTrue(luck.isInfiniteDuration() && !luck.isVisible() && luck.showIcon() && !luck.isAmbient(),
                        "Endless, without particles, with its icon");
            }
            test.assertTrue(monster.getEffect(MobEffects.LUCK) == null, "A camp monster holding totems is not lucky");

            // The projected copy is not rebuilt every tick.
            var copy = first(human);
            test.assertValueEqual(copy.getEnchantments().getLevel(f.enchantment(Enchantments.LOOTING)), 1, "The held copy shows Looting I");
            f.tick();
            test.assertTrue(first(human) == copy, "An unchanged copy stays the same stack");

            // Milk heals within a tick.
            human.removeAllEffects();
            f.tick();
            test.assertTrue(human.getEffect(MobEffects.LUCK) != null, "Cleared luck comes back");

            // Losing the totems, or no longer being this round's verified body, takes it away at once.
            access.put(human, ParticipantRole.HUMAN_ACTIVE, 0);
            f.tick();
            test.assertTrue(human.getEffect(MobEffects.LUCK) == null, "No totem, no luck");
            access.put(human, ParticipantRole.HUMAN_ACTIVE, 2);
            f.tick();
            test.assertTrue(human.getEffect(MobEffects.LUCK) != null, "Lucky again");
            access.body = false;
            f.tick();
            test.assertTrue(human.getEffect(MobEffects.LUCK) == null, "A body that is not this life's loses it");
            access.body = true;
            access.put(human, ParticipantRole.MONSTER_LOBBY, 2);
            f.tick();
            test.assertTrue(human.getEffect(MobEffects.LUCK) == null, "So does a human turned camp monster");

            // Looting as vanilla's loot reads it: the weapon's level plus one per totem, at most III.
            var looting = f.enchantment(Enchantments.LOOTING);
            var sharpness = f.enchantment(Enchantments.SHARPNESS);
            access.put(human, ParticipantRole.HUMAN_ACTIVE, 0);
            human.setItemInHand(InteractionHand.MAIN_HAND, sword(looting, 2, sharpness));
            test.assertValueEqual(EnchantmentHelper.getEnchantmentLevel(looting, human), 2, "Without totems, the weapon's own");
            access.put(human, ParticipantRole.HUMAN_ACTIVE, 1);
            test.assertValueEqual(EnchantmentHelper.getEnchantmentLevel(looting, human), 3, "One totem and Looting II");
            test.assertValueEqual(EnchantmentHelper.getEnchantmentLevel(sharpness, human), 4, "Other enchantments are untouched");
            access.put(human, ParticipantRole.HUMAN_ACTIVE, 3);
            human.setItemInHand(InteractionHand.MAIN_HAND, sword(looting, 3, sharpness));
            test.assertValueEqual(EnchantmentHelper.getEnchantmentLevel(looting, human), 3, "Three totems and Looting III stop at III");
            access.put(human, ParticipantRole.HUMAN_ACTIVE, 1);
            human.setItemInHand(InteractionHand.MAIN_HAND, sword(looting, 5, sharpness));
            test.assertValueEqual(EnchantmentHelper.getEnchantmentLevel(looting, human), 5, "A weapon above III is not lowered");
            human.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            test.assertValueEqual(EnchantmentHelper.getEnchantmentLevel(looting, human), 1, "Bare hands and one totem");
            human.setItemInHand(InteractionHand.MAIN_HAND,
                    RevivalTotems.held(human.registryAccess(), Identity.of(access.roundId, access.participant(human)), 1, 1));
            test.assertValueEqual(EnchantmentHelper.getEnchantmentLevel(looting, human), 1, "A totem in hand is not counted twice");
            monster.setItemInHand(InteractionHand.MAIN_HAND, sword(looting, 2, sharpness));
            test.assertValueEqual(EnchantmentHelper.getEnchantmentLevel(looting, monster), 2, "A camp monster's totems add nothing");
        }).thenIdle(1).thenSucceed();
    }

    private static Holder<Enchantment> enchantment(ServerLevel level, ResourceKey<Enchantment> key) {
        return level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(key);
    }

    private static List<String> lore(ItemStack stack) {
        return stack.get(DataComponents.LORE).lines().stream().map(line -> line.getString()).toList();
    }

    private static ItemStack sword(Holder<Enchantment> looting, int level, Holder<Enchantment> sharpness) {
        var sword = new ItemStack(Items.IRON_SWORD);
        sword.enchant(looting, level);
        sword.enchant(sharpness, 4);
        return sword;
    }

    private static ItemStack first(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) if (RevivalTotems.is(inventory.getItem(i))) return inventory.getItem(i);
        throw new IllegalStateException("No revival totem held");
    }

    /** A running hardcore round of scripted participants, plus the body check. */
    private static final class ScriptedAccess implements RevivalTotems.Access {
        final UUID roundId = UUID.randomUUID();
        final Map<UUID, Participant> players = new LinkedHashMap<>();
        boolean body = true;

        void put(ServerPlayer player, ParticipantRole role, int charges) {
            players.put(player.getUUID(), new Participant(player.getUUID(), player.getScoreboardName(), role, true, false, 0, 0, 1,
                    charges, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false));
        }

        Participant participant(ServerPlayer player) { return players.get(player.getUUID()); }

        @Override public Optional<RoundSnapshot> committed() {
            return Optional.of(new RoundSnapshot(roundId, 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 0, 0,
                    Map.copyOf(players), false, false, null));
        }
        @Override public boolean competitionLocked() { return false; }
        @Override public boolean bodyReady(ServerPlayer player, Participant participant) { return body; }
    }

    private static final class Fixture {
        final ServerLevel level;
        final MinecraftServer server;
        final BlockPos base;
        final List<ServerPlayer> players = new ArrayList<>();
        final List<EmbeddedChannel> channels = new ArrayList<>();

        Fixture(GameTestHelper test) {
            level = test.getLevel();
            server = level.getServer();
            base = new BlockPos(36000 + ARENAS.getAndIncrement() * 64, 150, 3000);
            level.setChunkForced(base.getX() >> 4, base.getZ() >> 4, true);
            for (int dx = -5; dx <= 5; dx++) for (int dz = -5; dz <= 5; dz++) {
                level.setBlockAndUpdate(base.offset(dx, -1, dz), Blocks.SMOOTH_STONE.defaultBlockState());
                for (int dy = 0; dy < 3; dy++) level.setBlockAndUpdate(base.offset(dx, dy, dz), Blocks.AIR.defaultBlockState());
            }
        }

        void awaitArena() {
            if (!level.isPositionEntityTicking(base)) throw new net.minecraft.gametest.framework.GameTestAssertException(
                    net.minecraft.network.chat.Component.literal("The arena is not entity ticking yet"), 0);
        }

        ServerPlayer join(String name) {
            var profile = new GameProfile(UUID.randomUUID(), name + ARENAS.get());
            var player = new ServerPlayer(server, level, profile, TestClients.information());
            var connection = new SilentConnection();
            channels.add(new EmbeddedChannel(connection));
            dev.hardrush.gametest.UnmanagedProfileFixtures.run(() -> server.getPlayerList().placeNewPlayer(connection, player,
                    TestClients.cookie(profile)));
            player.teleportTo(base.getX() + .5 + players.size() * 2, base.getY(), base.getZ() + .5);
            player.setGameMode(GameType.SURVIVAL);
            player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            players.add(player);
            return player;
        }

        /** One server tick of the two reconcilers, in production order. */
        void tick() {
            RevivalTotems.tick(server);
            TotemLuck.tick(server);
        }

        Holder<Enchantment> enchantment(ResourceKey<Enchantment> key) { return TotemBlessingGameTest.enchantment(level, key); }

        void close() {
            for (var player : players) {
                var current = server.getPlayerList().getPlayer(player.getUUID());
                if (current != null) server.getPlayerList().remove(current);
            }
            for (var channel : channels) channel.finishAndReleaseAll();
            level.setChunkForced(base.getX() >> 4, base.getZ() >> 4, false);
        }
    }

    private static final class SilentConnection extends Connection {
        SilentConnection() { super(PacketFlow.SERVERBOUND); }
        @Override public void send(Packet<?> packet) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {}
    }
}
