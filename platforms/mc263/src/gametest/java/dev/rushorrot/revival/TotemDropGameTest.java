package dev.rushorrot.revival;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.config.GameMode;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.TestArenas;
import dev.rushorrot.gametest.TestClients;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.revival.TotemProjection.Decision;
import dev.rushorrot.revival.TotemProjection.Identity;
import dev.rushorrot.revival.TotemProjection.State;
import dev.rushorrot.round.RoundSession;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.minecart.MinecartHopper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.TeamColor;

/**
 * Revival totems dropped by a human's death or forced out of a human's hand (docs/plan/复生图腾掉落.md, 1.1 to 1.3, 1.5,
 * 1.8, 2.3, 2.4) on real fixture players outside the competition runtime: the round runtime is scripted through {@link TotemDrops.Access}, its commits replayed
 * through {@link TotemDrops#onCommitted} as {@code RoundRuntime} does. One sequence, because {@link TotemDrops} is
 * configured per server and its patrol sweeps every loaded world. {@code -ProrTotemDrops=true} runs it alone.
 */
public final class TotemDropGameTest {
    /** {@code ItemEntity.INFINITE_LIFETIME}, the age {@code setUnlimitedLifetime} fixes. */
    private static final int UNLIMITED_LIFETIME = -32768;

    @GameTest(maxTicks = 1200)
    public void droppedTotemsSpawnRegisterAnnounceAndAreTakenOnlyThroughTheRegistry(GameTestHelper test) {
        if (RushOrRotProperties.competitionEnabled()) { test.succeed(); return; }
        var f = new Fixture(test);
        TestTeardown.atEnd(test, f::close);
        var s = new Script(f.server);
        var killer = f.client("K"); var victim = f.client("V"); var second = f.client("X");
        var human = f.client("H"); var camp = f.client("M"); var deployed = f.client("D");
        var withdrawn = f.client("W"); var outsider = f.client("N");
        UUID offline = UUID.randomUUID();
        for (var c : List.of(killer, victim, second, human)) s.put(c.id(), c.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0, true);
        s.put(camp.id(), camp.name(), ParticipantRole.MONSTER_LOBBY, 1, 0, 0, true);
        s.put(deployed.id(), deployed.name(), ParticipantRole.MONSTER_DEPLOYED, 1, 0, 1, true);
        s.put(withdrawn.id(), withdrawn.name(), ParticipantRole.WITHDRAWN, 1, 0, 0, true);
        s.put(offline, "Offline", ParticipantRole.HUMAN_ACTIVE, 1, 0, 0, false);
        s.collectors.addAll(List.of(killer.id(), human.id()));
        TotemDrops.configure(f.server, s);
        TestTeardown.atEnd(test, () -> TotemDrops.unconfigure(f.server));
        victim.move(f.base.offset(0, 0, 4)); second.move(f.base.offset(3, 0, 4));
        var refs = new Object() { ItemEntity vetoed, first, other, reload, traveller, returning, kept; UUID firstToken, otherToken, reloadToken; };

        test.startSequence().thenWaitUntil(f::awaitArena).thenExecute(() -> {
            TotemDrops.tick(f.server);
            for (var c : f.clients) test.assertTrue(c.team(p -> p.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.ADD
                    && p.getParameters().flatMap(ClientboundSetPlayerTeamPacket.Parameters::color).equals(Optional.of(TeamColor.GOLD))),
                    "Everyone online receives the packet-only gold team: " + c.name());
            test.assertTrue(f.server.getScoreboard().getPlayerTeam(TotemDrops.TEAM) == null, "The server scoreboard is never written");

            // Deaths that drop nothing in the world: a monster's kill (it is paid), normal mode. A monster's kill still
            // prepares its drop, held unspawned: the engine judges again on commit (issue #113).
            var round = s.snapshot();
            var monsterKill = Optional.of(new CombatOrigin(s.roundId, UUID.randomUUID(),
                    new CombatActor(deployed.id(), ParticipantRole.MONSTER_DEPLOYED, 1, 1), AttackKind.CREEPER, Optional.empty(), List.of()));
            var paid = prepare(victim.player, round, monsterKill);
            test.assertTrue(paid.isPresent(), "A monster's kill prepares a drop too");
            TotemDrops.captured(victim.player, s.roundId, paid.get(), true);
            test.assertTrue(f.drops(paid.get()).isEmpty(), "Held: nothing lies at the body while the monster is to be paid");
            s.commit(() -> s.put(victim.id(), victim.name(), ParticipantRole.MONSTER_LOBBY, 1, 0, 0, true));
            TotemDrops.patrol(f.server);
            test.assertTrue(f.drops(paid.get()).isEmpty(), "The monster was paid on commit: nothing ever lies there");
            s.put(victim.id(), victim.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0, true);
            // Issue #113: the monster revived at the altar before the death committed, so the engine dropped it after all.
            for (var c : f.clients) c.chat().clear();
            var revived = prepare(victim.player, s.snapshot(), monsterKill).orElseThrow();
            var prepared = TotemDrops.place(victim.player);
            TotemDrops.captured(victim.player, s.roundId, revived, true);
            test.assertTrue(f.drops(revived).isEmpty(), "Held until the commit decides");
            s.commit(() -> s.put(deployed.id(), deployed.name(), ParticipantRole.HUMAN_ACTIVE, 2, 0, 1, true));
            test.assertTrue(f.drops(revived).isEmpty(), "Still held while its death has not committed");
            s.commit(() -> {
                s.put(victim.id(), victim.name(), ParticipantRole.MONSTER_LOBBY, 1, 0, 0, true);
                s.registry.put(revived, new LooseTotem(victim.id(), 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), s.challenge,
                        TotemDrops.corePlace(prepared)));
            });
            var heldDrop = only(test, f.drops(revived), "The commit dropped it: it lies where it was prepared");
            test.assertTrue(heldDrop.position().distanceTo(prepared.at()) < .01 && heldDrop.hasGlowingTag() && heldDrop.isInvulnerable(),
                    "At the prepared place, a floor totem like any other");
            test.assertTrue(human.team(p -> p.getPlayerAction() == ClientboundSetPlayerTeamPacket.Action.ADD
                    && p.getPlayers().contains(heldDrop.getStringUUID())), "Its UUID joins the gold team");
            String heldLine = Notices.format(TotemDrops.unclaimedLine(f.server, victim.name(), TotemDrops.corePlace(prepared), s.rules)).getString();
            test.assertValueEqual(human.chat(), List.of(heldLine), "Announced as an unclaimed drop");
            TotemDrops.patrol(f.server);
            test.assertFalse(heldDrop.isRemoved(), "The patrol keeps it, registered");
            s.registry.remove(revived);
            TotemDrops.patrol(f.server);
            test.assertTrue(heldDrop.isRemoved(), "Cleared for the steps below");
            s.put(deployed.id(), deployed.name(), ParticipantRole.MONSTER_DEPLOYED, 1, 0, 1, true);
            // The same, its batch committed inside the capture: the capture spawns it at once.
            s.put(victim.id(), victim.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0, true);
            var inside = prepare(victim.player, s.snapshot(), monsterKill).orElseThrow();
            var insidePlace = TotemDrops.place(victim.player);
            s.commit(() -> {
                s.put(victim.id(), victim.name(), ParticipantRole.MONSTER_LOBBY, 1, 0, 0, true);
                s.registry.put(inside, new LooseTotem(victim.id(), 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), s.challenge,
                        TotemDrops.corePlace(insidePlace)));
            });
            TotemDrops.captured(victim.player, s.roundId, inside, true);
            only(test, f.drops(inside), "Committed inside the capture, registered: spawned by the capture, once");
            // A save the monster forced out, held while in flight, then registered by its commit.
            s.put(victim.id(), victim.name(), ParticipantRole.HUMAN_ACTIVE, 1, 1, 0, true);
            var heldSave = prepareSave(victim.player, monsterKill).orElseThrow();
            s.inFlight.add(heldSave);
            TotemDrops.captured(victim.player, s.roundId, heldSave, true);
            test.assertTrue(f.drops(heldSave).isEmpty(), "A save judged a monster's is held too");
            s.commit(() -> {});
            test.assertTrue(f.drops(heldSave).isEmpty(), "Held while its save is in flight");
            s.commit(() -> {
                s.inFlight.remove(heldSave);
                s.registry.put(heldSave, new LooseTotem(victim.id(), 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), s.challenge,
                        TotemDrops.corePlace(TotemDrops.place(victim.player))));
            });
            only(test, f.drops(heldSave), "Its save registered it: spawned");
            // Normal shutdown drains the last commits without listeners: held drops are spawned before the worlds save.
            var atStop = prepare(victim.player, s.snapshot(), monsterKill).orElseThrow();
            TotemDrops.captured(victim.player, s.roundId, atStop, true);
            test.assertTrue(f.drops(atStop).isEmpty(), "Held before the stop");
            TotemDrops.prepareStop(f.server);
            var stopped = only(test, f.drops(atStop), "Spawned for the world save");
            TotemDrops.patrol(f.server);
            test.assertFalse(stopped.isRemoved(), "Pending like any drop while its death has not committed");
            s.commit(() -> s.put(victim.id(), victim.name(), ParticipantRole.MONSTER_LOBBY, 1, 0, 0, true));
            test.assertTrue(stopped.isRemoved(), "Paid to the monster after all: removed");
            for (var token : List.of(inside, heldSave)) s.registry.remove(token);
            TotemDrops.patrol(f.server);
            test.assertTrue(f.drops(inside).isEmpty() && f.drops(heldSave).isEmpty(), "Cleared for the steps below");
            for (var c : f.clients) c.chat().clear();
            s.put(victim.id(), victim.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0, true);
            s.rules = RulesConfig.defaults().withMode(GameMode.NORMAL);
            test.assertTrue(prepare(victim.player, s.snapshot(), s.melee(killer.id())).isEmpty(), "Normal mode drops nothing");
            s.rules = RulesConfig.defaults();
            // A suicide and a death without credit release an unclaimed totem (守恒 1.1).
            for (var credit : List.of(s.melee(victim.id()), Optional.<CombatOrigin>empty())) {
                var token = prepare(victim.player, s.snapshot(), credit);
                test.assertTrue(token.isPresent(), "Every ended human life releases one: " + credit);
                TotemDrops.captured(victim.player, s.roundId, token.get(), false);
            }
            // Below the world: where the fall began, on the nearest standing ground; with no recorded fall, the arrival point.
            victim.move(new Vec3(f.base.getX() + .5, f.level.getMinY() - 10, f.base.getZ() + 4.5));
            fallStart(victim.player, null);
            var voidToken = prepare(victim.player, s.snapshot(), s.melee(killer.id()));
            test.assertTrue(voidToken.isPresent(), "A death in the void drops too");
            TotemDrops.captured(victim.player, s.roundId, voidToken.get(), false);
            var arrival = TotemDrops.place(victim.player);
            test.assertTrue(arrival.level() == f.level.getServer().getLevel(f.level.getRespawnData().dimension())
                    && arrival.at().equals(Vec3.atBottomCenterOf(f.level.getRespawnData().pos())), "No recorded fall: the arrival point");
            fallStart(victim.player, new Vec3(f.base.getX() + 13.2, f.base.getY() - .2, f.base.getZ() + .5));
            var edge = TotemDrops.place(victim.player);
            test.assertTrue(edge.level() == f.level && edge.at().y == f.base.getY()
                    && edge.at().distanceTo(new Vec3(f.base.getX() + 12.5, f.base.getY(), f.base.getZ() + .5)) < 1.5,
                    "Knocked off the edge: back on the edge it fell from, " + edge.at());
            // In mid-air over the void (shot off the End island): the fall's start too; over standing ground: the body.
            var open = f.base.offset(20, 0, 0);
            for (int y = open.getY() + 8; y >= f.level.getMinY(); y--) {
                f.level.setBlock(new BlockPos(open.getX(), y, open.getZ()), Blocks.AIR.defaultBlockState(), 2);
            }
            victim.move(Vec3.atBottomCenterOf(open.above(4)));
            fallStart(victim.player, new Vec3(f.base.getX() + 13.2, f.base.getY() - .2, f.base.getZ() + .5));
            var air = TotemDrops.place(victim.player);
            test.assertTrue(air.level() == f.level && air.at().y == f.base.getY()
                    && air.at().distanceTo(new Vec3(f.base.getX() + 12.5, f.base.getY(), f.base.getZ() + .5)) < 1.5,
                    "Dead in mid-air over the void: on the edge it fell from, " + air.at());
            victim.move(f.base.offset(0, 4, 4));
            fallStart(victim.player, new Vec3(f.base.getX() + 13.2, f.base.getY() - .2, f.base.getZ() + .5));
            var aloft = TotemDrops.place(victim.player);
            test.assertTrue(aloft.at().distanceTo(new Vec3(victim.player.getX(), victim.player.getEyeY() - .3, victim.player.getZ())) < .01,
                    "Dead in mid-air over standing ground: at the body");
            fallStart(victim.player, null);
            victim.move(f.base.offset(0, 0, 4));

            // A death the session did not capture drops nothing either.
            var refused = prepare(victim.player, s.snapshot(), s.melee(killer.id())).orElseThrow();
            TotemDrops.captured(victim.player, s.roundId, refused, false);
            test.assertTrue(f.drops(refused).isEmpty(), "An uncaptured death spawns no totem");

            // A captured death drops one at the body, pending until its batch commits.
            var vetoed = prepare(victim.player, s.snapshot(), s.melee(killer.id())).orElseThrow();
            TotemDrops.captured(victim.player, s.roundId, vetoed, true);
            refs.vetoed = only(test, f.drops(vetoed), "The captured death drops exactly one totem");
            var item = refs.vetoed;
            test.assertTrue(item.position().distanceTo(victim.player.position()) < 2, "It lies where the victim fell");
            var stack = item.getItem();
            test.assertTrue(RevivalTotems.is(stack) && stack.is(Items.TOTEM_OF_UNDYING) && stack.getCount() == 1, "One revival totem");
            test.assertValueEqual(stack.getHoverName().getString(), "复生图腾", "The held item's gold name");
            test.assertFalse(stack.has(DataComponents.DEATH_PROTECTION), "Never a native death guard");
            test.assertTrue(Boolean.TRUE.equals(stack.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)), "The held item's glint");
            test.assertValueEqual(stack.get(DataComponents.LORE).lines().stream().map(Component::getString).toList(), RevivalTotems.DROP_USAGE,
                    "Its own description");
            test.assertTrue(RevivalTotems.identity(stack).isEmpty() && RevivalTotems.dropToken(stack).equals(Optional.of(vetoed)),
                    "Known by its token, never mistaken for a projected copy");
            test.assertTrue(stack.get(DataComponents.DAMAGE_RESISTANT).isResistantTo(f.level.damageSources().lava()), "Fireproof");
            test.assertTrue(item.isInvulnerable() && item.hasPickUpDelay() && item.hasGlowingTag() && item.isCustomNameVisible()
                    && "复生图腾".equals(item.getCustomName().getString()), "Invulnerable, never natively picked up, glowing, named");
            test.assertValueEqual(item.getAge(), UNLIMITED_LIFETIME, "It never despawns on its own");
            test.assertTrue(human.team(p -> p.getPlayerAction() == ClientboundSetPlayerTeamPacket.Action.ADD
                    && p.getPlayers().contains(item.getStringUUID())), "Its UUID joins the gold team for everyone");

            // Pending: touching does nothing and the patrol leaves it alone.
            item.playerTouch(human.player);
            test.assertValueEqual(s.requests, 0, "A pending totem cannot be taken");
            TotemDrops.patrol(f.server);
            test.assertFalse(item.isRemoved(), "The patrol keeps a pending totem");

            // Its batch commits without registering it (vetoed on commit): removed, and nobody is told.
            s.commit(() -> s.put(victim.id(), victim.name(), ParticipantRole.MONSTER_LOBBY, 1, 0, 0, true));
            test.assertTrue(item.isRemoved(), "An unregistered drop is removed when its death commits");
            for (var c : f.clients) test.assertValueEqual(c.bars.size(), 0, "Nothing is announced for an unregistered drop: " + c.name());

            // Two humans fall in one batch, both registered: everyone else still playing is told once.
            s.put(victim.id(), victim.name(), ParticipantRole.HUMAN_ACTIVE, 2, 0, 0, true);
            var round2 = s.snapshot();
            refs.firstToken = prepare(victim.player, round2, s.melee(killer.id())).orElseThrow();
            refs.otherToken = prepare(second.player, round2, s.melee(killer.id())).orElseThrow();
            TotemDrops.captured(victim.player, s.roundId, refs.firstToken, true);
            TotemDrops.captured(second.player, s.roundId, refs.otherToken, true);
            refs.first = only(test, f.drops(refs.firstToken), "First drop");
            refs.other = only(test, f.drops(refs.otherToken), "Second drop");
            s.commit(() -> {
                s.put(victim.id(), victim.name(), ParticipantRole.MONSTER_LOBBY, 2, 0, 0, true);
                s.put(second.id(), second.name(), ParticipantRole.MONSTER_LOBBY, 1, 0, 0, true);
                s.register(refs.firstToken, victim.id(), 2, killer.id(), lying(refs.first));
                s.register(refs.otherToken, second.id(), 1, killer.id(), lying(refs.other));
            });
            test.assertTrue(!refs.first.isRemoved() && !refs.other.isRemoved(), "Registered drops stay");
            String both = victim.name() + " 等 2 人被人类击杀，掉落了复生图腾";
            for (var c : List.of(human, camp, deployed)) test.assertValueEqual(c.bars, List.of(both), "Told once: " + c.name());
            for (var c : List.of(killer, victim, second, withdrawn, outsider))
                test.assertValueEqual(c.bars.size(), 0, "Killer, victims, those out of the round and outsiders are not told: " + c.name());

            // Too young: nobody takes it before two seconds of race time since its registration, however old the entity.
            refs.first.playerTouch(human.player);
            test.assertValueEqual(s.requests, 0, "A fresh drop waits its pickup delay");
            s.challenge += TotemDrops.PICKUP_DELAY_NANOS - 1;
            refs.first.playerTouch(human.player);
            test.assertValueEqual(s.requests, 0, "The delay is race time since registration");
            s.challenge += 1;
        }).thenIdle(1).thenExecute(() -> {
            // A camp monster cannot take it; a human whose inventory is full and holds no totem cannot either.
            refs.first.playerTouch(camp.player);
            test.assertValueEqual(s.requests, 0, "A camp monster cannot take it");
            var inventory = human.player.getInventory();
            for (int i = 0; i < inventory.getNonEquipmentItems().size(); i++) inventory.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
            s.put(human.id(), human.name(), ParticipantRole.HUMAN_ACTIVE, 1, 3, 0, true);
            refs.first.playerTouch(human.player);
            test.assertValueEqual(s.requests, 0, "No room and no stack to join: not taken, like vanilla");
            s.put(human.id(), human.name(), ParticipantRole.HUMAN_ACTIVE, 1, 99, 0, true);
            s.defer = true;
            refs.first.playerTouch(human.player);
            test.assertValueEqual(s.requests, 1, "Beyond a full stack the projection needs no new slot");
            refs.first.playerTouch(killer.player);
            test.assertValueEqual(s.requests, 1, "A claimed totem waits for its answer");
            s.answer(false);
            test.assertFalse(refs.first.isRemoved(), "A refused pickup leaves the totem");
            s.defer = false;
            for (int i = 0; i < inventory.getNonEquipmentItems().size(); i++) inventory.setItem(i, ItemStack.EMPTY);
            s.put(human.id(), human.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0, true);

            // A human takes it: one more charge, the totem in the inventory, the entity gone, the first-pickup line.
            refs.first.playerTouch(human.player);
            test.assertValueEqual(s.requests, 2, "The human asks to take it");
            test.assertTrue(refs.first.isRemoved() && f.drops(refs.firstToken).isEmpty(), "The entity goes once committed");
            test.assertValueEqual(s.players.get(human.id()).revivalCharges(), 1, "One more charge");
            test.assertValueEqual(total(human.player), 1, "The inventory holds it");
            test.assertValueEqual(human.bars.getLast(), Notices.format(TotemDrops.PICKUP_TIP).getString(), "The first pickup explains it");
            int told = human.bars.size();
            refs.first.playerTouch(human.player);
            test.assertValueEqual(s.requests, 2, "A taken token is never asked for again");

            // A monster out hunting takes the other one: paid like a kill, no room needed, told by the round runtime.
            refs.other.playerTouch(deployed.player);
            test.assertValueEqual(s.requests, 3, "A hunting monster asks to take it");
            test.assertTrue(refs.other.isRemoved() && f.drops(refs.otherToken).isEmpty(), "Taken by the monster");
            test.assertValueEqual(s.players.get(deployed.id()).revivalCharges(), 1, "The monster gains one charge");
            test.assertValueEqual(deployed.bars.size(), 1, "No human pickup line for a monster (only the earlier announcement)");
            refs.other = f.registered(s, Vec3.atBottomCenterOf(f.base.offset(5, 0, 5)));
            f.registered.removeLast();

            // Hoppers, hopper minecarts, zombies and allays leave it; a lava pool and an explosion do not destroy it.
            var hopperAt = f.base.offset(8, 0, 8);
            f.level.setBlockAndUpdate(hopperAt, Blocks.HOPPER.defaultBlockState());
            f.registered(s, Vec3.atCenterOf(hopperAt).add(0, .7, 0));
            var cart = EntityTypes.HOPPER_MINECART.create(f.level, EntitySpawnReason.COMMAND);
            cart.setPos(f.base.getX() - 7.5, f.base.getY(), f.base.getZ() + 8.5);
            f.level.addFreshEntity(cart);
            f.registered(s, new Vec3(f.base.getX() - 7.5, f.base.getY() + .2, f.base.getZ() + 8.5));
            var zombie = f.mob(EntityTypes.ZOMBIE.create(f.level, EntitySpawnReason.COMMAND), f.base.offset(-8, 0, 0));
            f.registered(s, Vec3.atBottomCenterOf(f.base.offset(-8, 0, 0)));
            var control = f.mob(EntityTypes.ZOMBIE.create(f.level, EntitySpawnReason.COMMAND), f.base.offset(-8, 0, -4));
            var plain = new ItemEntity(f.level, f.base.getX() - 7.5, f.base.getY(), f.base.getZ() - 3.5, new ItemStack(Items.TOTEM_OF_UNDYING));
            plain.setNoPickUpDelay();
            f.level.addFreshEntity(plain);
            var allay = f.mob(EntityTypes.ALLAY.create(f.level, EntitySpawnReason.COMMAND), f.base.offset(-4, 0, -6));
            allay.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            f.registered(s, Vec3.atBottomCenterOf(f.base.offset(-4, 0, -6)));
            var lava = f.base.offset(8, -1, -8);
            f.level.setBlockAndUpdate(lava.below(), Blocks.STONE.defaultBlockState());
            f.level.setBlockAndUpdate(lava, Blocks.LAVA.defaultBlockState());
            f.registered(s, Vec3.atCenterOf(lava));
            var blast = f.registered(s, Vec3.atBottomCenterOf(f.base.offset(10, 0, -2)));
            f.level.explode(null, blast.getX(), blast.getY() + .5, blast.getZ(), 3f, Level.ExplosionInteraction.NONE);
            test.assertFalse(blast.isRemoved(), "An explosion does not destroy it");
            f.keep = List.of(zombie, control, allay, cart);
            test.assertValueEqual(told, human.bars.size(), "No further line on the second touch");
        }).thenIdle(60).thenExecute(() -> {
            test.assertTrue(f.registered.stream().noneMatch(ItemEntity::isRemoved), "Lava, hoppers, minecarts, zombies and allays leave every drop");
            var hopper = (HopperBlockEntity) f.level.getBlockEntity(f.base.offset(8, 0, 8));
            test.assertTrue(hopper.isEmpty() && ((MinecartHopper) f.keep.get(3)).isEmpty(), "Neither hopper took it");
            test.assertTrue(((Mob) f.keep.get(0)).getMainHandItem().isEmpty(), "The zombie did not take it");
            test.assertTrue(((Mob) f.keep.get(1)).getMainHandItem().is(Items.TOTEM_OF_UNDYING), "A zombie does pick up an ordinary stack");
            test.assertTrue(((net.minecraft.world.entity.animal.allay.Allay) f.keep.get(2)).getInventory().isEmpty(), "The allay did not take it");
            test.assertTrue(f.registered.get(3).getY() >= f.base.getY() - 1, "In lava it floats instead of burning");

            // Known by token only: a chunk unload replaces the entity object. This test forces and releases the far chunk
            // itself, since unloading it is what it checks; it lies south of the arena, off the arena band, where no
            // arena's or advance ticket would keep it loaded.
            var far = f.base.offset(0, 0, 2000);
            f.level.setChunkForced(far.getX() >> 4, far.getZ() >> 4, true);
            f.level.setBlockAndUpdate(far.below(), Blocks.STONE.defaultBlockState());
            refs.reload = f.registered(s, Vec3.atBottomCenterOf(far));
            refs.reloadToken = RevivalTotems.dropToken(refs.reload.getItem()).orElseThrow();
            refs.traveller = f.registered(s, Vec3.atBottomCenterOf(f.base.offset(-2, 0, 8)));
            f.level.setChunkForced(far.getX() >> 4, far.getZ() >> 4, false);
        }).thenWaitUntil(() -> require(refs.reload.isRemoved(), "the far chunk unloads")).thenExecute(() -> {
            var far = f.base.offset(0, 0, 2000);
            f.level.setChunkForced(far.getX() >> 4, far.getZ() >> 4, true);
        }).thenWaitUntil(() -> require(!f.drops(refs.reloadToken).isEmpty(), "the far chunk loads again")).thenExecute(() -> {
            var reloaded = only(test, f.drops(refs.reloadToken), "Reloaded drop");
            test.assertTrue(reloaded != refs.reload && reloaded.getUUID().equals(refs.reload.getUUID()), "A new object with the same UUID");
            test.assertValueEqual(reloaded.getAge(), UNLIMITED_LIFETIME, "The unlimited lifetime is saved with the entity");
            int asked = s.requests;
            reloaded.playerTouch(human.player);
            test.assertValueEqual(s.requests, asked, "Registered just now in race time: not yet, reload or not");
            s.challenge += TotemDrops.PICKUP_DELAY_NANOS;
            reloaded.playerTouch(human.player);
            test.assertValueEqual(s.requests, asked + 1, "Asked after a reload (age " + reloaded.getAge() + ")");
            test.assertTrue(reloaded.isRemoved() && s.players.get(human.id()).revivalCharges() == 2, "Taken after a reload");
            var far = f.base.offset(0, 0, 2000);
            f.level.setChunkForced(far.getX() >> 4, far.getZ() >> 4, false);

            // Through the nether and back: two new objects, the same token, still takeable. The scaled spot lies far west of
            // the nether's arena band, which starts at the same x as the overworld's.
            var nether = f.server.getLevel(Level.NETHER);
            var there = new BlockPos(f.base.getX() / 8, 100, f.base.getZ() / 8);
            nether.setChunkForced(there.getX() >> 4, there.getZ() >> 4, true);
            nether.setBlockAndUpdate(there.below(), Blocks.OBSIDIAN.defaultBlockState());
            var traveller = refs.traveller;
            var token = RevivalTotems.dropToken(traveller.getItem()).orElseThrow();
            var away = traveller.teleport(new net.minecraft.world.level.portal.TeleportTransition(nether, Vec3.atBottomCenterOf(there), Vec3.ZERO, 0, 0,
                    net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
            test.assertTrue(away instanceof ItemEntity && away != traveller && traveller.isRemoved() && away.level() == nether, "Carried to the nether");
            var back = away.teleport(new net.minecraft.world.level.portal.TeleportTransition(f.level, Vec3.atBottomCenterOf(f.base.offset(-2, 0, 8)),
                    Vec3.ZERO, 0, 0, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
            test.assertTrue(back instanceof ItemEntity && back.getUUID().equals(traveller.getUUID()), "Back with the same UUID");
            nether.setChunkForced(there.getX() >> 4, there.getZ() >> 4, false);
            ((ItemEntity) back).playerTouch(human.player);
            test.assertTrue(back.isRemoved() && f.drops(token).isEmpty() && s.players.get(human.id()).revivalCharges() == 3,
                    "Taken after crossing dimensions");

            // A later single registration tells only who has not been told this round.
            var late = f.client("L");
            s.put(late.id(), late.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0, true);
            // Connected but not admitted yet: entering still hears it.
            var entering = f.client("E");
            s.players.put(entering.id(), new Participant(entering.id(), entering.name(), ParticipantRole.HUMAN_ACTIVE, false, false, 0, 0, 1, 0,
                    MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, true));
            s.put(second.id(), second.name(), ParticipantRole.HUMAN_ACTIVE, 2, 0, 0, true);
            int humanBars = human.bars.size(), campBars = camp.bars.size();
            var single = prepare(second.player, s.snapshot(), s.melee(killer.id())).orElseThrow();
            TotemDrops.captured(second.player, s.roundId, single, true);
            var singlePlace = lying(only(test, f.drops(single), "The single drop"));
            s.commit(() -> {
                s.put(second.id(), second.name(), ParticipantRole.MONSTER_LOBBY, 2, 0, 0, true);
                s.register(single, second.id(), 2, killer.id(), singlePlace);
            });
            test.assertValueEqual(late.bars, List.of(second.name() + " 被人类击杀，掉落了复生图腾"), "A single victim is named alone");
            test.assertValueEqual(entering.bars, late.bars, "A player still entering is told too");
            test.assertTrue(human.bars.size() == humanBars && camp.bars.size() == campBars, "Everyone else was already told this round");

            // However many ticks and however much race time a drop lives through, it stays while registered (守恒 1.3).
            var aged = f.registered(s, Vec3.atBottomCenterOf(f.base.offset(6, 0, -6)));
            for (int i = 0; i < 13_000; i++) aged.tick();
            s.challenge += 3L * 3_600 * 1_000_000_000L;
            TotemDrops.patrol(f.server);
            test.assertTrue(!aged.isRemoved() && aged.getAge() == UNLIMITED_LIFETIME, "Thirteen thousand ticks and three hours keep it");

            // The void returns a live drop: first to where it was dropped, then (it fell again) to the arrival point.
            var dropped = aged.position();
            aged.setPos(aged.getX(), f.level.getMinY() - 70, aged.getZ());
            aged.tick();
            test.assertTrue(!aged.isRemoved() && aged.position().distanceTo(dropped) < 1, "Back where it was dropped: " + aged.position());
            for (var c : f.clients) c.chat().clear();
            aged.setPos(aged.getX(), f.level.getMinY() - 70, aged.getZ());
            aged.tick();
            var spawn = Vec3.atBottomCenterOf(f.level.getRespawnData().pos());
            test.assertTrue(aged.position().distanceTo(spawn) < 1, "Then to the arrival point: " + aged.position());
            var agedToken = RevivalTotems.dropToken(aged.getItem()).orElseThrow();
            var arrivalPlace = TotemDrops.corePlace(TotemDrops.arrival(f.level));
            test.assertValueEqual(s.registry.get(agedToken).place(), arrivalPlace,
                    "Its registration moves to the arrival point with it, whether or not that chunk is loaded");
            int relocationsAsked = s.relocations;
            TotemDrops.patrol(f.server);
            test.assertValueEqual(s.relocations, relocationsAsked, "Once registered there, nothing more is asked");
            // A move that did not commit before a restart: the registration still reads where it was dropped, and the
            // patrol, reading the entity, makes the move again.
            // The patrol sees loaded entities only, so the drop is brought back into the test's own chunks for this.
            var loaded = dropped.add(TotemDrops.FOLLOW_SLACK_BLOCKS + 4, 0, 0);
            var loadedPlace = TotemDrops.corePlace(new TotemDrops.Place(f.level, loaded));
            aged.setPos(loaded);
            TotemDrops.patrol(f.server);
            test.assertValueEqual(s.registry.get(agedToken).place(), loadedPlace, "Restored from the entity after a restart");
            // A drift within the slack (water pushing it along) is not registered.
            relocationsAsked = s.relocations;
            aged.setPos(aged.position().add(TotemDrops.FOLLOW_SLACK_BLOCKS - 3, 0, 0));
            TotemDrops.patrol(f.server);
            test.assertTrue(s.relocations == relocationsAsked && s.registry.get(agedToken).place().equals(loadedPlace),
                    "A few blocks away: nothing is asked");
            var moved = Notices.format(TotemDrops.movedLine("一名人类", new TotemDrops.Place(f.level, spawn))).getString();
            test.assertValueEqual(human.chat(), List.of(moved), "Everyone still playing hears where it went");
            test.assertValueEqual(outsider.chat().size(), 0, "Outsiders do not");
            var unknown = new ItemEntity(f.level, f.base.getX() + .5, f.level.getMinY() - 70, f.base.getZ() + .5,
                    RevivalTotems.held(f.level.registryAccess(), new Identity(s.roundId, ParticipantRole.HUMAN_ACTIVE, 1, 0), 1, 1, dev.rushorrot.core.lobby.plan.Stay.ANY));
            f.level.addFreshEntity(unknown);
            unknown.tick();
            test.assertTrue(unknown.isRemoved(), "A copy without a live token falls out of the world as vanilla's void decides");
            aged.discard();

            // The patrol: a registration that is gone, a token-less copy and a pending drop of a failed session go.
            var forgotten = f.registered(s, Vec3.atBottomCenterOf(f.base.offset(4, 0, -4)));
            var stray = new ItemEntity(f.level, f.base.getX() + 2.5, f.base.getY(), f.base.getZ() - 4.5,
                    RevivalTotems.held(f.level.registryAccess(), new Identity(s.roundId, ParticipantRole.HUMAN_ACTIVE, 1, 0), 1, 1, dev.rushorrot.core.lobby.plan.Stay.ANY));
            f.level.addFreshEntity(stray);
            s.registry.remove(RevivalTotems.dropToken(forgotten.getItem()).orElseThrow());
            TotemDrops.patrol(f.server);
            test.assertTrue(forgotten.isRemoved() && stray.isRemoved(), "Unregistered and token-less floor totems are removed");
            test.assertFalse(refs.other.isRemoved(), "A live registration stays");
            killer.move(f.base.offset(-3, 0, 4));
            s.put(killer.id(), killer.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0, true);
            s.put(human.id(), human.name(), ParticipantRole.HUMAN_ACTIVE, 1, 3, 0, true);
            var orphan = prepare(human.player, s.snapshot(), s.melee(killer.id())).orElseThrow();
            TotemDrops.captured(human.player, s.roundId, orphan, true);
            var orphaned = only(test, f.drops(orphan), "Pending drop");
            s.open = false;
            TotemDrops.patrol(f.server);
            test.assertTrue(orphaned.isRemoved(), "A pending drop whose session failed is removed");
            s.open = true;

            // A totem a human forced out of a living human's hand (design 1.5): the same test as a death, pending while
            // its save is in flight whatever commits in between, removed when its save commits without registering it,
            // announced on its own line, once a round, when registered.
            s.put(second.id(), second.name(), ParticipantRole.HUMAN_ACTIVE, 3, 1, 0, true);
            for (var credit : List.of(s.melee(second.id()), Optional.<CombatOrigin>empty())) {
                var saveToken = prepareSave(second.player, credit);
                test.assertTrue(saveToken.isPresent(), "One's own hit or the environment forces out an unclaimed totem: " + credit);
                TotemDrops.captured(second.player, s.roundId, saveToken.get(), false);
            }
            var refusedSave = prepareSave(second.player, s.melee(killer.id())).orElseThrow();
            TotemDrops.captured(second.player, s.roundId, refusedSave, false);
            test.assertTrue(f.drops(refusedSave).isEmpty(), "A save the session refused drops nothing");
            var voided = prepareSave(second.player, s.melee(killer.id())).orElseThrow();
            s.inFlight.add(voided);
            TotemDrops.captured(second.player, s.roundId, voided, true);
            var voidedItem = only(test, f.drops(voided), "A booked save drops one totem");
            test.assertTrue(voidedItem.position().distanceTo(second.player.position()) < 2, "At the saved human's feet");
            s.commit(() -> {});
            TotemDrops.patrol(f.server);
            test.assertFalse(voidedItem.isRemoved(), "Pending while its save is in flight, its human still alive");
            int lateTold = late.bars.size();
            s.commit(() -> s.inFlight.remove(voided));
            test.assertTrue(voidedItem.isRemoved(), "Removed once its save commits without registering it");
            test.assertValueEqual(late.bars.size(), lateTold, "Nothing is announced for an unregistered forced drop");
            var forcedToken = prepareSave(second.player, s.melee(killer.id())).orElseThrow();
            s.inFlight.add(forcedToken);
            TotemDrops.captured(second.player, s.roundId, forcedToken, true);
            var forcedPlace = lying(only(test, f.drops(forcedToken), "The forced-out drop"));
            s.commit(() -> { s.inFlight.remove(forcedToken); s.register(forcedToken, second.id(), 3, killer.id(), forcedPlace); });
            test.assertFalse(only(test, f.drops(forcedToken), "The forced-out drop").isRemoved(), "A registered forced drop stays");
            String forced = Notices.format(TotemDrops.forcedLine(second.name(), 1)).getString();
            test.assertValueEqual(late.bars.getLast(), forced, "Told on its own line, though the death line was told already");
            test.assertValueEqual(entering.bars.getLast(), forced, "A player still entering is told too");
            test.assertTrue(killer.bars.stream().noneMatch(forced::equals) && second.bars.stream().noneMatch(forced::equals),
                    "The attacker and the saved human are not told");
            // The saved life never takes its own totem back (守恒 1.4); it is told once, and anyone else may take it.
            s.challenge += TotemDrops.PICKUP_DELAY_NANOS;
            var forcedItem = only(test, f.drops(forcedToken), "The forced-out drop");
            int askedOwn = s.requests;
            forcedItem.playerTouch(second.player);
            forcedItem.playerTouch(second.player);
            test.assertValueEqual(s.requests, askedOwn, "The saved human never asks for its own totem");
            test.assertValueEqual(second.bars.stream().filter(Notices.format(TotemDrops.OWN_TIP).getString()::equals).count(), 1L,
                    "Told once that it cannot take it back");
            test.assertFalse(forcedItem.isRemoved(), "It still lies there for others");

            // An unclaimed drop tells everyone still playing where it lies, every time, the victim included.
            s.put(late.id(), late.name(), ParticipantRole.HUMAN_ACTIVE, 1, 0, 0, true);
            for (var c : f.clients) c.chat().clear();
            var accident = prepare(late.player, s.snapshot(), Optional.empty()).orElseThrow();
            var where = TotemDrops.place(late.player);
            TotemDrops.captured(late.player, s.roundId, accident, true);
            s.commit(() -> {
                s.put(late.id(), late.name(), ParticipantRole.MONSTER_LOBBY, 1, 0, 0, true);
                s.registry.put(accident, new LooseTotem(late.id(), 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), s.challenge,
                        TotemDrops.corePlace(where)));
            });
            String coordinates = Notices.format(TotemDrops.unclaimedLine(f.server, late.name(), TotemDrops.corePlace(where), s.rules)).getString();
            test.assertTrue(coordinates.contains("主世界") && coordinates.contains("(" + BlockPos.containing(where.at()).getX() + ", "),
                    "The line names the dimension and the block: " + coordinates);
            test.assertTrue(coordinates.contains("定位栏") && coordinates.contains("15 分钟内无人拾取将回到营地"),
                    "With coins it says the locator bar shows it and when it returns: " + coordinates);
            for (var c : List.of(human, camp, deployed, killer, late, entering, second))
                test.assertValueEqual(c.chat(), List.of(coordinates), "Told in chat: " + c.name());
            for (var c : List.of(withdrawn, outsider)) test.assertValueEqual(c.chat().size(), 0, "Not told: " + c.name());
            s.put(late.id(), late.name(), ParticipantRole.HUMAN_ACTIVE, 2, 0, 0, true);
            var again = prepare(late.player, s.snapshot(), Optional.empty()).orElseThrow();
            TotemDrops.captured(late.player, s.roundId, again, true);
            s.commit(() -> {
                s.put(late.id(), late.name(), ParticipantRole.MONSTER_LOBBY, 2, 0, 0, true);
                s.registry.put(again, new LooseTotem(late.id(), 2, LooseTotem.Source.UNCLAIMED, Optional.empty(), s.challenge,
                        TotemDrops.corePlace(TotemDrops.place(late.player))));
            });
            test.assertValueEqual(human.chat().size(), 2, "Every unclaimed drop is told, not once a round");

            // A new round: the empty registry clears the last round's drops, and the team is sent afresh.
            for (var c : f.clients) c.teams.clear();
            s.roundId = UUID.randomUUID();
            s.registry.clear();
            TotemDrops.tick(f.server);
            TotemDrops.patrol(f.server);
            test.assertTrue(refs.other.isRemoved() && f.registered.stream().allMatch(ItemEntity::isRemoved), "A new round clears every drop");
            test.assertTrue(human.team(p -> p.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.REMOVE)
                    && human.team(p -> p.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.ADD && p.getPlayers().isEmpty()),
                    "The team is rebuilt empty for the new round");
        }).thenIdle(1).thenExecute(() -> {
            // Issue #110, in the new round: a registered totem nobody takes returns to the witch once its time is up,
            // unless someone who could take it stands near it (horizontally, within the radius), and never without coins.
            var values = new HashMap<>(RulesConfig.defaults().combatValues());
            values.put(TotemExpiry.EXPIRE_KEY, 60_000.0);
            values.put(TotemExpiry.RADIUS_KEY, 4.0);
            s.rules = withCombat(values);
            test.assertTrue(TotemExpiry.enabled(s.rules), "The fixture's rules have coins");
            // Everyone far from the corner the totem lies in.
            for (int i = 0; i < f.clients.size(); i++) f.clients.get(i).move(f.base.offset(10 - i, 0, -10));
            var corner = Vec3.atBottomCenterOf(f.base.offset(-10, 0, 10));
            refs.returning = f.placed(s, corner, victim.id());
            var token = RevivalTotems.dropToken(refs.returning.getItem()).orElseThrow();
            for (var c : f.clients) c.chat().clear();

            s.challenge += 59_000_000_000L;
            test.assertValueEqual(s.tick(), "TICK", "Not expired yet");
            test.assertTrue(s.registry.containsKey(token) && !refs.returning.isRemoved(), "It stays before its time");

            // Expired, but a human stands near it, two blocks across and high above: it waits.
            human.move(corner.add(2, 6, 0));
            s.challenge += 2_000_000_000L;
            test.assertValueEqual(s.tick(), "TICK", "Someone near: no return");
            test.assertTrue(s.registry.get(token).attendedAtChallengeNanos().isPresent() && !refs.returning.isRemoved(),
                    "It remembers someone was near and stays");

            // The human walks away; after the quiet period it returns to the witch.
            human.move(f.base.offset(10, 0, -8));
            s.challenge += TotemExpiry.QUIET_NANOS;
            test.assertValueEqual(s.tick(), RoundEngine.TOTEM_RETURN, "Nobody near for the quiet period: it returns");
            test.assertTrue(!s.registry.containsKey(token) && s.stock == 1, "It left the registry for the witch's stock");
            test.assertTrue(refs.returning.isRemoved() && f.drops(token).isEmpty(), "Its entity goes at once");
            String faded = Notices.format(TotemDrops.faded(victim.name())).getString();
            String stocked = Notices.format(TotemDrops.stockedLine(1)).getString();
            test.assertTrue(stocked.contains("250"), "The threshold is the trade's: " + stocked);
            for (var c : List.of(human, killer, second)) test.assertValueEqual(c.chat(), List.of(faded), "Humans hear the power fade: " + c.name());
            for (var c : List.of(camp, deployed, victim)) test.assertValueEqual(c.chat(), List.of(stocked), "Monsters hear of the stock: " + c.name());
            for (var c : List.of(withdrawn, outsider)) test.assertValueEqual(c.chat().size(), 0, "Not told: " + c.name());

            // Without coins nothing returns, however long it lies.
            var coinless = new HashMap<>(values);
            coinless.keySet().removeIf(key -> key.startsWith("coin."));
            s.rules = withCombat(coinless);
            test.assertFalse(TotemExpiry.enabled(s.rules), "These rules have no coins");
            refs.kept = f.placed(s, corner, victim.id());
            var kept = RevivalTotems.dropToken(refs.kept.getItem()).orElseThrow();
            s.challenge += 3_600_000_000_000L;
            test.assertValueEqual(s.tick(), "TICK", "No coins: no return");
            test.assertTrue(s.registry.containsKey(kept) && !refs.kept.isRemoved() && s.stock == 1, "It stays registered");

            // The last human's death opens a rescue and race time stands still from then on: its drop is takeable once
            // two seconds of server time have passed since its commit registered it.
            s.put(human.id(), human.name(), ParticipantRole.HUMAN_ACTIVE, 3, 0, 0, true);
            s.put(deployed.id(), deployed.name(), ParticipantRole.MONSTER_DEPLOYED, 1, 0, 1, true);
            var last = prepare(human.player, s.snapshot(), Optional.empty()).orElseThrow();
            var lastPlace = TotemDrops.place(human.player);
            TotemDrops.captured(human.player, s.roundId, last, true);
            s.commit(() -> {
                s.put(human.id(), human.name(), ParticipantRole.MONSTER_LOBBY, 3, 0, 0, true);
                s.registry.put(last, new LooseTotem(human.id(), 3, LooseTotem.Source.UNCLAIMED, Optional.empty(), s.challenge,
                        TotemDrops.corePlace(lastPlace)));
                s.phase = RoundPhase.RESCUE;
            });
            var lastItem = only(test, f.drops(last), "The last human's drop");
            int beforeRescue = s.requests;
            s.clock += TotemDrops.PICKUP_DELAY_NANOS - 1;
            TotemDrops.patrol(f.server);
            lastItem.playerTouch(deployed.player);
            test.assertValueEqual(s.requests, beforeRescue, "Race time stands still and server time is not there yet");
            s.clock += 1;
            lastItem.playerTouch(deployed.player);
            test.assertValueEqual(s.requests, beforeRescue + 1, "Two seconds of server time since its registration suffice");
            test.assertTrue(lastItem.isRemoved() && s.players.get(deployed.id()).revivalCharges() == 1,
                    "A monster out hunting takes it in the rescue");

            // One registered before a restart (no commit seen by this server): the delay counts from when it is first seen.
            var restored = f.placed(s, corner, victim.id());
            restored.playerTouch(deployed.player);
            test.assertValueEqual(s.requests, beforeRescue + 1, "First seen just now: it waits");
            s.clock += TotemDrops.PICKUP_DELAY_NANOS;
            restored.playerTouch(deployed.player);
            test.assertValueEqual(s.requests, beforeRescue + 2, "Then it is taken");
            test.assertTrue(restored.isRemoved(), "Taken after its server-time delay");
            s.phase = RoundPhase.RUNNING;
        }).thenIdle(1).thenSucceed();
    }

    /** {@link TotemDrops#prepareDrop}'s token alone. */
    private static Optional<UUID> prepare(ServerPlayer victim, RoundSnapshot round, Optional<CombatOrigin> killCredit) {
        return TotemDrops.prepareDrop(victim, round, killCredit).map(TotemDropSpot::token);
    }

    /** {@link TotemDrops#prepareSaveDrop}'s token alone. */
    private static Optional<UUID> prepareSave(ServerPlayer victim, Optional<CombatOrigin> killCredit) {
        return TotemDrops.prepareSaveDrop(victim, killCredit).map(TotemDropSpot::token);
    }

    /** Where {@code item} lies, as the engine records it. */
    private static TotemPlace lying(ItemEntity item) {
        return TotemDrops.corePlace(new TotemDrops.Place((ServerLevel) item.level(), item.position()));
    }

    /** Sets vanilla's private {@code startingToFallPosition}, which only a real fall would record. */
    private static void fallStart(ServerPlayer player, Vec3 at) {
        try {
            var field = ServerPlayer.class.getDeclaredField("startingToFallPosition");
            field.setAccessible(true);
            field.set(player, at);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private static RulesConfig withCombat(Map<String, Double> values) {
        var rules = RulesConfig.defaults();
        return new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), values, rules.startCountdownMillis(), rules.successCelebrationMillis(), rules.failureDisplayMillis());
    }

    private static ItemEntity only(GameTestHelper test, List<ItemEntity> items, String what) {
        test.assertValueEqual(items.size(), 1, what);
        return items.getFirst();
    }

    private static void require(boolean condition, String what) {
        if (!condition) throw new GameTestAssertException(Component.literal("Waiting until " + what), 0);
    }

    private static int total(ServerPlayer player) {
        int count = 0;
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) if (RevivalTotems.is(inventory.getItem(i))) count += inventory.getItem(i).getCount();
        return count;
    }

    /** The round runtime as the floor totems see it: a scripted committed round, its registry and its commits. */
    private static final class Script implements TotemDrops.Access {
        final MinecraftServer server;
        UUID roundId = UUID.randomUUID();
        RulesConfig rules = RulesConfig.defaults();
        final Map<UUID, Participant> players = new LinkedHashMap<>();
        final Map<UUID, LooseTotem> registry = new LinkedHashMap<>();
        final Set<UUID> collectors = new HashSet<>();
        /** Drop tokens of saves the scripted session still holds. */
        final Set<UUID> inFlight = new HashSet<>();
        long challenge = 10L * 60 * 1_000_000_000L;
        /** {@link TotemDrops.Access#nanoTime}: it moves only when a step says so. */
        long clock;
        RoundPhase phase = RoundPhase.RUNNING;
        long version;
        /** The witch's stock of returned totems. */
        int stock;
        boolean open = true, defer;
        int requests;
        /** Moves the drops asked the scripted session to register. */
        int relocations;
        private Runnable deferred;
        private Consumer<RoundSession.Reply> deferredReply;

        Script(MinecraftServer server) { this.server = server; }

        void put(UUID id, String name, ParticipantRole role, int life, int charges, int sortie, boolean online) {
            players.put(id, new Participant(id, name, role, online, false, 0, 0, life, charges,
                    MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, sortie, Map.of(), MonsterWallet.EMPTY, 0, false));
        }

        /** Registers {@code token} where its entity lies, as the session's commit would; the patrol moves it from there. */
        void register(UUID token, UUID victim, int life, UUID killer, TotemPlace place) {
            registry.put(token, new LooseTotem(victim, life, LooseTotem.Source.HUMAN, Optional.of(killer), challenge, place));
        }

        Optional<CombatOrigin> melee(UUID attacker) {
            var p = players.get(attacker);
            return Optional.of(new CombatOrigin(roundId, UUID.randomUUID(), new CombatActor(attacker, p.role(), p.lifeSequence(),
                    p.monsterDeploymentSequence()), AttackKind.MELEE, Optional.empty(), List.of()));
        }

        RoundSnapshot snapshot() {
            return new RoundSnapshot(roundId, 1, 1, version, rules, phase, phase == RoundPhase.RESCUE ? PauseReason.RESCUE : PauseReason.NONE, challenge,
                    phase == RoundPhase.RESCUE ? 60_000_000_000L : 0,
                    new LinkedHashMap<>(players), false, false, null, new LinkedHashMap<>(registry), false, stock);
        }

        /** A committed transition, then the commit listener as {@code RoundRuntime.applyPlayers} calls it. */
        void commit(Runnable change) { commit("FIXTURE", change); }

        void commit(String type, Runnable change) {
            var before = snapshot();
            change.run();
            version++;
            TotemDrops.onCommitted(server, type, before, snapshot());
        }

        /**
         * The session's once-a-second tick as far as loose totems go: attendance from where the fixture players stand
         * ({@link TotemDrops#attended}, as {@code RoundRuntime} installs it), judged as the engine's tick judges it
         * ({@link TotemExpiry#judge}), committed as a {@link RoundEngine#TOTEM_RETURN} when any returned. Its type.
         */
        String tick() {
            var attended = TotemDrops.attended(server, snapshot());
            var next = new LinkedHashMap<UUID, LooseTotem>();
            int returned = 0;
            for (var entry : registry.entrySet()) {
                var verdict = TotemExpiry.enabled(rules)
                        ? TotemExpiry.judge(rules, entry.getValue(), challenge, attended.contains(entry.getKey())) : TotemExpiry.Verdict.KEEP;
                switch (verdict) {
                    case KEEP -> next.put(entry.getKey(), entry.getValue());
                    case ATTENDED -> next.put(entry.getKey(), entry.getValue().attendedAt(challenge));
                    case RETURN -> returned++;
                }
            }
            int n = returned;
            String type = n > 0 ? RoundEngine.TOTEM_RETURN : "TICK";
            commit(type, () -> { registry.clear(); registry.putAll(next); stock += n; });
            return type;
        }

        void answer(boolean success) {
            var reply = deferredReply;
            deferredReply = null;
            if (success) deferred.run();
            else reply.accept(new RoundSession.Reply(false, "refused"));
        }

        @Override public Optional<RoundSnapshot> view() { return Optional.of(snapshot()); }
        @Override public long nanoTime() { return clock; }
        @Override public boolean open() { return open; }
        @Override public boolean collects(ServerPlayer player) {
            var p = players.get(player.getUUID());
            return collectors.contains(player.getUUID()) && p != null && p.role() == ParticipantRole.HUMAN_ACTIVE;
        }
        @Override public void refresh(ServerPlayer player) {
            var p = players.get(player.getUUID());
            // A monster out hunting holds no copies; its balance shows once it is back in camp.
            if (p.role() == ParticipantRole.MONSTER_DEPLOYED) return;
            RevivalTotems.project(player, new Decision(State.PROJECT, Identity.of(roundId, p), p.revivalCharges()));
        }
        @Override public boolean saveInFlight(UUID token) { return inFlight.contains(token); }
        /** The scripted session commits a move at once, as {@code RoundSession.looseTotemMoved} queues it. */
        @Override public void relocate(UUID round, UUID token, TotemPlace place) {
            relocations++;
            if (!round.equals(roundId) || !registry.containsKey(token)) return;
            commit(dev.rushorrot.core.round.RoundEngine.TOTEM_MOVED, () -> registry.put(token, registry.get(token).movedTo(place)));
        }
        @Override public boolean hunts(ServerPlayer player) {
            var p = players.get(player.getUUID());
            return p != null && p.role() == ParticipantRole.MONSTER_DEPLOYED;
        }
        @Override public void requestPickup(UUID round, UUID token, UUID player, int life, int sortie, Consumer<RoundSession.Reply> reply) {
            requests++;
            Runnable apply = () -> {
                var p = players.get(player);
                boolean taker = p != null && (p.role() == ParticipantRole.HUMAN_ACTIVE
                        || p.role() == ParticipantRole.MONSTER_DEPLOYED && p.monsterDeploymentSequence() == sortie);
                if (!round.equals(roundId) || !registry.containsKey(token) || !taker || p.lifeSequence() != life
                        || registry.get(token).ownedBy(p)) { reply.accept(new RoundSession.Reply(false, "refused")); return; }
                commit(() -> {
                    registry.remove(token);
                    put(player, p.name(), p.role(), p.lifeSequence(), p.revivalCharges() + 1, p.monsterDeploymentSequence(), p.online());
                });
                reply.accept(new RoundSession.Reply(true, "ok"));
            };
            if (defer) { deferred = apply; deferredReply = reply; }
            else apply.run();
        }
    }

    private record Client(ServerPlayer player, GameProfile profile, Recorder connection, EmbeddedChannel channel,
                          List<String> bars, List<String> chat, List<ClientboundSetPlayerTeamPacket> teams) {
        UUID id() { return profile.id(); }
        String name() { return profile.name(); }
        boolean team(java.util.function.Predicate<ClientboundSetPlayerTeamPacket> test) {
            return teams.stream().anyMatch(p -> TotemDrops.TEAM.equals(p.getName()) && test.test(p));
        }
        void move(BlockPos at) { move(Vec3.atBottomCenterOf(at)); }
        void move(Vec3 at) { player.teleportTo(at.x, at.y, at.z); }
    }

    private static final class Fixture {
        final ServerLevel level;
        final MinecraftServer server;
        final TestArenas.Arena arena;
        final BlockPos base;
        final List<Client> clients = new ArrayList<>();
        final List<ItemEntity> registered = new ArrayList<>();
        List<Object> keep = List.of();

        Fixture(GameTestHelper test) {
            level = test.getLevel();
            server = level.getServer();
            // A 25 × 25 floor whose east edge (x = 12) the falls are judged against; the box runs on to the column the
            // test opens to the void at x = 20. Mobs, carts and drops stay on the floor, and the one blast (power 3, no
            // block damage) is well inside the default clearance.
            arena = TestArenas.claim(test, TestArenas.Arena.Spec.box(-12, 20, -12, 12).floor(TestArenas.Arena.Spec.DEFAULT_FLOOR_Y, null));
            arena.fill(new BlockPos(-12, -1, -12), new BlockPos(12, -1, 12), Blocks.SMOOTH_STONE.defaultBlockState());
            base = arena.origin();
        }

        Client client(String tag) {
            var profile = new GameProfile(UUID.randomUUID(), "HRDrop" + tag + arena.id());
            var bars = new ArrayList<String>();
            var chat = new ArrayList<String>();
            var teams = new ArrayList<ClientboundSetPlayerTeamPacket>();
            var connection = new Recorder(bars, chat, teams);
            var player = new ServerPlayer(server, level, profile, TestClients.information());
            var channel = new EmbeddedChannel(connection);
            dev.rushorrot.gametest.UnmanagedProfileFixtures.run(() -> server.getPlayerList().placeNewPlayer(connection, player,
                    TestClients.cookie(profile)));
            player.teleportTo(base.getX() - 10 + clients.size() * 2 + .5, base.getY(), base.getZ() - 11 + .5);
            player.setGameMode(GameType.SURVIVAL);
            player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            bars.clear(); chat.clear(); teams.clear();
            var client = new Client(player, profile, connection, channel, bars, chat, teams);
            clients.add(client);
            return client;
        }

        void awaitArena() { require(arena.entitiesTicking(), "the arena simulates entities"); }

        List<ItemEntity> drops(UUID token) {
            var found = new ArrayList<ItemEntity>();
            for (var world : server.getAllLevels()) found.addAll(world.getEntities(EntityTypeTest.forClass(ItemEntity.class),
                    item -> RevivalTotems.dropToken(item.getItem()).filter(token::equals).isPresent()));
            return found;
        }

        /** A drop already registered in the scripted round, as if its batch had committed. */
        ItemEntity registered(Script s, Vec3 at) {
            var token = UUID.randomUUID();
            var place = new TotemDrops.Place(level, at);
            s.register(token, UUID.randomUUID(), 1, UUID.randomUUID(), TotemDrops.corePlace(place));
            var item = TotemDrops.spawn(place, token, s.roundId);
            item.setDeltaMovement(Vec3.ZERO);
            registered.add(item);
            return item;
        }

        /** An unclaimed drop of {@code victim} registered at {@code at}, the place the attendance reads. */
        ItemEntity placed(Script s, Vec3 at, UUID victim) {
            var token = UUID.randomUUID();
            var place = new TotemDrops.Place(level, at);
            s.registry.put(token, new LooseTotem(victim, 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), s.challenge,
                    TotemDrops.corePlace(place)));
            var item = TotemDrops.spawn(place, token, s.roundId);
            item.setDeltaMovement(Vec3.ZERO);
            return item;
        }

        <T extends Mob> T mob(T mob, BlockPos at) {
            mob.setPos(Vec3.atBottomCenterOf(at));
            mob.setNoAi(true);
            mob.setCanPickUpLoot(true);
            mob.setPersistenceRequired();
            mob.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 2000));
            level.addFreshEntity(mob);
            return mob;
        }

        void close() {
            for (var o : keep) ((net.minecraft.world.entity.Entity) o).discard();
            for (var c : clients) {
                var current = server.getPlayerList().getPlayer(c.id());
                if (current != null) server.getPlayerList().remove(current);
                c.channel().finishAndReleaseAll();
            }
        }
    }

    /** Keeps the action-bar lines, chat lines and glow-team packets a fixture player receives. */
    private static final class Recorder extends Connection {
        final List<String> bars;
        final List<String> chat;
        final List<ClientboundSetPlayerTeamPacket> teams;
        Recorder(List<String> bars, List<String> chat, List<ClientboundSetPlayerTeamPacket> teams) {
            super(PacketFlow.SERVERBOUND);
            this.bars = bars; this.chat = chat; this.teams = teams;
        }
        private void record(Packet<?> packet) {
            if (packet instanceof ClientboundSetActionBarTextPacket bar) bars.add(bar.text().getString());
            if (packet instanceof net.minecraft.network.protocol.game.ClientboundSystemChatPacket line && !line.overlay())
                chat.add(line.content().getString());
            if (packet instanceof ClientboundSetPlayerTeamPacket team && TotemDrops.TEAM.equals(team.getName())) teams.add(team);
        }
        @Override public void send(Packet<?> packet) { record(packet); }
        @Override public void send(Packet<?> packet, ChannelFutureListener listener) { record(packet); }
        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) { record(packet); }
    }
}
