package dev.rushorrot.locator;

import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.gametest.TestParticipants;
import dev.rushorrot.monster.MonsterRoles;
import io.netty.buffer.Unpooled;
import java.util.*;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.TrackedWaypoint;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointStyleAssets;
import net.minecraft.world.waypoints.WaypointTransmitter;

/**
 * Revival totems and player markers on the locator bar (issues #110 §4 and #115) over real outgoing packets: floor totems
 * as gold bowties for whoever may take them, holders as bowties in their round colour, every player's dot in its round
 * colour, all bowties sent near enough that the client draws them as bowties. The round runtime is scripted through
 * {@link TotemWaypoints.Access}; one sequence, because the markers are configured once per server.
 */
public final class TotemWaypointGameTest {
    /** The bowtie style's near distance: a client farther from the point sent draws a dot. */
    private static final double BOWTIE_DISTANCE = 64;

    @GameTest(maxTicks = 600)
    public void floorTotemsAndHoldersAreBowtiesAtAnyDistance(GameTestHelper test) {
        if (RushOrRotProperties.competitionEnabled()) { test.succeed(); return; }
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
        // Floor totems.
        var victim = join(test, clients, "HRWayV", 10, overworld, origin);
        var human = join(test, clients, "HRWayH", 10, overworld, origin.add(2, 0, 0));
        var hunter = join(test, clients, "HRWayD", 10, overworld, origin.add(4, 0, 0));
        var camp = join(test, clients, "HRWayM", 10, overworld, origin.add(6, 0, 0));
        var away = join(test, clients, "HRWayN", 10, overworld, origin.add(8, 0, 0));
        var distant = join(test, clients, "HRWayF", 10, overworld, origin.add(300, 20, 0));
        // Holders, seen from every precision vanilla has: near, a far block, a chunk out of view, a direction only.
        var spot = origin.add(0, 0, 40);
        var holder = join(test, clients, "HRWayX", 10, overworld, spot);
        var near = join(test, clients, "HRWayO", 10, overworld, spot.add(10, 0, 0));
        var block = join(test, clients, "HRWayB", 8, overworld, spot.add(60, 20, 0));
        var chunk = join(test, clients, "HRWayC", 2, overworld, spot.add(160, 20, 0));
        var far = join(test, clients, "HRWayZ", 10, overworld, spot.add(400, 20, 0));
        var monster = join(test, clients, "HRWayQ", 10, overworld, spot.add(4, 0, 3));
        var stranger = join(test, clients, "HRWayS", 10, overworld, spot.add(6, 0, 6));
        var observers = List.of(near, block, chunk, far);
        var token = UUID.randomUUID();
        var place = new TotemPlace(here, (int) Math.floor(origin.x) + 3, (int) Math.floor(origin.y) + 5, (int) Math.floor(origin.z) - 7);
        var placeCentre = Vec3.atCenterOf(new BlockPos(place.x(), place.y(), place.z()));
        var colors = new HashMap<UUID, Integer>();

        test.startSequence().thenIdle(10).thenExecute(() -> {
            away.player().teleport(new TeleportTransition(nether, new Vec3(.5, 128, .5), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            script.put(victim, ParticipantRole.HUMAN_ACTIVE, 1);
            script.put(human, ParticipantRole.HUMAN_ACTIVE, 1);
            script.put(hunter, ParticipantRole.MONSTER_DEPLOYED, 1);
            script.put(camp, ParticipantRole.MONSTER_LOBBY, 1);
            script.put(away, ParticipantRole.HUMAN_ACTIVE, 1);
            script.put(distant, ParticipantRole.HUMAN_ACTIVE, 1);
            clients.forEach(TestClient::clearPackets);

            // Registered: whoever may take it, in its dimension, gets a gold bowtie; a near one at its very place.
            script.totems.put(token, new LooseTotem(victim.id(), 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), 0, place));
            TotemWaypoints.tick(server);
            for (var c : List.of(human, hunter)) {
                var sent = last(c, token).orElseThrow();
                test.assertTrue(isTrack(sent) && goldBowtie(sent.waypoint().icon()), "A gold bowtie for " + c.name());
                test.assertTrue(new BlockPos(place.x(), place.y(), place.z()).equals(point(sent.waypoint())), "Near: its place");
            }
            // The round is live: a player who is no participant is drawn in its own colour, out of gold's hues.
            test.assertTrue(last(near, stranger.id()).filter(p -> p.waypoint().icon().color.equals(Optional.of(MarkerColors.fallback(stranger.id()))))
                    .isPresent(), "No participant: its fallback colour " + describe(near, stranger.id()));
            test.assertFalse(saw(victim, token, "TRACK"), "Not for the life that released it");
            test.assertFalse(saw(camp, token, "TRACK"), "Not for a camp monster");
            test.assertFalse(saw(away, token, "TRACK"), "Not for a human in another dimension");
            // Three hundred blocks off: a bowtie all the same, in the totem's direction, its height kept.
            var faraway = last(distant, token).orElseThrow();
            test.assertTrue(isTrack(faraway) && goldBowtie(faraway.waypoint().icon()), "A gold bowtie three hundred blocks away");
            bowtieTowards(test, distant.player(), faraway.waypoint(), placeCentre, "The far floor totem");
            test.assertTrue(point(faraway.waypoint()).getY() < Math.floor(distant.player().getEyeY()), "Below: the down arrow is kept");
            clients.forEach(TestClient::clearPackets);
            TotemWaypoints.tick(server);
            test.assertTrue(clients.stream().noneMatch(c -> saw(c, token, "TRACK") || saw(c, token, "UPDATE")),
                    "Nothing is sent again while nothing moved");
            // The far one walks thirty blocks aside: a new point, still a bowtie, still towards the totem.
            distant.player().teleportTo(distant.player().getX(), distant.player().getY(), distant.player().getZ() + 30);
            TotemWaypoints.tick(server);
            var moved = last(distant, token).orElseThrow();
            test.assertTrue(String.valueOf(moved.operation()).equals("UPDATE"), "A new point once the old one no longer serves");
            bowtieTowards(test, distant.player(), moved.waypoint(), placeCentre, "The far floor totem after a walk");

            // A human changes dimension: removed there, tracked again on return.
            human.player().teleport(new TeleportTransition(nether, new Vec3(.5, 128, .5), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            TotemWaypoints.tick(server);
            test.assertTrue(saw(human, token, "UNTRACK"), "Leaving the totem's dimension removes it");
            human.clearPackets();
            human.player().teleport(new TeleportTransition(overworld, origin.add(2, 0, 0), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            TotemWaypoints.tick(server);
            test.assertTrue(last(human, token).filter(p -> isTrack(p) && goldBowtie(p.waypoint().icon())).isPresent(), "Coming back tracks it again");

            // Taken (or returned to the camp): it leaves the registry, and every bar.
            clients.forEach(TestClient::clearPackets);
            script.totems.remove(token);
            TotemWaypoints.tick(server);
            for (var c : List.of(human, hunter, distant)) test.assertTrue(saw(c, token, "UNTRACK"), "Removed for " + c.name());
            test.assertFalse(saw(victim, token, "UNTRACK"), "Nothing to remove where nothing was sent");
        }).thenExecute(() -> {
            // Players: every dot in its round colour, by the order its owner entered play.
            for (var c : List.of(holder, near, block, chunk, far, monster)) script.put(c, ParticipantRole.HUMAN_ACTIVE, 1);
            script.put(monster, ParticipantRole.MONSTER_DEPLOYED, 1);
            MonsterRoles.select(monster.player(), "zombie");
            PlayerLocator.tick(server);
            clients.forEach(TestClient::clearPackets);
            TotemWaypoints.tick(server);
            var round = script.committed().orElseThrow();
            for (var c : clients) if (round.participants().containsKey(c.id())) colors.put(c.id(), MarkerColors.of(round, c.id()));
            test.assertTrue(colors.get(holder.id()) == MarkerColors.PALETTE[round.joinOrder().indexOf(holder.id())], "The holder's palette colour");
            test.assertTrue(new HashSet<>(colors.values()).size() == colors.size(), "Every participant a colour of its own");
            var dot = last(near, holder.id()).orElseThrow();
            test.assertTrue(isTrack(dot) && dot.waypoint().icon().style.equals(WaypointStyleAssets.DEFAULT)
                    && dot.waypoint().icon().color.equals(Optional.of(colors.get(holder.id()))), "A dot in the holder's colour");
            test.assertTrue(last(holder, near.id()).filter(p -> p.waypoint().icon().color.equals(Optional.of(colors.get(near.id())))).isPresent(),
                    "And the observer's in its own");
            test.assertFalse(last(near, monster.id()).isPresent(), "A monster stays hidden from humans");

            // A first totem: every observer's dot of the holder becomes a bowtie of that colour, near enough to be one.
            clients.forEach(TestClient::clearPackets);
            script.charges.put(holder.id(), 1);
            TotemWaypoints.tick(server);
            var tiers = EnumSet.noneOf(PlayerMarkers.Tier.class);
            for (var c : observers) {
                var tier = tier(holder.player(), c.player());
                tiers.add(tier);
                var sent = last(c, holder.id()).orElseThrow();
                test.assertTrue(isTrack(sent) && ownBowtie(sent.waypoint().icon(), colors.get(holder.id())), "A bowtie in the holder's colour for " + c.name());
                bowtieTowards(test, c.player(), sent.waypoint(), reference(tier, holder.player(), c.player()), c.name() + " (" + tier + ")");
                int y = point(sent.waypoint()).getY();
                if (tier == PlayerMarkers.Tier.BLOCK && c != near) test.assertTrue(y < Math.floor(c.player().getEyeY()), "A far block keeps its height");
                if (tier != PlayerMarkers.Tier.BLOCK) test.assertTrue(y == Math.floor(c.player().getEyeY()), "No height beyond what vanilla sends: " + c.name());
            }
            test.assertTrue(tiers.equals(EnumSet.allOf(PlayerMarkers.Tier.class)), "Every precision was seen: " + tiers);
            test.assertTrue(BlockPos.containing(holder.player().position()).equals(point(last(near, holder.id()).orElseThrow().waypoint())),
                    "Near: the holder's very block, as vanilla sends it");
            test.assertTrue(last(monster, holder.id()).filter(p -> ownBowtie(p.waypoint().icon(), colors.get(holder.id()))).isPresent(),
                    "A monster observer sees the bowtie too");
            test.assertFalse(holder.player().waypointIcon().style.equals(WaypointStyleAssets.BOWTIE), "The holder's own icon is never written");
            clients.forEach(TestClient::clearPackets);
            TotemWaypoints.tick(server);
            test.assertTrue(clients.stream().noneMatch(c -> saw(c, holder.id(), "TRACK") || saw(c, holder.id(), "UPDATE")),
                    "Nothing again while nothing moved");
            // The direction-only observer walks aside: a new point under the same id, still a bowtie.
            far.player().teleportTo(far.player().getX(), far.player().getY(), far.player().getZ() + 40);
            var walked = last(far, holder.id()).orElseThrow();
            test.assertTrue(String.valueOf(walked.operation()).equals("UPDATE"), "Moving sends a new point");
            bowtieTowards(test, far.player(), walked.waypoint(), reference(PlayerMarkers.Tier.AZIMUTH, holder.player(), far.player()), "After a walk");

            // The holder steps a block: the near observer is sent its new block.
            clients.forEach(TestClient::clearPackets);
            holder.player().teleportTo(spot.x, spot.y, spot.z + 1);
            test.assertTrue(last(near, holder.id()).filter(p -> String.valueOf(p.operation()).equals("UPDATE")
                    && point(p.waypoint()).equals(holder.player().blockPosition())).isPresent(), "A step: the new block " + describe(near, holder.id()));
            // Then runs off beyond 332 blocks: vanilla's precision drops to a direction, the bowtie stays one, without height.
            clients.forEach(TestClient::clearPackets);
            holder.player().teleportTo(spot.x - 400, spot.y - 20, spot.z);
            test.assertTrue(tier(holder.player(), near.player()) == PlayerMarkers.Tier.AZIMUTH, "Beyond 332 blocks of the near observer");
            var gone = last(near, holder.id()).orElseThrow();
            test.assertTrue(isTrack(gone) && ownBowtie(gone.waypoint().icon(), colors.get(holder.id())), "Remade as a bowtie");
            bowtieTowards(test, near.player(), gone.waypoint(), reference(PlayerMarkers.Tier.AZIMUTH, holder.player(), near.player()), "Gone far");
            test.assertTrue(point(gone.waypoint()).getY() == Math.floor(near.player().getEyeY()), "A direction carries no height");
            test.assertTrue(about(near, holder.id()).stream().noneMatch(p -> String.valueOf(p.operation()).equals("UNTRACK")), "Replaced, never removed");
            // And back: its very block again.
            clients.forEach(TestClient::clearPackets);
            holder.player().teleportTo(spot.x, spot.y, spot.z);
            test.assertTrue(last(near, holder.id()).filter(p -> isTrack(p) && point(p.waypoint()).equals(holder.player().blockPosition())).isPresent(),
                    "Back near: its block " + describe(near, holder.id()));

            // Invisibility hides the holder as it hides anyone.
            clients.forEach(TestClient::clearPackets);
            holder.player().addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, 1200));
        }).thenIdle(3).thenExecute(() -> {
            for (var c : observers) test.assertTrue(saw(c, holder.id(), "UNTRACK"), "Invisible: removed for " + c.name());
            clients.forEach(TestClient::clearPackets);
            holder.player().removeEffect(MobEffects.INVISIBILITY);
        }).thenIdle(3).thenExecute(() -> {
            for (var c : observers) {
                test.assertTrue(last(c, holder.id()).filter(p -> isTrack(p) && ownBowtie(p.waypoint().icon(), colors.get(holder.id()))).isPresent(),
                        "Visible again: the bowtie for " + c.name() + " " + describe(c, holder.id()));
            }
            // So does a carved pumpkin on the head.
            clients.forEach(TestClient::clearPackets);
            holder.player().setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.CARVED_PUMPKIN));
        }).thenIdle(3).thenExecute(() -> {
            for (var c : observers) test.assertTrue(saw(c, holder.id(), "UNTRACK"), "Behind a pumpkin: removed for " + c.name());
            clients.forEach(TestClient::clearPackets);
            holder.player().setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
        }).thenIdle(3).thenExecute(() -> {
            for (var c : observers) {
                test.assertTrue(last(c, holder.id()).filter(p -> isTrack(p) && ownBowtie(p.waypoint().icon(), colors.get(holder.id()))).isPresent(),
                        "The pumpkin off: the bowtie for " + c.name() + " " + describe(c, holder.id()));
            }
            // And sneaking: carrying totems while sneaking away from a hunter is a strategy kept on purpose.
            clients.forEach(TestClient::clearPackets);
            holder.player().setShiftKeyDown(true);
            holder.player().setPose(Pose.CROUCHING);
        }).thenIdle(3).thenExecute(() -> {
            for (var c : observers) test.assertTrue(saw(c, holder.id(), "UNTRACK"), "Sneaking: removed for " + c.name() + " " + describe(c, holder.id()));
            holder.player().setShiftKeyDown(false);
            holder.player().setPose(Pose.STANDING);
        }).thenIdle(3).thenExecute(() -> {
            test.assertTrue(holder.player().isTransmittingWaypoint(), "Standing up shows the holder again");
            // A holder turned monster is hidden from humans; a monster observer keeps a marker.
            MonsterRoles.select(holder.player(), "skeleton");
            PlayerLocator.tick(server);
            for (var c : observers) test.assertTrue(last(c, holder.id()).filter(p -> String.valueOf(p.operation()).equals("UNTRACK")).isPresent(),
                    "A monster holder is hidden from " + c.name());
            test.assertTrue(last(monster, holder.id()).filter(p -> !String.valueOf(p.operation()).equals("UNTRACK")).isPresent(),
                    "A monster observer still has its marker");
            MonsterRoles.clear(holder.player());
            PlayerLocator.tick(server);

            // The last totem gone: vanilla's precision again, as a dot in the same colour, under the same id.
            clients.forEach(TestClient::clearPackets);
            script.charges.put(holder.id(), 0);
            TotemWaypoints.tick(server);
            for (var c : observers) {
                var sent = last(c, holder.id()).orElseThrow();
                test.assertTrue(isTrack(sent) && sent.waypoint().icon().style.equals(WaypointStyleAssets.DEFAULT)
                        && sent.waypoint().icon().color.equals(Optional.of(colors.get(holder.id()))), "A dot again for " + c.name());
            }
            test.assertTrue(last(far, holder.id()).orElseThrow().waypoint().distanceSquared(far.player()) == Double.POSITIVE_INFINITY,
                    "Beyond 332 blocks: vanilla's direction only");

            // The round over: vanilla's own colours again.
            clients.forEach(TestClient::clearPackets);
            script.live = false;
            TotemWaypoints.tick(server);
            Predicate<Waypoint.Icon> vanilla = icon -> icon.style.equals(WaypointStyleAssets.DEFAULT) && icon.color.isEmpty();
            for (var c : observers) {
                test.assertTrue(last(c, holder.id()).filter(p -> isTrack(p) && vanilla.test(p.waypoint().icon())).isPresent(), "Vanilla's dot for " + c.name());
            }
            // A bowtie a player's own icon still holds (#110 saved one there) is vanilla's default again.
            clients.forEach(TestClient::clearPackets);
            holder.player().waypointIcon().style = WaypointStyleAssets.BOWTIE;
            TotemWaypoints.tick(server);
            test.assertTrue(holder.player().waypointIcon().style.equals(WaypointStyleAssets.DEFAULT), "No stale bowtie on the player");
            test.assertTrue(last(near, holder.id()).filter(p -> isTrack(p) && vanilla.test(p.waypoint().icon())).isPresent(), "Sent again as vanilla's dot");
        }).thenSucceed();
    }

    private static TestClient join(GameTestHelper test, List<TestClient> clients, String name, int viewDistance, ServerLevel level, Vec3 at) {
        var client = TestClient.named(level.getServer(), name).viewDistance(viewDistance);
        clients.add(client);
        var player = client.place(level);
        player.setGameMode(GameType.SURVIVAL);
        player.setNoGravity(true);
        player.teleportTo(at.x, at.y, at.z);
        return client;
    }

    /** The precision vanilla gives {@code receiver} of {@code source} now ({@code LivingEntity.makeWaypointConnectionWith}). */
    private static PlayerMarkers.Tier tier(ServerPlayer source, ServerPlayer receiver) {
        if (WaypointTransmitter.isReallyFar(source, receiver)) return PlayerMarkers.Tier.AZIMUTH;
        return WaypointTransmitter.isChunkVisible(source.chunkPosition(), receiver) ? PlayerMarkers.Tier.BLOCK : PlayerMarkers.Tier.CHUNK;
    }

    /** Where vanilla's connection of {@code tier} puts {@code source} on {@code receiver}'s bar. */
    private static Vec3 reference(PlayerMarkers.Tier tier, ServerPlayer source, ServerPlayer receiver) {
        return switch (tier) {
            case BLOCK -> Vec3.atCenterOf(source.blockPosition());
            case CHUNK -> {
                var middle = source.chunkPosition().getMiddleBlockPosition(0);
                yield new Vec3(middle.getX() + .5, receiver.getEyeY(), middle.getZ() + .5);
            }
            case AZIMUTH -> new Vec3(source.getX(), receiver.getEyeY(), source.getZ());
        };
    }

    /** The client draws {@code waypoint} as a bowtie for {@code receiver} (by its own distance), within two degrees of {@code target}. */
    private static void bowtieTowards(GameTestHelper test, ServerPlayer receiver, TrackedWaypoint waypoint, Vec3 target, String what) {
        double distance = Math.sqrt(waypoint.distanceSquared(receiver));
        test.assertTrue(distance < BOWTIE_DISTANCE, what + ": the client is " + distance + " blocks from the point, past the bowtie's");
        var eyes = receiver.getEyePosition();
        var sent = Vec3.atCenterOf(point(waypoint)).subtract(eyes);
        var real = target.subtract(eyes);
        double yaw = Math.toDegrees(Math.abs(Math.atan2(sent.z, sent.x) - Math.atan2(real.z, real.x)));
        yaw = Math.min(yaw, 360 - yaw);
        test.assertTrue(yaw < 2, what + ": " + yaw + " degrees off the real direction");
    }

    /** The block a positional waypoint was sent at. */
    private static BlockPos point(TrackedWaypoint waypoint) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        waypoint.write(buf);
        if (!buf.readBoolean()) throw new IllegalStateException("Not a UUID waypoint");
        buf.readUUID();
        Waypoint.Icon.STREAM_CODEC.decode(buf);
        if (buf.readVarInt() != 1) throw new IllegalStateException("Not a positional waypoint");
        return new BlockPos(buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
    }

    private static boolean goldBowtie(Waypoint.Icon icon) { return ownBowtie(icon, MarkerColors.GOLD); }

    private static boolean ownBowtie(Waypoint.Icon icon, int color) {
        return icon.style.equals(WaypointStyleAssets.BOWTIE) && icon.color.filter(c -> (c & 0xFFFFFF) == color).isPresent();
    }

    private static boolean isTrack(ClientboundTrackedWaypointPacket packet) { return String.valueOf(packet.operation()).equals("TRACK"); }

    private static List<ClientboundTrackedWaypointPacket> about(TestClient client, UUID id) {
        return client.packets(ClientboundTrackedWaypointPacket.class).stream()
                .filter(packet -> packet.waypoint().id().left().filter(id::equals).isPresent()).toList();
    }

    private static Optional<ClientboundTrackedWaypointPacket> last(TestClient client, UUID id) {
        var packets = about(client, id);
        return packets.isEmpty() ? Optional.empty() : Optional.of(packets.getLast());
    }

    private static String describe(TestClient client, UUID id) {
        return about(client, id).stream().map(p -> p.operation() + ":" + p.waypoint().icon().style.identifier().getPath() + ":"
                + p.waypoint().icon().color.map(Integer::toHexString).orElse("-")).toList().toString();
    }

    private static boolean saw(TestClient client, UUID id, String operation) {
        return about(client, id).stream().anyMatch(packet -> String.valueOf(packet.operation()).equals(operation));
    }

    /** The committed round and the charges each human carries, as the markers read them. */
    private static final class Script implements TotemWaypoints.Access {
        final UUID roundId = UUID.randomUUID();
        final Map<UUID, Participant> players = new LinkedHashMap<>();
        final List<UUID> order = new ArrayList<>();
        final Map<UUID, LooseTotem> totems = new LinkedHashMap<>();
        final Map<UUID, Integer> charges = new HashMap<>();
        boolean live = true;

        void put(TestClient client, ParticipantRole role, int life) {
            players.put(client.id(), TestParticipants.inRole(role, r -> Participant.of(client.id(), client.name(), d -> {
                d.role = r; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = life;
                d.monsterDeploymentSequence = role == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0;
            })));
            if (!order.contains(client.id())) order.add(client.id());
        }

        @Override public Optional<RoundSnapshot> committed() {
            if (!live) return Optional.empty();
            return Optional.of(new RoundSnapshot(roundId, 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                    0, 0, new LinkedHashMap<>(players), false, false, null, new RoundCommons(totems, 0), false, List.copyOf(order)));
        }

        @Override public int humanCharges(ServerPlayer player) { return charges.getOrDefault(player.getUUID(), 0); }
    }
}
