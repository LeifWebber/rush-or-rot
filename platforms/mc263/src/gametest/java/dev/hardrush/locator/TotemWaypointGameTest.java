package dev.hardrush.locator;

import dev.hardrush.HardRushProperties;
import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.round.*;
import dev.hardrush.gametest.TestClient;
import dev.hardrush.gametest.TestTeardown;
import dev.hardrush.monster.MonsterRoles;
import java.util.*;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointStyleAssets;

/**
 * Revival totems on the locator bar (issue #110 §4) over real outgoing packets: floor totems as gold bowties for whoever
 * may take them, holders as bowties in their own colour. The round runtime is scripted through
 * {@link TotemWaypoints.Access}; one sequence, because the markers are configured once per server.
 */
public final class TotemWaypointGameTest {
    @GameTest(maxTicks = 400)
    public void floorTotemsAndHoldersAreBowtiesOnTheLocatorBar(GameTestHelper test) {
        if (HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var overworld = test.getLevel();
        var nether = server.getLevel(Level.NETHER);
        var here = overworld.dimension().identifier().toString();
        var origin = test.absoluteVec(new Vec3(1.5, 2, 1.5));
        var script = new Script();
        TotemWaypoints.configure(server, script);
        TestTeardown.atEnd(test, () -> TotemWaypoints.unconfigure(server));
        var clients = new ArrayList<TestClient>();
        TestTeardown.atEnd(test, () -> clients.forEach(client -> {
            var player = client.player();
            if (player != null) MonsterRoles.clear(player);
            client.close();
        }));
        var victim = join(test, clients, "HRWayV", overworld, origin);
        var human = join(test, clients, "HRWayH", overworld, origin.add(2, 0, 0));
        var hunter = join(test, clients, "HRWayD", overworld, origin.add(4, 0, 0));
        var camp = join(test, clients, "HRWayM", overworld, origin.add(6, 0, 0));
        var away = join(test, clients, "HRWayN", overworld, origin.add(8, 0, 0));
        var holder = join(test, clients, "HRWayX", overworld, origin.add(0, 0, 3));
        var observer = join(test, clients, "HRWayO", overworld, origin.add(2, 0, 3));
        var monster = join(test, clients, "HRWayQ", overworld, origin.add(4, 0, 3));
        var token = UUID.randomUUID();
        var place = new TotemPlace(here, 3, 70, -7);

        test.startSequence().thenIdle(5).thenExecute(() -> {
            away.player().teleport(new TeleportTransition(nether, new Vec3(.5, 128, .5), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            script.put(victim, ParticipantRole.HUMAN_ACTIVE, 1);
            script.put(human, ParticipantRole.HUMAN_ACTIVE, 1);
            script.put(hunter, ParticipantRole.MONSTER_DEPLOYED, 1);
            script.put(camp, ParticipantRole.MONSTER_LOBBY, 1);
            script.put(away, ParticipantRole.HUMAN_ACTIVE, 1);
            clients.forEach(TestClient::clearPackets);

            // Registered: whoever may take it, in its dimension, gets a gold bowtie.
            script.totems.put(token, new LooseTotem(victim.id(), 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), 0, place));
            TotemWaypoints.tick(server);
            for (var c : List.of(human, hunter)) {
                test.assertTrue(saw(c, token, "TRACK", TotemWaypointGameTest::goldBowtie), "A gold bowtie for " + c.name());
            }
            test.assertFalse(saw(victim, token, "TRACK", icon -> true), "Not for the life that released it");
            test.assertFalse(saw(camp, token, "TRACK", icon -> true), "Not for a camp monster");
            test.assertFalse(saw(away, token, "TRACK", icon -> true), "Not for a human in another dimension");
            clients.forEach(TestClient::clearPackets);
            TotemWaypoints.tick(server);
            test.assertFalse(saw(human, token, "TRACK", icon -> true), "Nothing is sent again while nothing changed");

            // A human changes dimension: removed there, tracked again on return.
            human.player().teleport(new TeleportTransition(nether, new Vec3(.5, 128, .5), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            TotemWaypoints.tick(server);
            test.assertTrue(saw(human, token, "UNTRACK", icon -> true), "Leaving the totem's dimension removes it");
            human.clearPackets();
            human.player().teleport(new TeleportTransition(overworld, origin.add(2, 0, 0), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            TotemWaypoints.tick(server);
            test.assertTrue(saw(human, token, "TRACK", TotemWaypointGameTest::goldBowtie), "Coming back tracks it again");

            // Taken (or returned to the camp): it leaves the registry, and every bar.
            clients.forEach(TestClient::clearPackets);
            script.totems.remove(token);
            TotemWaypoints.tick(server);
            for (var c : List.of(human, hunter)) test.assertTrue(saw(c, token, "UNTRACK", icon -> true), "Removed for " + c.name());
            test.assertFalse(saw(victim, token, "UNTRACK", icon -> true), "Nothing to remove where nothing was sent");
        }).thenExecute(() -> {
            // Holders: a bowtie in the holder's own colour, never gold, and vanilla's dot again without totems.
            var manager = overworld.getWaypointManager();
            for (var c : List.of(holder, observer, monster)) {
                manager.addPlayer(c.player());
                manager.trackWaypoint(c.player());
            }
            MonsterRoles.select(monster.player(), "zombie");
            PlayerLocator.tick(server);
            clients.forEach(TestClient::clearPackets);
            script.charges.put(holder.id(), 1);
            TotemWaypoints.tick(server);
            Predicate<Waypoint.Icon> ownBowtie = icon -> icon.style.equals(WaypointStyleAssets.BOWTIE)
                    && icon.color.filter(color -> (color & 0xFFFFFF) != TotemWaypoints.GOLD).isPresent();
            test.assertTrue(saw(observer, holder.id(), "TRACK", ownBowtie), "A human observer sees the holder's bowtie");
            test.assertTrue(saw(monster, holder.id(), "TRACK", ownBowtie), "A monster observer too");
            test.assertTrue(holder.player().waypointIcon().style.equals(WaypointStyleAssets.BOWTIE), "The holder's own icon");
            clients.forEach(TestClient::clearPackets);
            TotemWaypoints.tick(server);
            test.assertFalse(saw(observer, holder.id(), "TRACK", icon -> true), "Not tracked again while it still holds");

            script.charges.put(holder.id(), 0);
            TotemWaypoints.tick(server);
            Predicate<Waypoint.Icon> vanilla = icon -> icon.style.equals(WaypointStyleAssets.DEFAULT) && icon.color.isEmpty();
            test.assertTrue(saw(observer, holder.id(), "TRACK", vanilla), "Without totems, vanilla's dot again");
            test.assertTrue(vanilla.test(holder.player().waypointIcon()), "The holder's icon is vanilla's again");

            // Tracking again goes through the locator's own rules: a monster stays hidden from humans.
            MonsterRoles.select(holder.player(), "skeleton");
            PlayerLocator.tick(server);
            clients.forEach(TestClient::clearPackets);
            script.charges.put(holder.id(), 1);
            TotemWaypoints.tick(server);
            test.assertTrue(saw(monster, holder.id(), "TRACK", ownBowtie), "A monster observer is sent the rebuilt marker");
            test.assertFalse(saw(observer, holder.id(), "TRACK", icon -> true), "A human observer is never sent a monster");
            script.charges.put(holder.id(), 0);
            TotemWaypoints.tick(server);
            MonsterRoles.clear(holder.player());
            test.assertFalse(holder.player().waypointIcon().style.equals(WaypointStyleAssets.BOWTIE), "No bowtie is left behind");
        }).thenSucceed();
    }

    private static TestClient join(GameTestHelper test, List<TestClient> clients, String name, ServerLevel level, Vec3 at) {
        var client = TestClient.named(level.getServer(), name);
        clients.add(client);
        var player = client.place(level);
        player.setGameMode(GameType.SURVIVAL);
        player.teleportTo(at.x, at.y, at.z);
        return client;
    }

    private static boolean goldBowtie(Waypoint.Icon icon) {
        return icon.style.equals(WaypointStyleAssets.BOWTIE) && icon.color.filter(color -> (color & 0xFFFFFF) == TotemWaypoints.GOLD).isPresent();
    }

    private static boolean saw(TestClient client, UUID id, String operation, Predicate<Waypoint.Icon> icon) {
        return client.packets(ClientboundTrackedWaypointPacket.class).stream().anyMatch(packet ->
                packet.waypoint().id().left().filter(id::equals).isPresent()
                        && String.valueOf(packet.operation()).equals(operation)
                        && (!operation.equals("TRACK") || icon.test(packet.waypoint().icon())));
    }

    /** The committed round and the charges each human carries, as the markers read them. */
    private static final class Script implements TotemWaypoints.Access {
        final UUID roundId = UUID.randomUUID();
        final Map<UUID, Participant> players = new LinkedHashMap<>();
        final Map<UUID, LooseTotem> totems = new LinkedHashMap<>();
        final Map<UUID, Integer> charges = new HashMap<>();

        void put(TestClient client, ParticipantRole role, int life) {
            players.put(client.id(), new Participant(client.id(), client.name(), role, true, false, 0, 0, life, 0,
                    MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, role == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0,
                    Map.of(), MonsterWallet.EMPTY, 0, false));
        }

        @Override public Optional<RoundSnapshot> committed() {
            return Optional.of(new RoundSnapshot(roundId, 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                    0, 0, new LinkedHashMap<>(players), false, false, null, new LinkedHashMap<>(totems), false, 0));
        }

        @Override public int humanCharges(ServerPlayer player) { return charges.getOrDefault(player.getUUID(), 0); }
    }
}
