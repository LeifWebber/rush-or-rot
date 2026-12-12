package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.BookPort;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.api.OperationTag;
import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.lobby.plan.LandingRules;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.book.WrittenBookPort;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyWorld;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Native production position/lectern/menu/death flow in one isolated server, no graphical client. */
public final class HumanEntryGameTest {
    @GameTest(maxTicks = 60000)
    public void campAssemblyCancellationDeathAndMiddleGate(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.HUMAN_ENTRY)) { test.succeed(); return; }
        var f = new Fixture(test);
        test.onEachTick(f::drain);
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                && RoundRuntime.snapshot(f.server).filter(r -> r.phase() == RoundPhase.WAITING).isPresent()
                && !((RoundSession) f.service("SESSIONS")).mutationPending(), "Camp ready"))
                .thenExecute(() -> { f.bind(); f.callbacks(); });
        f.a.login(sequence); f.b.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle(), "World ready"))
                .thenExecute(() -> {
                    var lobby = LobbyWorld.open(f.server); var bounds = lobby.plan().bounds();
                    test.assertValueEqual(lobby.installation().orElseThrow().pack().id(), "default", "A fresh world installs the built-in lobby pack");
                    for (int x = bounds.min().x(); x <= bounds.max().x(); x += 16) for (int z = bounds.min().z(); z <= bounds.max().z(); z += 16)
                        test.assertTrue(lobby.holdingLevel().getChunkSource().getChunkNow(x >> 4, z >> 4) != null, "Every lobby chunk is loaded");
                    test.assertTrue(lobby.holdingLevel().getChunkSource().getChunkNow(bounds.max().x() >> 4, bounds.max().z() >> 4) != null, "The far corner is loaded");
                    f.assertFacilitiesBuilt("Facility physically built");
                    for (var landing : Landing.values()) test.assertTrue(lobby.safeLanding(landing), "Safe landing: " + landing);
                    f.assertRoleModels();
                    f.assertLobby(); f.profileReady(f.b, false); f.hold = true; f.place(f.a, Landing.RESTORE_READY);
                })
                .thenWaitUntil(() -> f.await(f.session.mutationPending(), "Assembly pending SQLite callback"))
                .thenExecute(() -> f.place(f.a, Landing.CENTRAL))
                .thenIdle(3)
                .thenExecute(() -> { f.place(f.a, Landing.RESTORE_READY); f.hold = false; })
                .thenWaitUntil(() -> f.await(f.cancelSeen && f.ready(f.a) && f.idle(), "Fresh re-entry after cancelled old intention"))
                .thenExecute(() -> { test.assertValueEqual(f.round().remainingPhaseMillis(), 15000L, "Full new countdown");
                    test.assertFalse(PlayerProfiles.canMoveInLobby(f.b.player), "One pending profile stays individually frozen");
                    test.assertTrue(f.ready(f.a), "Another eligible UUID can prepare independently"); f.profileReady(f.b, true); f.clock.addAndGet(TimeUnit.SECONDS.toNanos(7)); })
                .thenWaitUntil(() -> f.await(f.idle(), "Seven second checkpoint"))
                .thenExecute(() -> f.place(f.b, Landing.RESTORE_READY))
                .thenWaitUntil(() -> f.await(f.ready(f.b) && f.idle(), "Later player joins remaining countdown"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.round().remainingPhaseMillis(), 8000L, "Later join does not reset");
                    test.assertValueEqual(f.round().participants().get(f.a.profile.id()).skin(), Fixture.SKIN_A, "Assembly records the skin the player logged in with");
                    test.assertValueEqual(f.round().participants().get(f.b.profile.id()).skin(), Fixture.SKIN_B, "An unsigned skin is recorded as it is");
                    f.a.move(.1, .42, 90, 15, false); f.a.player.connection.handlePlayerInput(new ServerboundPlayerInputPacket(new Input(false,false,false,false,true,false,false)));
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(7)); f.place(f.b, Landing.CENTRAL);
                })
                .thenWaitUntil(() -> f.await(!f.ready(f.b) && f.idle(), "Second leaves in final second"))
                .thenExecute(() -> { test.assertTrue(f.ready(f.a), "Jump and turn keep preparation"); f.place(f.a, Landing.CENTRAL); f.clock.addAndGet(TimeUnit.SECONDS.toNanos(2)); })
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle(), "Last-second exit cancels even at zero"))
                .thenExecute(() -> f.place(f.a, Landing.RESTORE_READY))
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.idle(), "Single human prepares"))
                .thenExecute(() -> {
                    f.oldRoleModels = LobbyInteractions.get(f.server).orElseThrow().roleModels().view(f.a.player);
                    f.a.disconnect();
                });
        f.a.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && !f.ready(f.a) && f.idle(), "Ordinary disconnect cancelled readiness"))
                .thenExecute(() -> {
                    LobbyInteractions.tick(f.server);
                    var router = LobbyInteractions.get(f.server).orElseThrow();
                    var ids = router.roleModels().view(f.a.player);
                    test.assertValueEqual(ids.size(), 4, "Reconnect restores the three native monster models and the witch");
                    test.assertTrue(ids.values().stream().flatMap(List::stream).noneMatch(id -> f.oldRoleModels.values().stream().anyMatch(old -> old.contains(id))),
                            "Reconnect never reuses stale role IDs");
                    HuntInputFixtures.click(f.a.player, f.oldRoleModels.get(LobbyFunction.ROLE_ZOMBIE).getFirst(), InteractionHand.MAIN_HAND);
                    test.assertValueEqual(router.lastResult(f.a.player).orElseThrow(), LobbyInteractions.Result.UNREGISTERED, "Old connection role ID is rejected");
                    test.assertFalse(LobbyWorld.open(f.server).presence(f.a.player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, true).isPresent(), "Reconnect stays outside");
                    f.place(f.a, Landing.RESTORE_READY);
                })
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.idle(), "Single human prepares again"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && !PlayerProfiles.isLocked(f.a.player) && f.idle(), "One human starts at natural spawn"))
                .thenExecute(() -> {
                    test.assertTrue(PlayerProfiles.isLocked(f.b.player), "Outside visitor was not admitted");
                    var worlds = (dev.rushorrot.world.RoundWorldBundle) f.service("WORLDS");
                    test.assertTrue(f.a.player.level() == worlds.level(net.minecraft.world.level.Level.OVERWORLD), "Natural round overworld admission");
                    test.assertTrue(Math.abs(f.a.player.getBlockX() - worlds.spawn().getX()) <= 10 && Math.abs(f.a.player.getBlockZ() - worlds.spawn().getZ()) <= 10
                            && dev.rushorrot.world.RoundWorldBundle.safeStanding(f.a.player.level(), f.a.player.blockPosition()), "An opening life lands in vanilla's respawn square");
                    f.a.player.setRespawnPosition(new ServerPlayer.RespawnConfig(net.minecraft.world.level.storage.LevelData.RespawnData.of(f.a.player.level().dimension(), worlds.spawn(), 0, 0), true), false);
                    f.a.player.getEnderChestInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
                    f.a.player.hurtServer(f.a.player.level(), f.a.player.damageSources().genericKill(), Float.MAX_VALUE);
                })
                // TODO(S3b): 原流程是普通模式：单人类阵亡后持久化为 HUMAN_RESPAWNING，点原版“重生”按钮按床/锚/自然出生点
                // 复活成第 2 条命，保留末影箱和重生绑定；随后 nativeRespawn 依次验证床、下界锚（消耗 1 格充能）、
                // 失效锚回落到本轮自然出生点（第 3～5 条命），再验证活着断线重连不新增生命。
                // 只剩极限挑战后单人阵亡即全灭结算，这段需要按极限流程重写；现在只改成能编译，运行必然失败。
                .thenWaitUntil(() -> f.await(f.round().participants().get(f.a.profile.id()).role() == dev.rushorrot.core.round.ParticipantRole.MONSTER_LOBBY && f.idle(), "Ordinary death persists"))
                .thenExecute(() -> { f.a.player.connection.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN)); f.a.player = f.a.player.connection.player; f.a.acknowledge(); })
                .thenWaitUntil(() -> f.await(!PlayerProfiles.isLocked(f.a.player) && f.round().participants().get(f.a.profile.id()).lifeSequence() == 2 && f.idle(), "Native respawn commits exactly one next life"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.a.player.getEnderChestInventory().getItem(0).getCount(), 3, "Ordinary death preserves ender storage");
                    test.assertTrue(f.a.player.getRespawnConfig() != null, "Ordinary death preserves respawn binding");
                });
        f.nativeRespawn(sequence, f::bed, 3, () -> {
            test.assertTrue(f.a.player.level() == f.bindingLevel && f.a.player.position().distanceTo(Vec3.atBottomCenterOf(f.binding)) < 4, "Valid native bed wins over natural spawn");
        });
        f.nativeRespawn(sequence, f::anchor, 4, () -> {
            test.assertTrue(f.a.player.level() == f.bindingLevel && f.a.player.position().distanceTo(Vec3.atBottomCenterOf(f.binding)) < 4, "Valid Nether anchor preserves dimension");
            test.assertValueEqual(f.bindingLevel.getBlockState(f.binding).getValue(net.minecraft.world.level.block.RespawnAnchorBlock.CHARGE), 3, "Vanilla consumes one anchor charge");
        });
        f.nativeRespawn(sequence, () -> f.bindingLevel.setBlockAndUpdate(f.binding, Blocks.AIR.defaultBlockState()), 5, () -> {
            var worlds = (dev.rushorrot.world.RoundWorldBundle) f.service("WORLDS");
            test.assertTrue(f.a.player.level() == worlds.level(net.minecraft.world.level.Level.OVERWORLD)
                    && f.a.player.position().distanceTo(Vec3.atBottomCenterOf(worlds.spawn())) < 4, "Invalid anchor falls back to this round's natural spawn");
        });
        sequence.thenExecute(() -> {
                    f.a.player.getInventory().setItem(4, new ItemStack(Items.GOLD_INGOT, 7));
                    f.savedPosition = f.a.player.position(); f.savedLevel = f.a.player.level(); f.a.disconnect();
                });
        f.a.login(sequence, true);
        sequence.thenExecute(() -> {
                    test.assertTrue(f.a.player.level() == f.savedLevel && f.a.player.position().distanceTo(f.savedPosition) < .1, "Living reconnect restores saved native location");
                    test.assertValueEqual(f.a.player.getInventory().getItem(4).getCount(), 7, "Living reconnect preserves inventory");
                    test.assertValueEqual(f.round().participants().get(f.a.profile.id()).lifeSequence(), 5, "Reconnect never creates another life");
                    f.place(f.b, Landing.RESTORE_READY);
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    test.assertTrue(dev.rushorrot.lobby.HumanEntry.guiding(f.b.player), "Standing in the circle mid-round starts portal guidance");
                    test.assertValueEqual(f.hint(f.b), "继续站着 · 走出集结区取消", "Guidance explains how to cancel");
                    test.assertTrue(LobbyWorld.open(f.server).presence(f.b.player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, true).isPresent(), "Mid-round circle never relocates an eligible visitor");
                    f.place(f.b, Landing.CENTRAL);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    test.assertFalse(dev.rushorrot.lobby.HumanEntry.guiding(f.b.player), "Leaving the circle cancels guidance");
                    test.assertValueEqual(f.round().participants().get(f.b.profile.id()).lifeSequence(), 0, "Leaving before the portal delay abandons admission");
                    f.hold = true; f.place(f.b, Landing.RESTORE_READY); f.guideStarted = f.server.getTickCount();
                })
                .thenWaitUntil(() -> f.await(f.session.mutationPending(), "Portal delay submits one admission"))
                .thenExecute(() -> {
                    test.assertTrue(f.server.getTickCount() - f.guideStarted >= 80, "Admission waits the vanilla portal delay");
                    test.assertFalse(dev.rushorrot.lobby.HumanEntry.guiding(f.b.player), "Submitted admission ends guidance");
                    f.place(f.b, Landing.CENTRAL); f.hold = false;
                })
                .thenWaitUntil(() -> f.await(!PlayerProfiles.isLocked(f.b.player) && f.idle(), "Submitted admission survives leaving the circle"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.round().participants().get(f.b.profile.id()).lifeSequence(), 1, "One middle admission");
                    var worlds = (dev.rushorrot.world.RoundWorldBundle) f.service("WORLDS");
                    double far = Math.hypot(f.b.player.getX() - worlds.spawn().getX() - .5, f.b.player.getZ() - worlds.spawn().getZ() - .5);
                    // The chosen column lies in the ring; an unfit one gives way to another of its chunk, up to a diagonal away.
                    double chunk = 16 * Math.sqrt(2);
                    test.assertTrue(f.b.player.level() == worlds.level(net.minecraft.world.level.Level.OVERWORLD)
                            && far >= 128 - chunk && far <= 1000 + chunk
                            && dev.rushorrot.world.RoundWorldBundle.safeStanding(f.b.player.level(), f.b.player.blockPosition()), "A mid-round life lands in the far ring: " + far);
                    f.b.client.reportLoaded();
                })
                .thenWaitUntil(() -> f.await(f.hint(f.b).startsWith("你在出生点"), "The far landing's bearing reaches the action bar"))
                .thenExecute(() -> {
                    test.assertTrue(f.hint(f.b).endsWith(" 格"), "Bearing names a rounded distance: " + f.hint(f.b));
                    test.assertFalse(dev.rushorrot.hunt.LateShelterRuntime.showing(f.b.player), "A normal round has no monsters to shelter a late entrant from");
                    test.assertTrue(f.round().participants().values().stream().allMatch(p -> p.role() == dev.rushorrot.core.round.ParticipantRole.HUMAN_ACTIVE), "Both are active ordinary humans");
                    // TODO(S3b): 原流程在这里用 updateNextMode 把下一轮设为极限挑战，再中止普通轮，验证极限轮里死者被祭坛/集结区拒绝。
                    // 下轮规则入口已删除，每一轮都是极限挑战，这一步只剩等待空闲。
                })
                .thenWaitUntil(() -> f.await(f.idle(), "Idle before aborting the first round"))
                .thenExecute(() -> { f.reply.set(null); f.session.adminAbort("fixture", "结束普通模式入场测试，验证极限死者拒绝", f.reply::set); })
                .thenWaitUntil(() -> f.await(f.round().sequence() == 2 && f.round().phase() == RoundPhase.PREPARING
                        && PlayerProfiles.canMoveInLobby(f.a.player) && PlayerProfiles.canMoveInLobby(f.b.player), "Hardcore round preparing with both back in camp"))
                .thenExecute(() -> {
                    f.place(f.a, Landing.RESTORE_READY);
                    var hint = f.hint(f.a);
                    test.assertTrue(hint.contains("挑战世界还在准备中"), "A closed circle explains itself instead of relocating: " + hint);
                    test.assertTrue(LobbyWorld.open(f.server).presence(f.a.player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, true).isPresent(), "Preparation never relocates the waiting player");
                    test.assertTrue(f.altarGlass().is(Blocks.TINTED_GLASS), "A dormant altar's tinted glass stops the beam");
                    f.altar(f.b);
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    // The history-book hand-out is a NOTICE one-shot and outranks facility hints for a few seconds by design.
                    LobbyInteractions.get(f.server).orElseThrow().hints(f.b.player).clear("notice");
                    test.assertTrue(f.hint(f.b).contains("祭坛只在挑战进行中开放"), "The altar explains itself outside a challenge: " + f.hint(f.b));
                    test.assertFalse(dev.rushorrot.lobby.RevivalAltar.channeling(f.b.player), "A dormant altar starts no rite");
                })
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.COUNTDOWN && f.ready(f.a) && f.idle(), "Standing in the circle when it opens prepares automatically"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(!PlayerProfiles.isLocked(f.a.player) && f.round().phase() == RoundPhase.RUNNING && f.idle(), "Hardcore opening admission"))
                // B joins once the challenge clock has run: a late entrant, sheltered from monsters' choice (初入荒野).
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(2)))
                .thenWaitUntil(() -> f.await(f.round().challengeNanos() > 0 && f.idle(), "The challenge clock has started"))
                .thenExecute(() -> f.place(f.b, Landing.RESTORE_READY))
                .thenWaitUntil(() -> f.await(f.round().participants().get(f.b.profile.id()) != null
                        && f.round().participants().get(f.b.profile.id()).lifeSequence() == 1
                        && !PlayerProfiles.isLocked(f.b.player) && f.idle(), "Hardcore middle admission"))
                .thenExecute(() -> {
                    var late = f.round().participants().get(f.b.profile.id());
                    test.assertValueEqual(late.skin(), Fixture.SKIN_B, "A middle admission records the skin too");
                    test.assertTrue(late.lateEntrant() && dev.rushorrot.core.hunt.LateShelter.sheltered(f.round().rules(), late), "A hardcore late entrant starts sheltered");
                    f.b.client.reportLoaded();
                })
                .thenWaitUntil(() -> f.await(dev.rushorrot.hunt.LateShelterRuntime.showing(f.b.player), "The shelter bar shows once the world has loaded"))
                .thenExecute(() -> f.a.player.hurtServer(f.a.player.level(), f.a.player.damageSources().genericKill(), Float.MAX_VALUE))
                .thenWaitUntil(() -> {
                    f.a.player = f.server.getPlayerList().getPlayer(f.a.profile.id());
                    f.await(f.idle() && f.round().participants().get(f.a.profile.id()).role() == dev.rushorrot.core.round.ParticipantRole.MONSTER_LOBBY
                            && PlayerProfiles.canMoveInLobby(f.a.player), "Hardcore death enters monster camp");
                })
                .thenExecute(() -> {
                    var plan = LobbyPlanFixtures.plan(f.server);
                    test.assertTrue(LobbyPlanFixtures.atLanding(plan, Landing.MONSTER, f.a.player.position()), "A monster lands exactly on a courtyard landing: at="
                            + f.a.player.position() + ", level=" + f.a.player.level().dimension().identifier() + ", landings=" + LandingRules.candidates(plan, Landing.MONSTER));
                    f.place(f.a, Landing.RESTORE_READY);
                })
                .thenIdle(100)
                .thenExecute(() -> {
                    test.assertTrue(LobbyWorld.open(f.server).presence(f.a.player, dev.rushorrot.core.lobby.plan.LobbyFunction.ASSEMBLY, true).isPresent(), "A dead UUID is never relocated out of the circle");
                    test.assertFalse(dev.rushorrot.lobby.HumanEntry.guiding(f.a.player), "A dead UUID cannot start admission guidance");
                    // The held-coin usage line (ITEM) outranks the circle's explanation by design.
                    LobbyInteractions.get(f.server).orElseThrow().hints(f.a.player).clear("item");
                    // So does what the death paid, told only once the client shows the camp.
                    LobbyInteractions.get(f.server).orElseThrow().hints(f.a.player).clear("notice");
                    test.assertTrue(f.hint(f.a).contains("去庭院或祭坛"), "The circle points a monster to the courtyard and altar: " + f.hint(f.a));
                    test.assertValueEqual(f.round().participants().get(f.a.profile.id()).role(), dev.rushorrot.core.round.ParticipantRole.MONSTER_LOBBY, "The circle cannot restore a dead UUID");
                    test.assertTrue(f.altarGlass().is(Blocks.STAINED_GLASS.pick(net.minecraft.world.item.DyeColor.YELLOW)), "A hardcore challenge lights the altar's beam");
                    f.altar(f.a);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    test.assertTrue(LobbyWorld.open(f.server).presence(f.a.player, LobbyFunction.ALTAR_PAD, false).isPresent(), "The gold pad is a standing cell");
                    test.assertFalse(dev.rushorrot.lobby.RevivalAltar.channeling(f.a.player), "A monster without totems starts no rite");
                    test.assertTrue(f.hint(f.a).contains("你没有复生图腾"), "The altar tells a totemless monster how to earn one: " + f.hint(f.a));
                    test.assertValueEqual(f.round().participants().get(f.a.profile.id()).role(), dev.rushorrot.core.round.ParticipantRole.MONSTER_LOBBY, "Standing on the altar without a totem changes nothing");
                    // The sheltered model refuses the hunt with its reason, without a search or its retry penalty.
                    HuntInputFixtures.hunt(f.a.client, f.b.profile.id());
                    test.assertTrue(dev.rushorrot.lobby.LobbyRuntime.huntTarget(f.a.player).isEmpty(), "A sheltered life cannot be chosen");
                    test.assertTrue(f.hint(f.a).contains("初入荒野，稍后才能追猎"), "The refusal says why: " + f.hint(f.a));
                    test.assertTrue(f.b.client.packets(net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket.class).stream()
                            .noneMatch(t -> t.text().getString().equals(dev.rushorrot.hunt.LateShelterRuntime.ENDED_TITLE)), "No ending title while sheltered");
                    f.clock.addAndGet(TimeUnit.MINUTES.toNanos(5));
                })
                .thenWaitUntil(() -> f.await(!dev.rushorrot.hunt.LateShelterRuntime.showing(f.b.player)
                        && f.b.client.packets(net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket.class).stream()
                                .anyMatch(t -> t.text().getString().equals(dev.rushorrot.hunt.LateShelterRuntime.ENDED_TITLE)),
                        "Five minutes of its own human time end the shelter with a title"))
                .thenExecute(() -> {
                    var projections = LobbyInteractions.get(f.server).orElseThrow().projections();
                    var selection = HuntInputFixtures.model(f.a.client, f.b.profile.id());
                    test.assertFalse(projections.sheltered(f.a.player, selection), "The model is huntable again");
                    f.a.disconnect(); f.b.disconnect();
                }).thenSucceed();
    }

    static final class Fixture {
        /** The skins the two peers log in with, as an online server's profiles carry them. */
        static final dev.rushorrot.core.round.PlayerSkin SKIN_A = new dev.rushorrot.core.round.PlayerSkin("c2tpbkE=", "c2lnQQ==");
        static final dev.rushorrot.core.round.PlayerSkin SKIN_B = new dev.rushorrot.core.round.PlayerSkin("c2tpbkI=", null);
        final GameTestHelper test;
        final MinecraftServer server;
        final AtomicLong clock = new AtomicLong(System.nanoTime());
        final AtomicReference<RoundSession.Reply> reply = new AtomicReference<>();
        final Peer a, b;
        RoundSession session;
        PlayerProfiles profiles;
        Vec3 savedPosition;
        net.minecraft.server.level.ServerLevel savedLevel;
        String lastStage;
        int stageStarted;
        Map<LobbyFunction, List<Integer>> oldRoleModels;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("CampHumanA", SKIN_A); b = new Peer("CampHumanB", SKIN_B);
        }
        @SuppressWarnings("unchecked") <T> T service(String name) {
            try { var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true); return (T) ((Map<?, ?>) field.get(null)).get(server); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void bind() {
            session = service("SESSIONS"); profiles = service("PROFILES");
            clock.set(System.nanoTime());
            try {
                var last = RoundSession.class.getDeclaredField("lastCheckpointNanos"); last.setAccessible(true); last.set(session, clock.get());
                var ef = RoundSession.class.getDeclaredField("engine"); ef.setAccessible(true); var engine = ef.get(session);
                var boundary = dev.rushorrot.core.round.RoundEngine.class.getDeclaredField("boundary"); boundary.setAccessible(true); boundary.set(engine, clock.get());
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
            try { var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true); field.set(session, (MonotonicClock) clock::get); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) {
                lastStage = stage; stageStarted = server.getTickCount();
                System.out.println("Lobby movement stage: " + stage);
            }
            if (!condition && server.getTickCount() - stageStarted > 5000) throw new IllegalStateException("Lobby stage timed out: " + stage
                    + "; " + RoundRuntime.status(server) + "; " + RoundRuntime.snapshot(server).orElseThrow().participants());
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }
        dev.rushorrot.core.round.RoundSnapshot round() { return session.snapshot().orElseThrow(); }
        boolean idle() { return !session.mutationPending(); }
        boolean ready(Peer peer) { var p = round().participants().get(peer.profile.id()); return p != null && p.ready(); }
        void place(Peer peer, Landing landing) { profiles.placeInLobby(peer.player, landing); peer.acknowledge(); }
        /** Onto the altar's north-west gold cell. */
        void altar(Peer peer) {
            var lobby = LobbyWorld.open(server);
            var pos = LobbyPlanFixtures.onAltar(server);
            peer.player.teleportTo(lobby.holdingLevel(), pos.x, pos.y, pos.z, java.util.Set.of(), 0, 0, true); peer.acknowledge();
        }
        net.minecraft.world.level.block.state.BlockState altarGlass() {
            var lobby = LobbyWorld.open(server);
            return lobby.holdingLevel().getBlockState(LobbyPlanFixtures.altarGlass(server));
        }
        final java.util.concurrent.LinkedBlockingQueue<Runnable> held = new java.util.concurrent.LinkedBlockingQueue<>();
        boolean hold, cancelSeen;
        void callbacks() {
            try {
                var listener = RoundSession.class.getDeclaredField("committedListener"); listener.setAccessible(true);
                @SuppressWarnings("unchecked") var original = (java.util.function.BiConsumer<dev.rushorrot.core.round.RoundSnapshot, dev.rushorrot.core.round.RoundSnapshot>) listener.get(session);
                session.onCommitted((before, after) -> {
                    original.accept(before, after);
                    var old = before.participants().get(a.profile.id()); var next = after.participants().get(a.profile.id());
                    if (old != null && next != null && old.ready() && !next.ready()) cancelSeen = true;
                });
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
            try { var field = RoundSession.class.getDeclaredField("callbacks"); field.setAccessible(true); field.set(session, (java.util.concurrent.Executor) held::add); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void drain() { if (!hold) { Runnable task; while ((task = held.poll()) != null) task.run(); } }
        BlockPos binding;
        net.minecraft.server.level.ServerLevel bindingLevel;
        // Controlled bed/anchor terrain exists only in this test artifact, never in camp production.
        void clearRespawnArea(net.minecraft.server.level.ServerLevel level, BlockPos pos) {
            level.getChunk(pos);
            for (int x=-3;x<=3;x++) for (int z=-3;z<=3;z++) {
                level.setBlockAndUpdate(pos.offset(x,-1,z), Blocks.OBSIDIAN.defaultBlockState());
                for(int y=0;y<3;y++) level.setBlockAndUpdate(pos.offset(x,y,z), Blocks.AIR.defaultBlockState());
            }
        }
        void bed() {
            var worlds = (dev.rushorrot.world.RoundWorldBundle) service("WORLDS");
            bindingLevel = worlds.level(net.minecraft.world.level.Level.OVERWORLD); binding = worlds.spawn().offset(8,10,0);
            clearRespawnArea(bindingLevel, binding);
            var bed = Blocks.BED.pick(net.minecraft.world.item.DyeColor.RED).defaultBlockState().setValue(net.minecraft.world.level.block.HorizontalDirectionalBlock.FACING, Direction.EAST);
            bindingLevel.setBlock(binding.west(), bed.setValue(net.minecraft.world.level.block.AbstractBedBlock.PART, net.minecraft.world.level.block.state.properties.BedPart.FOOT), 2);
            bindingLevel.setBlock(binding, bed.setValue(net.minecraft.world.level.block.AbstractBedBlock.PART, net.minecraft.world.level.block.state.properties.BedPart.HEAD), 2);
            a.player.setRespawnPosition(new ServerPlayer.RespawnConfig(net.minecraft.world.level.storage.LevelData.RespawnData.of(bindingLevel.dimension(), binding, 0, 0), false), false);
        }
        void anchor() {
            var worlds = (dev.rushorrot.world.RoundWorldBundle) service("WORLDS");
            bindingLevel = worlds.level(net.minecraft.world.level.Level.NETHER); binding = new BlockPos(0,60,0); clearRespawnArea(bindingLevel,binding);
            bindingLevel.setBlockAndUpdate(binding, Blocks.RESPAWN_ANCHOR.defaultBlockState().setValue(net.minecraft.world.level.block.RespawnAnchorBlock.CHARGE, 4));
            a.player.setRespawnPosition(new ServerPlayer.RespawnConfig(net.minecraft.world.level.storage.LevelData.RespawnData.of(bindingLevel.dimension(), binding, 0, 0), false), false);
        }
        void nativeRespawn(GameTestSequence sequence, Runnable setup, int life, Runnable assertion) {
            sequence.thenExecute(() -> { setup.run(); a.player.hurtServer(a.player.level(), a.player.damageSources().genericKill(), Float.MAX_VALUE); })
                    // TODO(S3b): 原为普通模式原版重生：死亡后等 HUMAN_RESPAWNING，再点“重生”进入下一条命。极限挑战没有原版重生，需重写。
                    .thenWaitUntil(() -> await(idle() && round().participants().get(a.profile.id()).role() == dev.rushorrot.core.round.ParticipantRole.MONSTER_LOBBY, "Native death for life " + life))
                    .thenExecute(() -> { a.player.connection.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN)); a.player = a.player.connection.player; a.acknowledge(); })
                    .thenWaitUntil(() -> await(idle() && !PlayerProfiles.isLocked(a.player) && round().participants().get(a.profile.id()).lifeSequence() == life, "Native respawn life " + life))
                    .thenExecute(assertion);
        }
        void profileReady(Peer peer, boolean ready) {
            // Controlled per-UUID pending adapter, not a simulated disk failure.
            try {
                var field = PlayerProfiles.class.getDeclaredField("players"); field.setAccessible(true);
                var entry = ((Map<?, ?>)field.get(profiles)).get(peer.profile.id());
                var state = entry.getClass().getDeclaredField("ready"); state.setAccessible(true); state.set(entry, ready);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        int guideStarted;
        String hint(Peer peer) {
            dev.rushorrot.lobby.HumanEntry.tick(server);
            return LobbyInteractions.get(server).orElseThrow().hints(peer.player).current(System.nanoTime() / 1_000_000).orElse("");
        }
        void click(Peer peer, short slot) {
            var menu = peer.player.containerMenu;
            peer.player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), slot, (byte)0,
                net.minecraft.world.inventory.ContainerInput.PICKUP, new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(), net.minecraft.network.HashedStack.EMPTY));
        }
        void assertLobby() {
            for (var peer : List.of(a, b)) {
                test.assertTrue(LobbyWorld.isLobby(peer.player.level()) && PlayerProfiles.canMoveInLobby(peer.player), "Healthy verified peers share the active lobby");
                test.assertTrue(PlayerProfiles.isLocked(peer.player), "Movement does not grant competition admission");
                test.assertValueEqual(peer.player.gameMode.getGameModeForPlayer(), GameType.ADVENTURE, "Every lobby peer is in adventure mode");
                test.assertFalse(peer.player.getAbilities().mayBuild || peer.player.getAbilities().mayfly, "Lobby abilities are authoritative");
            }
            test.assertTrue(a.player.level() == b.player.level(), "Both peers belong to the same native level");
        }
        void assertRoleModels() {
            LobbyInteractions.tick(server);
            var router = LobbyInteractions.get(server).orElseThrow();
            var ids = router.roleModels().view(a.player);
            test.assertValueEqual(ids.size(), 4, "Waiting humans see all three monster choices and the witch merchant");
            var others = router.roleModels().view(b.player).values().stream().flatMap(List::stream).toList();
            test.assertTrue(ids.values().stream().flatMap(List::stream).noneMatch(others::contains), "Each connection owns independent role IDs");
            for (var facility : List.of(LobbyFunction.ROLE_ZOMBIE, LobbyFunction.ROLE_SKELETON, LobbyFunction.ROLE_CREEPER)) {
                int id = ids.get(facility).getFirst();
                var spawn = a.client.packets(ClientboundAddEntityPacket.class).stream().filter(p -> p.getId() == id).findFirst().orElseThrow();
                var type = switch (facility) {
                    case ROLE_ZOMBIE -> net.minecraft.world.entity.EntityTypes.ZOMBIE;
                    case ROLE_SKELETON -> net.minecraft.world.entity.EntityTypes.SKELETON;
                    case ROLE_CREEPER -> net.minecraft.world.entity.EntityTypes.CREEPER;
                    default -> throw new AssertionError("Not a monster facility");
                };
                test.assertTrue(spawn.getType() == type, "Uses the native full monster model: " + facility);
                var pos = LobbyPlanFixtures.model(server, facility);
                test.assertTrue(pos.distanceToSqr(new Vec3(spawn.getX(), spawn.getY(), spawn.getZ())) < .000001, "Model occupies the former lectern position");
                test.assertTrue(a.player.level().getEntity(id) == null, "Display is never a live hostile mob");
                test.assertTrue(a.client.packets().stream().anyMatch(p -> p instanceof ClientboundSetEntityDataPacket data && data.id() == id), "Native model metadata is sent");
            }
            int witch = ids.get(LobbyFunction.MERCHANT).getFirst();
            test.assertTrue(a.client.packets(ClientboundAddEntityPacket.class).stream().anyMatch(p -> p.getId() == witch
                            && p.getType() == net.minecraft.world.entity.EntityTypes.WITCH), "The merchant is a native witch model");
            test.assertTrue(a.player.level().getEntity(witch) == null, "The witch is never a live mob");
            test.assertTrue(a.client.packets().stream().anyMatch(p -> p instanceof ClientboundSetEquipmentPacket equipment
                    && equipment.getEntity() == ids.get(LobbyFunction.ROLE_SKELETON).getFirst()
                    && equipment.getSlots().stream().anyMatch(slot -> slot.getFirst() == net.minecraft.world.entity.EquipmentSlot.MAINHAND
                    && slot.getSecond().is(Items.BOW))), "Skeleton carries its native bow");
            int id = ids.get(LobbyFunction.ROLE_ZOMBIE).getFirst();
            HuntInputFixtures.click(a.player, id, InteractionHand.MAIN_HAND);
            test.assertValueEqual(router.lastResult(a.player).orElseThrow(), LobbyInteractions.Result.DISTANCE, "Remote role click is rejected");
            var pos = LobbyPlanFixtures.model(server, LobbyFunction.ROLE_ZOMBIE);
            HuntInputFixtures.move(a.player, pos.add(0, 0, 2)); a.acknowledge();
            HuntInputFixtures.click(a.player, id, InteractionHand.OFF_HAND);
            test.assertValueEqual(router.lastResult(a.player).orElseThrow(), LobbyInteractions.Result.INPUT, "Offhand role duplicate is rejected");
            var forged = new ServerboundInteractPacket(id, InteractionHand.MAIN_HAND, new Vec3(Double.NaN, 1, 0), false);
            test.assertValueEqual(LobbyInteractions.entity(a.player, forged), LobbyInteractions.Result.INPUT, "Invalid model hit is rejected");
            var packet = new ServerboundInteractPacket(id, InteractionHand.MAIN_HAND, new Vec3(0, 1, 0), false);
            int before = a.client.packets().size();
            test.assertValueEqual(LobbyInteractions.entity(a.player, packet), LobbyInteractions.Result.ACCEPTED, "Role model reaches the existing facility action");
            int after = a.client.packets().size();
            test.assertTrue(after > before, "Existing closed-area feedback is preserved");
            LobbyInteractions.entity(a.player, packet);
            test.assertValueEqual(a.client.packets().size(), after, "Two network guards dispatch each click once");
            test.assertFalse(session.mutationPending(), "Waiting humans cannot bypass existing role restrictions");
            place(a, Landing.CENTRAL);
        }
        /** Every block trigger holds its expected block; every model stands in air. */
        void assertFacilitiesBuilt(String message) {
            var lobby = LobbyWorld.open(server); var level = lobby.holdingLevel();
            for (var trigger : lobby.plan().triggers()) {
                if (trigger.block() == null) continue;
                var actual = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(level.getBlockState(LobbyWorld.pos(trigger.block())).getBlock());
                test.assertValueEqual(actual.toString(), trigger.blockId(), message + ": " + trigger.function().id());
            }
            for (var model : lobby.plan().models())
                test.assertTrue(level.getBlockState(BlockPos.containing(LobbyWorld.position(model.point()))).isAir(), message + ": " + model.function().id());
            for (var key : List.of(dev.rushorrot.core.round.ShopOffer.TRIAL_KEY, dev.rushorrot.core.round.ShopOffer.OMINOUS_KEY)) {
                var function = key == dev.rushorrot.core.round.ShopOffer.OMINOUS_KEY ? LobbyFunction.OMINOUS_VAULT : LobbyFunction.VAULT;
                var state = level.getBlockState(LobbyPlanFixtures.block(server, function));
                test.assertTrue(state.getValue(net.minecraft.world.level.block.VaultBlock.OMINOUS) == (function == LobbyFunction.OMINOUS_VAULT), message + ": ominous " + function.id());
            }
        }
        void assertProtectionAndUi() {
            var floor = BlockPos.containing(a.player.position()).below(2);
            // The jump can leave feet above the ground; target the camp floor under the spawn's layer directly.
            floor = new BlockPos(floor.getX(), LobbyWorld.open(server).holdingLevel().getRespawnData().pos().getY() - 1, floor.getZ());
            var original = a.player.level().getBlockState(floor);
            a.player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, floor, Direction.UP, 1));
            test.assertFalse(a.player.gameMode.destroyBlock(floor), "Native block breaking cannot bypass lobby protection");
            a.player.getInventory().setItem(0, new ItemStack(Items.STONE));
            a.player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(floor), Direction.UP, floor, false), 2));
            test.assertTrue(a.player.level().getBlockState(floor).equals(original) && a.player.level().getBlockState(floor.above()).isAir(), "Both block packets leave terrain unchanged");
            test.assertFalse(a.player.hurtServer(a.player.level(), a.player.damageSources().playerAttack(b.player), 5), "Lobby bodies cannot be damaged");
            a.player.getInventory().clearContent();
            var book = HistoryBookGameTest.simpleBook("大厅测试历史书", "只读历史");
            a.player.getInventory().setItem(0, WrittenBookPort.createItem(new OperationTag(book.roundId(), UUID.randomUUID(), 1), book,
                    BookPort.Copy.MANUAL, a.player.registryAccess()));
            int before = a.client.packets().size();
            a.player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 3, 0, 0));
            var packets = a.client.packets();
            test.assertTrue(packets.subList(before, packets.size()).stream().anyMatch(ClientboundOpenBookPacket.class::isInstance), "History book still opens through the actual use-item packet");
            a.player.getInventory().clearContent();
        }
        final class Peer {
            final GameProfile profile;
            final TestClient client;
            ServerPlayer player;
            int observedFrom;
            /** A peer of an offline server: its profile carries no skin. */
            Peer(String name) { this(new GameProfile(UUID.randomUUID(), name)); }
            Peer(String name, dev.rushorrot.core.round.PlayerSkin skin) {
                this(new GameProfile(UUID.randomUUID(), name, new com.mojang.authlib.properties.PropertyMap(
                        com.google.common.collect.ImmutableMultimap.of("textures", new com.mojang.authlib.properties.Property("textures", skin.value(), skin.signature())))));
            }
            private Peer(GameProfile profile) {
                this.profile = profile;
                client = new TestClient(server, profile);
            }
            List<Packet<?>> receivedPackets() { return client.packets(); }
            void login(GameTestSequence sequence) { login(sequence, false); }
            void login(GameTestSequence sequence, boolean active) {
                sequence.thenExecute(client::beginLogin)
                        .thenWaitUntil(() -> await(client.finishLogin(), "Native login data loaded"))
                        .thenExecute(() -> {
                            player = client.player(); client.acknowledge();
                            test.assertTrue(PlayerProfiles.isLocked(player), "Native login begins in quarantine");
                            assertFrozen();
                        }).thenWaitUntil(() -> await(active ? !PlayerProfiles.isLocked(player) : PlayerProfiles.canMoveInLobby(player), active ? "Living profile restored" : "Profile verification opens lobby movement"));
            }
            void assertFrozen() {
                var position = player.position();
                client.move(new Vec3(.4, 0, 0), 40, 0, true);
                test.assertTrue(player.position().distanceToSqr(position) < .000001 && !PlayerProfiles.canMoveInLobby(player), "Pending or failed profiles cannot move");
                acknowledge();
            }
            void move(double x, double y, float yaw, float pitch, boolean ground) {
                client.move(new Vec3(x, y, 0), yaw, pitch, ground);
                var target = client.position();
                test.assertTrue(player.position().distanceToSqr(target) < .000001, "Actual inbound movement reaches the server position: target="
                        + target + ", actual=" + player.position() + ", loaded=" + player.connection.hasClientLoaded()
                        + ", mobile=" + PlayerProfiles.canMoveInLobby(player));
            }
            boolean seesMovement(ServerPlayer other, boolean position, boolean rotation) {
                var packets = client.packets();
                return packets.subList(observedFrom, packets.size()).stream().anyMatch(packet -> packet instanceof ClientboundMoveEntityPacket move
                            && move.getEntity(player.level()) == other && (!position || move.hasPosition()) && (!rotation || move.hasRotation())
                        || packet instanceof ClientboundEntityPositionSyncPacket sync && sync.id() == other.getId()
                            && (!position || sync.hasPosition()) && (!rotation || sync.hasRotation()));
            }
            void command(String command) {
                try { server.getCommands().getDispatcher().execute(command, player.createCommandSourceStack()); }
                catch (Exception error) { throw new IllegalStateException(error); }
            }
            void acknowledge() { client.acknowledge(); }
            void disconnect() {
                client.disconnect(Component.literal("大厅原生重连回归")); player = null;
            }
        }
    }
}
