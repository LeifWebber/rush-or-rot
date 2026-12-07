package dev.hardrush.gametest;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import com.google.common.collect.ImmutableMultimap;
import dev.hardrush.core.lobby.LobbyContext;
import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.lobby.LobbyInteractions;
import dev.hardrush.core.lobby.PlaqueLayout;
import dev.hardrush.lobby.BoothPlaque;
import dev.hardrush.lobby.LobbyProjections;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.decoration.ArmorStand;
import dev.hardrush.core.api.BookPort;
import dev.hardrush.core.api.MonotonicClock;
import dev.hardrush.core.api.OperationTag;
import dev.hardrush.core.round.RoundPhase;
import dev.hardrush.round.RoundRuntime;
import dev.hardrush.round.RoundSession;
import dev.hardrush.book.WrittenBookPort;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.world.LobbyWorld;
import dev.hardrush.lobby.ButtonMenu;
import java.util.ArrayList;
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

/** Two native embedded connections; no rendered client, network skin download or player hunt business. */
public final class LobbyFoundationGameTest {
    @GameTest(maxTicks = 60000)
    public void dedicatedFacilitiesProjectionGenerationsAndRecoveryUseProductionGuards(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.LOBBY_FOUNDATION)) { test.succeed(); return; }
        var f = new Fixture(test); var scenario = new Scenario(f);
        test.onEachTick(() -> f.clock.accumulateAndGet(System.nanoTime(), Math::max));
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                && RoundRuntime.sessionState(f.server).filter(state -> state == RoundSession.State.OPEN).isPresent(), "Lobby ready"))
                .thenExecute(() -> { f.bind(); scenario.register(); });
        f.a.login(sequence); f.b.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.session.snapshot().orElseThrow().phase() == RoundPhase.WAITING
                        && !f.session.mutationPending(), "Adapters and profiles ready"))
                .thenExecute(() -> {
                    try { f.assertLobby(); scenario.facilities(); scenario.project(); scenario.pagination(); }
                    catch (RuntimeException error) { throw new IllegalStateException("Foundation initial protocol assertions", error); }
                })
                .thenExecute(() -> { scenario.beforeReconnect = scenario.aView.entities().getFirst().entityId(); f.a.disconnect(); })
                .thenExecute(() -> test.assertTrue(scenario.router.projections().view(f.b.player).isPresent(), "A disconnect preserves B mapping"));
        f.a.login(sequence);
        sequence.thenExecute(() -> { scenario.reconnected(); f.reply.set(null); f.session.adapterFailure("Foundation recovery fixture", new IllegalStateException("controlled fault")); })
                .thenWaitUntil(() -> f.await(f.session.state() == RoundSession.State.FAILED
                        && scenario.router.projections().view(f.a.player).isEmpty()
                        && scenario.router.projections().view(f.b.player).isEmpty(), "Recovery isolation"))
                .thenExecute(() -> {
                    test.assertTrue(scenario.router.projections().view(f.a.player).isEmpty()
                            && scenario.router.projections().view(f.b.player).isEmpty(), "Recovery removes both observer projections");
                    int rulesBefore = scenario.rulesOpened();
                    scenario.useBlock(f.a.player, scenario.rules, 77, InteractionHand.MAIN_HAND);
                    test.assertValueEqual(scenario.rulesOpened(), rulesBefore, "Unavailable session cannot open rules");
                    f.session.recheckStorage("fixture", "第1轮恢复门槛验证", f.reply::set);
                })
                .thenWaitUntil(() -> f.await(f.reply.get() != null && f.reply.get().success(), "Storage recheck complete"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.session.snapshot().orElseThrow().phase(), RoundPhase.RECOVERY_REQUIRED, "Recheck never resumes competition");
                    int rulesBefore = scenario.rulesOpened();
                    scenario.useBlock(f.a.player, scenario.rules, 78, InteractionHand.MAIN_HAND);
                    test.assertValueEqual(scenario.rulesOpened(), rulesBefore + 1, "Verified body can read rules after storage recheck in recovery");
                    var camp = LobbyWorld.open(f.server);
                    var history = LobbyPlanFixtures.block(f.server, dev.hardrush.core.lobby.plan.LobbyFunction.HISTORY);
                    scenario.teleport(f.a.player, LobbyPlanFixtures.before(history));
                    f.deskDialogs = f.a.client.packets(net.minecraft.network.protocol.common.ClientboundShowDialogPacket.class).size();
                    scenario.useBlock(f.a.player, history, 781, InteractionHand.MAIN_HAND);
                    test.assertFalse(ButtonMenu.isMenu(f.a.player), "The record desk is a dialog, never a chest");
                    scenario.teleport(f.a.player, LobbyPlanFixtures.outsideAssembly(f.server));
                    f.historyDrain = f.session.history(1, 0);
                })
                // Close-recovery refuses while any IO is in flight, including the session's own once-a-second checkpoint;
                // the next step runs in this same tick, so the session is still idle when it asks.
                .thenWaitUntil(() -> f.await(f.historyDrain.isDone() && !f.session.mutationPending()
                        && f.a.client.packets(net.minecraft.network.protocol.common.ClientboundShowDialogPacket.class).size() > f.deskDialogs
                        && dev.hardrush.record.DeskScreens.page(f.a.client.packets()).contains("现任冠军"),
                        "Rechecked healthy history service answers the real record desk during recovery; its IO drained before audited recovery close"))
                .thenExecute(() -> {
                    f.historyDrain.join();
                    f.reply.set(null); f.session.closeRecovery("fixture", "第1轮轮换清理验证", f.reply::set);
                })
                .thenWaitUntil(() -> f.await(f.reply.get()!=null && f.reply.get().success(), "Recovery close committed after read-only IO"))
                .thenWaitUntil(() -> f.await(f.session.snapshot().orElseThrow().sequence() == 2
                        && f.session.snapshot().orElseThrow().phase() == RoundPhase.WAITING
                        && PlayerProfiles.canMoveInLobby(f.a.player) && PlayerProfiles.canMoveInLobby(f.b.player), "New round ready"))
                .thenExecute(() -> {
                    test.assertTrue(scenario.router.projections().view(f.a.player).isEmpty(), "Rotation leaves no old page");
                    int before = scenario.ruleClicks;
                    scenario.useBlock(f.a.player, scenario.rules, 79, InteractionHand.MAIN_HAND);
                    test.assertValueEqual(scenario.ruleClicks, before, "Old block registration is removed on rotation");
                    scenario.register(); scenario.project();
                    scenario.click(f.a.player, scenario.beforeReconnect);
                    test.assertTrue(scenario.selections.isEmpty(), "Old connection/round ID cannot select a new target");
                    test.assertTrue(scenario.aView.entities().stream().noneMatch(e -> e.entityId() == scenario.beforeReconnect), "No model ID recycling across rounds");
                    scenario.router.projections().clear(); f.a.disconnect(); f.b.disconnect();
                    System.out.println("FOUNDATION_PROTOCOL_PASS: dedicated block, native mannequin metadata, independent viewers, stale IDs, reconnect, recovery and rotation");
                }).thenSucceed();
    }

    private static final class Scenario {
        final Fixture f; final GameTestHelper test;
        final ArrayList<LobbyProjections.Selection> selections = new ArrayList<>();
        final ArrayList<LobbyProjections.Target> targets = new ArrayList<>();
        LobbyInteractions router; BlockPos rules; int ruleClicks; int beforeReconnect;
        LobbyProjections.View aView, bView;
        Scenario(Fixture f) { this.f = f; test = f.test; }
        void register() {
            router = LobbyInteractions.get(f.server).orElseThrow();
            // A fixture lectern beside the central landing, where the player stands to use it.
            rules = LobbyPlanFixtures.fixtureSpot(f.server, 2);
            place(rules, Blocks.LECTERN);
            router.registerBlock(rules, Blocks.LECTERN, LobbyContext.RULES, p -> { ruleClicks++; dev.hardrush.lobby.RuleBook.open(p, f.session.snapshot().orElseThrow().rules()); });
            f.rules = rules;
        }
        /** Rule books the lectern has shown so far: the open-book packets on the recorded connection. */
        int rulesOpened() {
            return f.a.client.packets(ClientboundOpenBookPacket.class).size();
        }
        void place(BlockPos pos, net.minecraft.world.level.block.Block block) {
            // Fixture terrain only; production protection is restored BEFORE any input packet.
            try (var scope = dev.hardrush.gametest.RuntimeFixtures.protection(f.server, level -> false)) {
                var level = LobbyWorld.open(f.server).holdingLevel();
                level.setBlockAndUpdate(pos, block.defaultBlockState());
                test.assertTrue(level.getBlockState(pos).is(block), "Fixture places dedicated block idempotently");
            }
        }
        void useBlock(ServerPlayer p, BlockPos pos, int sequence, InteractionHand hand) {
            p.connection.handleUseItemOn(new ServerboundUseItemOnPacket(hand,
                    new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false), sequence));
        }
        void facilities() {
            test.assertTrue(dev.hardrush.protection.ProtectionRuntime.protectedEntity(f.a.player), "Actual production protection is enabled");
            // Camp arrivals scatter like vanilla respawns; stand at the exact landing beside the fixture lectern.
            teleport(f.a.player, LobbyPlanFixtures.outsideAssembly(f.server));
            useBlock(f.a.player, rules, 1, InteractionHand.MAIN_HAND);
            test.assertValueEqual(ruleClicks, 1, "Registered lectern reaches both guards: result=" + router.lastResult(f.a.player)
                    + ", verified=" + PlayerProfiles.verifiedLobbyBody(f.a.player));
            test.assertValueEqual(rulesOpened(), 1, "Native block packet opens the rule book");
            var packet = new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(rules), Direction.UP, rules, false), 2);
            test.assertValueEqual(LobbyInteractions.block(f.a.player, packet), LobbyInteractions.Result.ACCEPTED, "First layer accepts");
            test.assertValueEqual(LobbyInteractions.block(f.a.player, packet), LobbyInteractions.Result.ACCEPTED, "Other layer sees same consumed dispatch");
            test.assertValueEqual(ruleClicks, 2, "Guard order cannot double-dispatch the callback");
            f.a.player.closeContainer();
            useBlock(f.a.player, rules, 3, InteractionHand.OFF_HAND);
            test.assertValueEqual(ruleClicks, 2, "Offhand duplicate cannot trigger a second action");
            var invalid = new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(rules).add(1000,0,0), Direction.UP, rules, false), 4);
            f.a.player.connection.handleUseItemOn(invalid);
            test.assertValueEqual(ruleClicks, 2, "Forged hit vector is rejected");
            teleport(f.a.player, LobbyPlanFixtures.outsideAssembly(f.server).add(-10,0,0));
            useBlock(f.a.player, rules, 5, InteractionHand.MAIN_HAND);
            test.assertValueEqual(ruleClicks, 2, "Remote registered-facility request is rejected");
            teleport(f.a.player, LobbyPlanFixtures.outsideAssembly(f.server));
            var chest = rules.offset(0,0,2); place(chest, Blocks.CHEST);
            useBlock(f.a.player, chest, 6, InteractionHand.MAIN_HAND);
            test.assertFalse(ButtonMenu.isMenu(f.a.player) || f.a.player.containerMenu != f.a.player.inventoryMenu, "Ordinary container stays sealed");
            // Any block can be a facility now, but never air: a facility needs something to click.
            try { router.registerBlock(chest.above(), Blocks.AIR, LobbyContext.RULES, p -> {}); throw new AssertionError("Air registered"); }
            catch (IllegalArgumentException expected) { }
            var stand = new ArmorStand(EntityTypes.ARMOR_STAND, f.a.player.level());
            stand.setPos(f.a.player.position().add(1,0,0)); f.a.player.level().addFreshEntity(stand);
            f.a.player.getInventory().setItem(0, new ItemStack(Items.DIAMOND_CHESTPLATE));
            click(f.a.player, stand.getId());
            test.assertTrue(f.a.player.getMainHandItem().is(Items.DIAMOND_CHESTPLATE), "Unregistered entity cannot take equipment");
            stand.discard(); f.a.player.getInventory().clearContent();
            test.assertValueEqual(f.session.snapshot().orElseThrow().rules().huntRule(), RulesConfig.HuntRule.PERSONAL_TARGET, "New rounds use new semantics");
        }
        void project() {
            targets.clear(); selections.clear();
            targets.add(new LobbyProjections.Target(f.a.profile, 1, LobbyProjections.State.AVAILABLE));
            targets.add(new LobbyProjections.Target(f.b.profile, 7, LobbyProjections.State.AWAY));
            for (int i=2; i<21; i++) targets.add(new LobbyProjections.Target(new GameProfile(UUID.randomUUID(), "Model"+i), 1, LobbyProjections.State.AVAILABLE));
            aView = router.projections().show(f.a.player, router.round(), targets, 0, (p,s) -> selections.add(s));
            bView = router.projections().show(f.b.player, router.round(), targets, 1, (p,s) -> selections.add(s));
            test.assertValueEqual(aView.entities().size(), 20, "A sees 20 full models");
            test.assertValueEqual(bView.entities().size(), 1, "B independently sees page 2");
            var first = aView.entities().getFirst();
            var slot = LobbyWorld.position(LobbyPlanFixtures.plan(f.server).points(dev.hardrush.core.lobby.plan.LobbyFunction.DISPLAY_SLOT).getFirst());
            var spawned = f.a.client.packets(ClientboundAddEntityPacket.class).stream().filter(add -> add.getId() == first.entityId()).findFirst().orElseThrow();
            test.assertValueEqual(new Vec3(spawned.getX(), spawned.getY(), spawned.getZ()), slot, "A model stands exactly on its slot, not on the block corner");
            test.assertTrue(f.a.client.packets(ClientboundSetEntityDataPacket.class).stream().filter(p -> p.id() == first.entityId())
                    .flatMap(p -> p.packedItems().stream()).anyMatch(d -> d.value() instanceof ResolvableProfile profile
                            && profile.partialProfile().equals(f.a.profile)), "Native metadata retains the entire ORIGINAL profile including textures");
            var data = f.a.client.packets(ClientboundSetEntityDataPacket.class).stream()
                    .filter(p -> p.id() == first.entityId()).findFirst().orElseThrow();
            var wire = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), f.server.registryAccess());
            try {
                ClientboundSetEntityDataPacket.STREAM_CODEC.encode(wire, data);
                var decoded = ClientboundSetEntityDataPacket.STREAM_CODEC.decode(wire);
                test.assertTrue(decoded.packedItems().stream().anyMatch(d -> d.value() instanceof ResolvableProfile profile
                        && profile.partialProfile().equals(f.a.profile)), "Original signed texture fields survive the actual outbound native wire codec");
            } finally { wire.release(); }
            for (var id : aView.entities()) test.assertTrue(f.a.player.level().getEntity(id.entityId()) == null, "Projection has no real world entity");
            test.assertValueEqual(f.server.getPlayerList().getPlayerCount(), 2, "Models never count as real players");
            test.assertFalse(f.b.client.packets(ClientboundAddEntityPacket.class).stream().anyMatch(add -> add.getId() == first.entityId()), "A projection is never broadcast to B");
        }
        void pagination() {
            var old = aView; var bBefore = bView;
            moveToModel(f.a, old.entities().getFirst().entityId()); click(f.a.player, old.entities().getFirst().entityId());
            test.assertValueEqual(selections.size(), 1, "Actual native right-click reaches the mapped target");
            test.assertValueEqual(selections.getFirst().target(), f.a.profile.id(), "UUID selected rather than display name");
            selections.clear();
            var nextSign = BlockPos.containing(f.a.player.position()).offset(-1,0,0);
            place(nextSign, Blocks.OAK_SIGN);
            router.registerBlock(nextSign, Blocks.OAK_SIGN, LobbyContext.DISPLAY, p -> router.projections().turn(p, 1));
            int packetsBefore = f.b.client.packets().size();
            useBlock(f.a.player, nextSign, 32, InteractionHand.MAIN_HAND);
            aView = router.projections().view(f.a.player).orElseThrow();
            test.assertValueEqual(aView.page(), 1, "Actual registered pagination-sign packet flips only this observer");
            test.assertTrue(aView.generation() != old.generation(), "Every display has a new generation");
            test.assertValueEqual(router.projections().view(f.b.player).orElseThrow(), bBefore, "A paging preserves B page and IDs");
            test.assertValueEqual(f.b.client.packets().size(), packetsBefore, "A paging sends no packets to B");
            moveToModel(f.a, aView.entities().getFirst().entityId());
            click(f.a.player, old.entities().getFirst().entityId());
            click(f.a.player, bView.entities().getFirst().entityId());
            test.assertTrue(selections.isEmpty(), "Old page ID and another observer's ID cannot hit the new target");
            click(f.a.player, aView.entities().getFirst().entityId());
            test.assertValueEqual(selections.getFirst().target(), targets.get(20).originalProfile().id(), "Replacement ID maps only to new target");
            selections.clear();
            int previousLifeId = aView.entities().getFirst().entityId();
            aView = router.projections().show(f.a.player, router.round(), List.of(
                    new LobbyProjections.Target(f.a.profile, 2, LobbyProjections.State.AVAILABLE)), 0, (p,s) -> selections.add(s));
            moveToModel(f.a, aView.entities().getFirst().entityId());
            click(f.a.player, previousLifeId);
            test.assertTrue(selections.isEmpty(), "Previous generation cannot select a replacement life");
            click(f.a.player, aView.entities().getFirst().entityId());
            test.assertValueEqual(selections.getFirst().life(), 2, "Selection preserves the bound life sequence");
            selections.clear(); teleport(f.a.player, LobbyPlanFixtures.outsideAssembly(f.server));
            click(f.a.player, aView.entities().getFirst().entityId());
            test.assertTrue(selections.isEmpty(), "Remote model click is rejected");
            aView = router.projections().show(f.a.player, router.round(), targets, 0, (p,s) -> selections.add(s));
            moveToModel(f.a, aView.entities().get(1).entityId()); click(f.a.player, aView.entities().get(1).entityId());
            test.assertTrue(selections.isEmpty(), "Temporarily offline model cannot be selected");
            moveToModel(f.b, bView.entities().getFirst().entityId()); click(f.b.player, bView.entities().getFirst().entityId());
            test.assertValueEqual(selections.size(), 1, "B's own original page remains clickable"); selections.clear();
            shelteredCountdown();
        }
        /**
         * 初入荒野: a ticking countdown is a look, rewriting one plaque in place; a click still reaches the hunt, which
         * refuses it. The plaque floats over the model, which carries no name tag of its own.
         */
        void shelteredCountdown() {
            var sheltered = new java.util.ArrayList<>(targets);
            sheltered.set(0, new LobbyProjections.Target(f.a.profile, 1, LobbyProjections.State.SHELTERED));
            aView = router.projections().show(f.a.player, router.round(), sheltered, 0, (p,s) -> selections.add(s));
            int id = aView.entities().getFirst().entityId();
            long generation = aView.generation();
            int plaque = router.projections().plaque(f.a.player, id).orElseThrow();
            var spawned = f.a.client.packets(ClientboundAddEntityPacket.class).stream().filter(p -> p.getId() == plaque).findFirst().orElseThrow();
            test.assertValueEqual(spawned.getType(), EntityTypes.TEXT_DISPLAY, "A model's words float on a text display");
            test.assertTrue(f.a.client.packets(ClientboundSetEntityDataPacket.class).stream().filter(p -> p.id() == id)
                    .flatMap(p -> p.packedItems().stream()).noneMatch(d -> d.value() instanceof net.minecraft.network.chat.Component
                            || d.value() instanceof java.util.Optional<?> o && o.orElse(null) instanceof net.minecraft.network.chat.Component),
                    "The model itself has no name tag and no line under it");
            test.assertValueEqual(PlaquePackets.lines(f.a.client, plaque), List.of(f.a.profile.name(), "初入荒野"), "A sheltered model is named for it, under the name");
            java.util.function.Function<String, LobbyProjections.Look> clock = time -> new LobbyProjections.Look(BoothPlaque.Text.lines(List.of(
                    net.minecraft.network.chat.Component.literal(f.a.profile.name()), LobbyProjections.unavailable("初入荒野 " + time)), List.of()),
                    false, java.util.Map.of());
            router.projections().decorate(f.a.player, java.util.Map.of(f.a.profile.id(), clock.apply("4:32")));
            router.projections().decorate(f.a.player, java.util.Map.of(f.a.profile.id(), clock.apply("4:32")));
            test.assertValueEqual(PlaquePackets.lines(f.a.client, plaque), List.of(f.a.profile.name(), "初入荒野 4:32"), "The countdown rewrites the plaque");
            test.assertValueEqual(PlaquePackets.texts(f.a.client, plaque).stream().filter(n -> n.endsWith("4:32")).count(), 1L, "An unchanged clock sends nothing");
            router.projections().decorate(f.a.player, java.util.Map.of(f.a.profile.id(), clock.apply("4:31")));
            test.assertValueEqual(router.projections().view(f.a.player).orElseThrow().generation(), generation, "Ticking never rebuilds the page");
            test.assertValueEqual(router.projections().view(f.a.player).orElseThrow().entities().getFirst().entityId(), id, "The model keeps its entity");
            moveToModel(f.a, id); click(f.a.player, id);
            test.assertValueEqual(selections.size(), 1, "A sheltered model's click reaches the hunt action, which explains the refusal");
            test.assertTrue(router.projections().sheltered(f.a.player, selections.getFirst()), "The selection is known to be sheltered");
            selections.clear();
            details();
        }
        /**
         * Details fill the room kept under the name, so the name stays put; more than the room lifts the name instead of
         * falling onto the head. A stands right in front of the first slot, so a page built now shows them.
         */
        void details() {
            var name = net.minecraft.network.chat.Component.literal(f.a.profile.name());
            java.util.function.Function<Integer, LobbyProjections.Look> lines = n -> new LobbyProjections.Look(BoothPlaque.Text.lines(List.of(name),
                    java.util.stream.IntStream.range(0, n).mapToObj(i -> (net.minecraft.network.chat.Component) net.minecraft.network.chat.Component.literal("D" + i)).toList()),
                    false, java.util.Map.of());
            aView = router.projections().show(f.a.player, router.round(), List.of(new LobbyProjections.Target(f.a.profile, 1, LobbyProjections.State.AVAILABLE)),
                    java.util.Map.of(f.a.profile.id(), lines.apply(1)), 3, 0, (p, s) -> selections.add(s), (p, s) -> { });
            int plaque = router.projections().plaque(f.a.player, aView.entities().getFirst().entityId()).orElseThrow();
            test.assertValueEqual(PlaquePackets.lines(f.a.client, plaque), List.of(f.a.profile.name(), "D0"), "Details show close by");
            test.assertTrue(Math.abs(PlaquePackets.lift(f.a.client, plaque) - 2 * PlaqueLayout.LINE) < 1e-6, "Two of three reserved lines left free");
            router.projections().decorate(f.a.player, java.util.Map.of(f.a.profile.id(), lines.apply(5)), 3);
            test.assertValueEqual(PlaquePackets.lines(f.a.client, plaque).size(), 6, "Every detail line shows");
            test.assertValueEqual(PlaquePackets.lift(f.a.client, plaque), 0f, "Overflowing details rest on the base and lift the name");
        }
        void reconnected() {
            test.assertTrue(router.projections().view(f.a.player).isEmpty(), "Replacement connection starts without a page");
            aView = router.projections().show(f.a.player, router.round(), targets, 0, (p,s) -> selections.add(s));
            moveToModel(f.a, aView.entities().getFirst().entityId()); click(f.a.player, beforeReconnect);
            test.assertTrue(selections.isEmpty(), "Old connection's native ID remains invalid");
            teleport(f.a.player, LobbyPlanFixtures.outsideAssembly(f.server));
        }
        void moveToModel(Fixture.Peer peer, int id) {
            var packet = peer.client.packets(ClientboundAddEntityPacket.class).stream().filter(p -> p.getId()==id).findFirst().orElseThrow();
            test.assertValueEqual(packet.getType(), EntityTypes.MANNEQUIN, "Actual native full-body entity type");
            teleport(peer.player, new Vec3(packet.getX(),packet.getY(),packet.getZ()-2)); peer.client.acknowledge();
        }
        void teleport(ServerPlayer p, Vec3 pos) { p.connection.teleport(pos.x,pos.y,pos.z,0,0); if (p==f.a.player) f.a.client.acknowledge(); else f.b.client.acknowledge(); }
        void click(ServerPlayer p, int id) {
            // Round-trip the vanilla 26.3 wire codec: no page/generation exists in the packet.
            var bytes = io.netty.buffer.Unpooled.buffer();
            try {
                ServerboundInteractPacket.STREAM_CODEC.encode(bytes, new ServerboundInteractPacket(id, InteractionHand.MAIN_HAND, new Vec3(0,1,0), false));
                p.connection.handleInteract(ServerboundInteractPacket.STREAM_CODEC.decode(bytes));
            } finally { bytes.release(); }
        }
    }
    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final AtomicLong clock = new AtomicLong(System.nanoTime());
        final AtomicReference<RoundSession.Reply> reply = new AtomicReference<>();
        final Peer a, b;
        RoundSession session;
        java.util.concurrent.CompletableFuture<?> historyDrain;
        int deskDialogs;
        PlayerProfiles profiles;
        BlockPos rules;
        String lastStage;
        int stageStarted;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("LobbyMovingA"); b = new Peer("LobbyMovingB");
        }
        @SuppressWarnings("unchecked") <T> T service(String name) {
            try { var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true); return (T) ((Map<?, ?>) field.get(null)).get(server); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void bind() {
            session = service("SESSIONS"); profiles = service("PROFILES");
            try { var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true); field.set(session, (MonotonicClock) clock::get); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) {
                lastStage = stage; stageStarted = server.getTickCount();
                System.out.println("Lobby foundation stage: " + stage);
            }
            if (!condition && server.getTickCount() - stageStarted > 5000) throw new IllegalStateException("Lobby stage timed out: " + stage
                    + "; " + RoundRuntime.status(server) + "; " + RoundRuntime.snapshot(server).orElseThrow().participants());
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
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
        final class Peer {
            final GameProfile profile;
            final TestClient client;
            ServerPlayer player;
            int observedFrom;
            Peer(String name) {
                profile = new GameProfile(UUID.randomUUID(), name,
                        new PropertyMap(ImmutableMultimap.of("textures", new Property("textures", "original-texture-" + name))));
                client = new TestClient(server, profile);
            }
            void login(GameTestSequence sequence) {
                sequence.thenExecute(client::beginLogin)
                        .thenWaitUntil(() -> await(client.finishLogin(), "Native login data loaded"))
                        .thenExecute(() -> {
                            player = client.player(); client.acknowledge();
                            test.assertTrue(PlayerProfiles.isLocked(player), "Native login begins in quarantine");
                            assertFrozen();
                        }).thenWaitUntil(() -> await(PlayerProfiles.canMoveInLobby(player), "Profile verification opens lobby movement"));
            }
            void assertFrozen() {
                var position = player.position();
                client.move(new Vec3(.4, 0, 0), 40, 0, true);
                test.assertTrue(player.position().distanceToSqr(position) < .000001 && !PlayerProfiles.canMoveInLobby(player), "Pending or failed profiles cannot move");
                client.acknowledge();
                if (rules != null) {
                    player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                            new BlockHitResult(Vec3.atCenterOf(rules), Direction.UP, rules, false), 80));
                    test.assertFalse(ButtonMenu.isMenu(player), "Quarantined profile cannot open a registered facility");
                }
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
            void disconnect() {
                client.disconnect(Component.literal("大厅原生重连回归")); player = client.player();
            }
        }
    }
}
