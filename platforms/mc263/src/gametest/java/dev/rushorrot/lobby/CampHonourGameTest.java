package dev.rushorrot.lobby;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.record.HonourRoll;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.monster.MonsterGacha;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestProperties;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The winners' camp honours (issue #130) on the production lifecycle: native logins, the real assembly circle and a
 * real hardcore round. Only the honour roll itself is scripted ({@link CampHonourRoll#useSource}); settling real
 * winners into the records would take whole rounds with a dragon kill.
 *
 * <p>A past winner wears the elytra and glides; the champion and record holders also fire rockets that never run out,
 * in a new colour each time. Nothing about them hurts in camp, gliding never readies anyone, flying off the build
 * brings the glider back still, and no path out of camp (capture, observation, a round) keeps them. A winner who comes
 * back to camp as a monster has them again, the elytra standing in for the vault chest piece the next sortie wears.
 */
public final class CampHonourGameTest {
    @GameTest(maxTicks = 40000)
    public void honoursFollowTheRollAndNeverLeaveTheCampHumanBody(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_HONOUR)) { test.succeed(); return; }
        var f = new Fixture(test);
        TestTeardown.atEnd(test, f::close);
        test.onEachTick(() -> { if (f.clock != null) f.clock.accumulateAndGet(System.nanoTime(), Math::max); });
        var refs = new Object() { FireworkRocketEntity rocket; float health; int sync, packets; ServerPlayer dead; ArmorStand stand; };
        // A champion who has won twice, a past winner, and someone who has never won.
        var first = new HonourRoll(Map.of(f.a.id(), 2L, f.b.id(), 1L), Optional.of(new HonourRoll.Crown(f.a.id(), UUID.randomUUID())), Set.of());
        // The past winner takes the title; a newcomer holds the fastest clear; the old champion keeps only the wins.
        var second = new HonourRoll(Map.of(f.a.id(), 2L, f.b.id(), 2L, f.c.id(), 1L), Optional.of(new HonourRoll.Crown(f.b.id(), UUID.randomUUID())), Set.of(f.c.id()));
        var sequence = test.startSequence()
                .thenWaitUntil(() -> f.await(RoundRuntime.sessionState(f.server).filter(s -> s == RoundSession.State.OPEN).isPresent()
                        && LobbyWorld.open(f.server).ready(), "Runtime bootstrap"))
                .thenExecute(f::bind);
        for (var peer : f.peers) peer.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle()
                        && f.peers.stream().allMatch(peer -> PlayerProfiles.canMoveInLobby(peer.player())), "Camp ready"))
                .thenExecute(() -> {
                    for (var peer : f.peers) test.assertFalse(f.holdsAny(peer.player()), "Nobody carries honours before the roll is read");
                    f.b.player().setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                    f.roll(first);
                })
                .thenWaitUntil(() -> f.await(f.honours().current().equals(first)
                        && CampHonours.isElytra(f.b.player().getItemBySlot(EquipmentSlot.CHEST)), "First roll read and worn"))
                .thenExecute(() -> {
                    test.assertTrue(f.honours().version() > 0, "A changed roll bumps its version");
                    var a = f.a.player();
                    test.assertTrue(CampHonours.isElytra(a.getItemBySlot(EquipmentSlot.CHEST)), "The champion wears the elytra");
                    test.assertTrue(CampHonours.isRocket(a.getOffhandItem()) && a.getOffhandItem().getCount() == 1,
                            "The champion holds one rocket in the off hand");
                    test.assertFalse(a.getItemBySlot(EquipmentSlot.CHEST).isDamageableItem(), "The elytra never wears out");
                    var b = f.b.player();
                    test.assertValueEqual(f.rockets(b), 0, "A past winner has no rocket");
                    test.assertTrue(b.getInventory().contains(stack -> stack.is(Items.IRON_CHESTPLATE)),
                            "The past winner's own chest piece moved into the backpack, not overwritten");
                    test.assertFalse(f.holdsAny(f.c.player()), "Who never won carries nothing");
                    test.assertTrue(PlayerProfiles.campHumanBody(a) && PlayerProfiles.campHumanBody(f.c.player()), "Camp humans");

                    // Gliding: the honour elytra lets a sealed camp body take off, nobody else.
                    f.glide(f.a);
                    test.assertTrue(f.a.player().isFallFlying(), "A winner glides");
                    f.glide(f.c);
                    test.assertFalse(f.c.player().isFallFlying(), "Without the elytra nobody glides");

                    // A rocket while gliding boosts natively; the hand is never left empty and the colour changes.
                    var before = f.colour(a.getOffhandItem());
                    a.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.OFF_HAND, 0, a.getYRot(), a.getXRot()));
                    test.assertTrue(CampHonours.isRocket(a.getOffhandItem()) && a.getOffhandItem().getCount() == 1, "Refilled at once");
                    test.assertFalse(f.colour(a.getOffhandItem()) == before, "In the next colour");
                    refs.rocket = f.rocketsOf(a).stream().filter(CampHonours::attached).findFirst().orElse(null);
                    test.assertTrue(refs.rocket != null, "The boost rides the glider");
                    // Brushing a block does not stop it: the protection that removes camp projectiles lets it ride on.
                    f.hit(refs.rocket, new BlockHitResult(a.position(), Direction.UP, a.blockPosition().below(), false));
                    refs.rocket.setPos(refs.rocket.position());
                    test.assertFalse(refs.rocket.isRemoved(), "A riding rocket is never removed by a hit or a move in camp");
                    a.stopFallFlying();
                    CampHonours.discardRockets(a);
                    test.assertTrue(refs.rocket.isRemoved(), "Its rockets go with whoever is brought down");
                    f.place(f.a, Landing.CENTRAL);
                    f.place(f.c, Landing.CENTRAL);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    // Standing, a click on the floor launches a free rocket from the clicked face, as the native item does.
                    var a = f.a.player();
                    var floor = a.blockPosition().below();
                    var before = f.colour(a.getOffhandItem());
                    a.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.OFF_HAND,
                            new BlockHitResult(Vec3.atCenterOf(floor).add(0, .5, 0), Direction.UP, floor, false), 0));
                    var free = f.rocketsOf(a).stream().filter(rocket -> !CampHonours.attached(rocket)).toList();
                    test.assertValueEqual(free.size(), 1, "One rocket goes up from the floor");
                    test.assertTrue(free.getFirst().position().y > floor.getY() + 1, "From the clicked face: " + free.getFirst().position());
                    test.assertTrue(CampHonours.isRocket(a.getOffhandItem()) && f.colour(a.getOffhandItem()) != before, "Refilled anew");

                    // A blast beside the champion and a bystander hurts neither; nor does flying into a wall.
                    var b = f.b.player();
                    b.teleportTo(f.level(), a.getX() + 1, a.getY(), a.getZ(), Set.of(), 0, 0, true);
                    f.b.client.acknowledge();
                    refs.health = a.getHealth() + b.getHealth();
                    // A lobby pack's decorative armour stand: its own hurtServer breaks outright on explosion damage.
                    refs.stand = new ArmorStand(f.level(), a.getX(), a.getY(), a.getZ() + 1);
                    // Held in place beside the champion: the landing's edge may be void, and a fall would remove it anyway.
                    refs.stand.setNoGravity(true);
                    f.level().addFreshEntity(refs.stand);
                    refs.rocket = new FireworkRocketEntity(f.level(), CampHonours.rocket(DyeColor.RED), a);
                    f.level().addFreshEntity(refs.rocket);
                    test.assertFalse(a.hurtServer(f.level(), a.damageSources().flyIntoWall(), 5), "Flying into a wall does not hurt");
                    test.assertFalse(a.hurtServer(f.level(), a.damageSources().fall(), 5), "Nor does landing hard");
                })
                .thenWaitUntil(() -> f.await(refs.rocket.isRemoved(), "The rocket bursts at the end of its flight"))
                .thenExecute(() -> {
                    test.assertTrue(f.a.player().getHealth() + f.b.player().getHealth() >= refs.health, "Nobody was hurt by the blast");
                    test.assertFalse(refs.stand.isRemoved(), "Nor is the camp's armour stand broken: " + refs.stand.getRemovalReason());
                    refs.stand.discard();

                    // capture() never seals an honour: it takes them off the live body, which gets them back next tick.
                    var tag = f.capture(f.a.player());
                    test.assertFalse(tag.toString().contains("ror_honour"), "No honour in a sealed body");
                    test.assertFalse(f.holdsAny(f.a.player()), "Taken off the body itself");
                })
                .thenIdle(1)
                .thenExecute(() -> {
                    test.assertTrue(CampHonours.isElytra(f.a.player().getItemBySlot(EquipmentSlot.CHEST))
                            && f.rockets(f.a.player()) == 1, "A camp body gets them back");
                    // Riding a camera is no camp human body.
                    test.assertTrue(PlayerProfiles.beginObservation(f.b.player()), "The past winner observes");
                    test.assertFalse(f.holdsAny(f.b.player()), "Observing strips the honours");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    test.assertFalse(f.holdsAny(f.b.player()), "And they stay off while observing");
                    var b = f.b.player();
                    if (PlayerProfiles.observing(b)) f.profiles.endObservation(b, f.level(), b.position(), 0, 0, Landing.CENTRAL);
                    // The champion is replaced: the rockets move to the new champion and the record holder.
                    f.roll(second);
                })
                .thenWaitUntil(() -> f.await(f.honours().current().equals(second) && f.rockets(f.b.player()) == 1
                        && f.rockets(f.c.player()) == 1 && f.idle(), "Second roll read"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.rockets(f.a.player()), 0, "The old champion loses the rockets");
                    test.assertTrue(CampHonours.isElytra(f.a.player().getItemBySlot(EquipmentSlot.CHEST)), "And keeps the elytra");
                    test.assertTrue(CampHonours.isElytra(f.c.player().getItemBySlot(EquipmentSlot.CHEST)), "The record holder wears one");

                    // Gliding over the assembly circle is passing through it. The session was idle before (a write
                    // still in flight from an earlier step, slow under load, is not the glider's doing).
                    f.place(f.a, Landing.RESTORE_READY);
                    f.glide(f.a);
                    test.assertTrue(f.a.player().isFallFlying(), "Gliding inside the circle");
                    HumanEntry.tick(f.server);
                    test.assertTrue(f.idle() && !f.ready(f.a), "A glider passing over prepares nobody (idle " + f.idle() + ", ready " + f.ready(f.a) + "): " + RoundRuntime.status(f.server));
                    f.a.player().stopFallFlying();
                    f.place(f.a, Landing.CENTRAL);
                    f.place(f.b, Landing.RESTORE_READY);
                })
                .thenWaitUntil(() -> f.await(f.ready(f.b) && f.idle(), "The new champion prepares on foot"))
                .thenExecute(() -> {
                    f.glide(f.b);
                    test.assertTrue(f.b.player().isFallFlying(), "Taking off inside the circle");
                    HumanEntry.tick(f.server);
                    test.assertTrue(f.session.mutationPending(), "Taking off is leaving the circle: the readiness is withdrawn");
                    f.b.player().stopFallFlying();
                    f.place(f.b, Landing.CENTRAL);
                })
                .thenWaitUntil(() -> f.await(!f.ready(f.b) && f.idle(), "Readiness withdrawn"));
        // Flying off the build's side, then over its top: back to the central landing, no longer gliding, standing still.
        for (var high : List.of(false, true)) {
            sequence.thenExecute(() -> {
                        var bounds = LobbyWorld.open(f.server).plan().bounds();
                        var centre = f.central();
                        var a = f.a.player();
                        refs.packets = f.a.client.packets().size();
                        double x = high ? centre.x : bounds.max().x() + 1 + LobbyWorld.FLIGHT_MARGIN + 4;
                        double y = high ? bounds.max().y() + 1 + LobbyWorld.FLIGHT_MARGIN + 4 : centre.y + 4;
                        a.teleportTo(f.level(), x, y, centre.z, Set.of(), 0, 0, true);
                        f.glide(f.a);
                        test.assertTrue(f.a.player().isFallFlying(), "Gliding off the build");
                        f.a.player().setDeltaMovement(1, 0, 1);
                    })
                    .thenWaitUntil(() -> f.await(f.a.player().position().distanceTo(f.central()) < 16, "Brought back from " + (high ? "above" : "the side")))
                    .thenExecute(() -> {
                        var a = f.a.player();
                        test.assertFalse(a.isFallFlying(), "No longer gliding");
                        var sent = f.a.client.packets().subList(refs.packets, f.a.client.packets().size()).stream()
                                .filter(ClientboundPlayerPositionPacket.class::isInstance).map(ClientboundPlayerPositionPacket.class::cast).toList();
                        test.assertFalse(sent.isEmpty(), "A teleport was sent");
                        var back = sent.getLast();
                        test.assertTrue(back.relatives().isEmpty() && back.change().deltaMovement().equals(Vec3.ZERO),
                                "An absolute teleport that stops the client: " + back);
                        test.assertTrue(a.getDeltaMovement().horizontalDistanceSqr() < 1e-6, "Standing still: " + a.getDeltaMovement());
                    });
        }
        // A real hardcore round: the champion and the record holder enter; the champion dies and becomes a camp monster.
        sequence.thenExecute(() -> { f.place(f.a, Landing.RESTORE_READY); f.place(f.c, Landing.RESTORE_READY); })
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.ready(f.c) && f.idle(), "Both prepare"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && f.idle()
                        && !PlayerProfiles.isLocked(f.a.player()) && !PlayerProfiles.isLocked(f.c.player()), "Both admitted"))
                .thenExecute(() -> {
                    for (var peer : List.of(f.a, f.c)) {
                        test.assertFalse(f.holdsAny(peer.player()), "A round body carries no honour: " + peer.client.name());
                        test.assertFalse(LobbyWorld.isLobby(peer.player().level()), "It stands in the round");
                    }
                    test.assertTrue(f.lobbyRockets().isEmpty(), "No honour rocket is left flying in camp");
                    test.assertTrue(CampHonours.isElytra(f.b.player().getItemBySlot(EquipmentSlot.CHEST)), "The camp keeps its honours");
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    for (var peer : List.of(f.a, f.c)) test.assertFalse(f.holdsAny(peer.player()), "Not given back in the round either");
                    refs.dead = f.a.player();
                    test.assertTrue(refs.dead.hurtServer((ServerLevel) refs.dead.level(), refs.dead.damageSources().genericKill(), Float.MAX_VALUE),
                            "The champion dies in the round");
                })
                .thenWaitUntil(() -> f.await(f.participant(f.a).role() == ParticipantRole.MONSTER_LOBBY && f.a.current() != null
                        && f.a.current() != refs.dead && f.a.current().isAlive() && LobbyWorld.isLobby(f.a.current().level()) && f.idle()
                        && f.profiles.isReady(f.a.id(), f.round()), "The champion's camp monster body"))
                .thenIdle(5)
                .thenExecute(() -> {
                    var monster = f.a.current();
                    test.assertFalse(PlayerProfiles.campHumanBody(monster), "A camp monster is no camp human body");
                    test.assertTrue(PlayerProfiles.campHonourBody(monster), "But it is still in camp, where honours live");
                    test.assertTrue(CampHonours.isElytra(monster.getItemBySlot(EquipmentSlot.CHEST)), "The champion keeps the elytra as a camp monster");
                    int rockets = f.honours().current().honour(f.a.id()).orElseThrow().rockets() ? 1 : 0;
                    test.assertValueEqual(f.rockets(monster), rockets, "And whatever rocket the roll gives it");
                    test.assertTrue(CampHonours.mayGlide(monster), "A camp monster may glide on it");
                });
        // A vault chestplate drawn in the courtyard: the elytra keeps the chest slot, the piece waits in the backpack.
        f.step(sequence, "Choose the zombie", reply -> f.session.requestMonsterRole(f.round().roundId(), f.a.id(),
                f.participant(f.a).lifeSequence(), f.participant(f.a).monsterDeploymentSequence(), MonsterRole.ZOMBIE, reply));
        f.step(sequence, "Grant coins for a trial key", reply -> f.session.adminCoins(f.round().roundId(), f.a.id(),
                f.participant(f.a).lifeSequence(), f.participant(f.a).wallet().coins(),
                f.participant(f.a).wallet().nextPrice(f.round().rules(), ShopOffer.TRIAL_KEY), "gametest", "试炼钥匙", reply));
        f.step(sequence, "Buy a trial key", reply -> f.session.requestShopPurchase(f.round().roundId(), f.a.id(),
                f.participant(f.a).lifeSequence(), f.participant(f.a).monsterDeploymentSequence(), ShopOffer.TRIAL_KEY,
                f.participant(f.a).wallet().nextPrice(f.round().rules(), ShopOffer.TRIAL_KEY), reply));
        f.step(sequence, "Open a vault", reply -> f.session.requestVaultOpen(f.round().roundId(), f.a.id(),
                f.participant(f.a).lifeSequence(), f.participant(f.a).monsterDeploymentSequence(), ShopOffer.TRIAL_KEY,
                MonsterWallet.GearSlot.CHEST, java.util.EnumSet.allOf(MonsterRole.class),
                MonsterGacha.encode(f.server.registryAccess(), new ItemStack(Items.DIAMOND_CHESTPLATE)), reply));
        sequence.thenIdle(5)
                .thenExecute(() -> {
                    var monster = f.a.current();
                    test.assertTrue(CampHonours.isElytra(monster.getItemBySlot(EquipmentSlot.CHEST)), "The elytra keeps the chest slot: "
                            + monster.getItemBySlot(EquipmentSlot.CHEST));
                    test.assertValueEqual(f.count(monster, Items.DIAMOND_CHESTPLATE), 1, "The vault chestplate waits in the backpack");
                    test.assertTrue(f.participant(f.a).wallet().gear().stream().anyMatch(piece -> piece.slot() == MonsterWallet.GearSlot.CHEST),
                            "The wallet still holds the piece the next sortie wears");
                    refs.sync = f.a.client.packets(net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket.class).size()
                            + f.a.client.packets(net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket.class).size();
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    var monster = f.a.current();
                    test.assertTrue(CampHonours.isElytra(monster.getItemBySlot(EquipmentSlot.CHEST)), "Still the elytra");
                    test.assertValueEqual(f.count(monster, Items.DIAMOND_CHESTPLATE), 1, "Still one chestplate");
                    test.assertValueEqual(f.a.client.packets(net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket.class).size()
                            + f.a.client.packets(net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket.class).size(), refs.sync,
                            "The two projections agree: nothing is rebuilt tick after tick");
                })
                .thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final Peer a, b, c;
        final List<Peer> peers;
        RoundSession session;
        PlayerProfiles profiles;
        AtomicLong clock;
        String lastStage = "";
        int stageStarted;

        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("HonourChamp"); b = new Peer("HonourPast"); c = new Peer("HonourNew");
            peers = List.of(a, b, c);
        }

        <T> T service(String name, Class<T> type) {
            try {
                var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true);
                return type.cast(((Map<?, ?>) field.get(null)).get(server));
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }

        /** The production session and profiles, with the session's clock in this test's hands for the countdown. */
        void bind() {
            session = service("SESSIONS", RoundSession.class);
            profiles = service("PROFILES", PlayerProfiles.class);
            clock = new AtomicLong(System.nanoTime());
            try {
                var last = RoundSession.class.getDeclaredField("lastCheckpointNanos"); last.setAccessible(true); last.set(session, clock.get());
                var ef = RoundSession.class.getDeclaredField("engine"); ef.setAccessible(true); var engine = ef.get(session);
                var boundary = dev.rushorrot.core.round.RoundEngine.class.getDeclaredField("boundary"); boundary.setAccessible(true); boundary.set(engine, clock.get());
                var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true); field.set(session, (MonotonicClock) clock::get);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }

        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) { lastStage = stage; stageStarted = server.getTickCount(); System.out.println("Camp honour stage: " + stage); }
            if (!condition && server.getTickCount() - stageStarted > 5000)
                throw new IllegalStateException("Camp honour stage timed out: " + stage + "; " + RoundRuntime.status(server));
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }

        RoundSnapshot round() { return session.snapshot().orElseThrow(); }
        boolean idle() { return !session.mutationPending(); }
        dev.rushorrot.core.round.Participant participant(Peer peer) { return round().participants().get(peer.id()); }
        boolean ready(Peer peer) { var p = participant(peer); return p != null && p.ready(); }
        ServerLevel level() { return LobbyWorld.open(server).holdingLevel(); }
        Vec3 central() { return LobbyWorld.position(LobbyWorld.open(server).landing(Landing.CENTRAL).orElseThrow()); }
        CampHonourRoll honours() { return LobbyInteractions.get(server).orElseThrow().honours(); }
        void roll(HonourRoll roll) { honours().useSource(() -> CompletableFuture.completedFuture(roll)); }
        void place(Peer peer, Landing landing) { profiles.placeInLobby(peer.player(), landing); peer.client.acknowledge(); }

        /** Reports the body airborne, as a jumping client does, then asks to glide as the native client does. */
        void glide(Peer peer) {
            peer.client.move(Vec3.ZERO, peer.player().getYRot(), 0, false);
            var player = peer.player();
            player.connection.handlePlayerCommand(new ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
        }

        /** Every place an honour could hide on a body. */
        int count(ServerPlayer player, net.minecraft.world.item.Item item) {
            int found = 0;
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) if (player.getInventory().getItem(slot).is(item)) found++;
            return found;
        }

        void step(GameTestSequence sequence, String what, java.util.function.Consumer<java.util.function.Consumer<RoundSession.Reply>> request) {
            var done = new java.util.concurrent.atomic.AtomicReference<RoundSession.Reply>();
            sequence.thenWaitUntil(() -> await(idle(), "Settled before: " + what))
                    .thenExecute(() -> request.accept(done::set))
                    .thenWaitUntil(() -> await(done.get() != null && idle(), "Answered: " + what))
                    .thenExecute(() -> test.assertTrue(done.get().success(), what + ": " + done.get().message()));
        }

        boolean holdsAny(ServerPlayer player) {
            var stacks = new ArrayList<ItemStack>();
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) stacks.add(player.getInventory().getItem(slot));
            stacks.add(player.containerMenu.getCarried());
            stacks.add(player.inventoryMenu.getCarried());
            for (int slot = 0; slot < player.inventoryMenu.getCraftSlots().getContainerSize(); slot++) stacks.add(player.inventoryMenu.getCraftSlots().getItem(slot));
            for (int slot = 0; slot < player.getEnderChestInventory().getContainerSize(); slot++) stacks.add(player.getEnderChestInventory().getItem(slot));
            return stacks.stream().anyMatch(CampHonours::is);
        }
        int rockets(ServerPlayer player) {
            int count = 0;
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++)
                if (CampHonours.isRocket(player.getInventory().getItem(slot))) count += player.getInventory().getItem(slot).getCount();
            return count;
        }
        int colour(ItemStack rocket) {
            return rocket.get(DataComponents.FIREWORKS).explosions().getFirst().colors().getInt(0);
        }
        List<FireworkRocketEntity> lobbyRockets() {
            return new ArrayList<>(level().getEntities(EntityTypeTest.forClass(FireworkRocketEntity.class), CampHonours::campRocket));
        }
        List<FireworkRocketEntity> rocketsOf(ServerPlayer owner) {
            return lobbyRockets().stream().filter(rocket -> rocket.getOwner() == owner).toList();
        }
        void hit(Projectile projectile, HitResult hit) {
            try {
                var method = Projectile.class.getDeclaredMethod("hitTargetOrDeflectSelf", HitResult.class);
                method.setAccessible(true);
                method.invoke(projectile, hit);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        CompoundTag capture(ServerPlayer player) {
            try {
                var method = PlayerProfiles.class.getDeclaredMethod("capture", ServerPlayer.class, boolean.class);
                method.setAccessible(true);
                return (CompoundTag) method.invoke(null, player, false);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }

        void close() {
            LobbyInteractions.get(server).ifPresent(router -> router.honours().useSource(null));
            peers.forEach(peer -> peer.client.close());
        }

        final class Peer {
            final TestClient client;
            Peer(String name) { client = new TestClient(server, new GameProfile(UUID.randomUUID(), name)); }
            UUID id() { return client.id(); }
            /** The body this client controls now, a native respawn's replacement included. */
            ServerPlayer player() { return client.player(); }
            ServerPlayer current() { return server.getPlayerList().getPlayer(id()); }
            void login(GameTestSequence sequence) {
                sequence.thenExecute(client::beginLogin)
                        .thenWaitUntil(() -> await(client.finishLogin(), "Native login: " + client.name()))
                        .thenExecute(client::acknowledge);
            }
        }
    }
}
