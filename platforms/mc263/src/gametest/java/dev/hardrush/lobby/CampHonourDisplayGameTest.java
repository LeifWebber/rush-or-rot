package dev.hardrush.lobby;

import com.mojang.authlib.GameProfile;
import dev.hardrush.core.api.MonotonicClock;
import dev.hardrush.core.lobby.plan.Landing;
import dev.hardrush.core.record.HonourRoll;
import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.RoundPhase;
import dev.hardrush.core.round.RoundSnapshot;
import dev.hardrush.disguise.mixin.SharedFlagsAccessor;
import dev.hardrush.gametest.PacketBytes;
import dev.hardrush.gametest.TestClient;
import dev.hardrush.gametest.TestProperties;
import dev.hardrush.gametest.TestTeardown;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.round.RoundRuntime;
import dev.hardrush.round.RoundSession;
import dev.hardrush.view.ObserverView;
import dev.hardrush.world.LobbyWorld;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.TeamColor;

/**
 * What camp viewers see of the honour roll on the players themselves (issue #130): stars, gold and aqua names with
 * outlines, sparks, all from packets only, gone the moment a viewer leaves the camp world, and never breaking the
 * operator's own scoreboard teams. Native logins and a real hardcore round; only the roll is scripted.
 *
 * <p>Every client's team packets are replayed onto a vanilla {@link Scoreboard} the way the native client applies
 * them, so a removal the client would reject (and disconnect over) fails the test.
 */
public final class CampHonourDisplayGameTest {
    private static final String REAL_TEAM = "hrtest_real_team";
    private static final int GLOW_BIT = 1 << 6, SPRINT_BIT = 1 << 3, SNEAK_BIT = 1 << 1;

    @GameTest(maxTicks = 40000)
    public void honoursShowOnlyToCampViewers(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_HONOUR_DISPLAY)) { test.succeed(); return; }
        var f = new Fixture(test);
        TestTeardown.atEnd(test, f::close);
        test.onEachTick(() -> { if (f.clock != null) f.clock.accumulateAndGet(System.nanoTime(), Math::max); });
        var refs = new Object() { int data; int teams; ServerPlayer dead; };
        // A twice-crowned champion, a past winner, and a record holder who has won once and sits in an operator team.
        var first = new HonourRoll(Map.of(f.a.id(), 2L, f.b.id(), 1L, f.c.id(), 1L), Optional.of(new HonourRoll.Crown(f.a.id(), UUID.randomUUID())), Set.of(f.c.id()));
        // The past winner takes the title.
        var second = new HonourRoll(Map.of(f.a.id(), 2L, f.b.id(), 2L, f.c.id(), 1L), Optional.of(new HonourRoll.Crown(f.b.id(), UUID.randomUUID())), Set.of(f.c.id()));
        var sequence = test.startSequence()
                .thenWaitUntil(() -> f.await(RoundRuntime.sessionState(f.server).filter(s -> s == RoundSession.State.OPEN).isPresent()
                        && LobbyWorld.open(f.server).ready(), "Runtime bootstrap"))
                .thenExecute(f::bind);
        for (var peer : f.peers) peer.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle()
                        && f.peers.stream().allMatch(peer -> PlayerProfiles.canMoveInLobby(peer.player())), "Camp ready"))
                .thenExecute(() -> {
                    var scoreboard = f.server.getScoreboard();
                    var real = scoreboard.addPlayerTeam(REAL_TEAM);
                    real.setColor(Optional.of(TeamColor.RED));
                    scoreboard.addPlayerToTeam(f.c.client.name(), real);
                    for (var peer : f.peers) f.place(peer, Landing.CENTRAL);
                    f.roll(first);
                })
                .thenWaitUntil(() -> f.await(f.honours().current().equals(first)
                        && f.team(f.b, f.a) != null && f.team(f.b, f.c) != null && f.team(f.b, f.b) != null, "Honour teams shown"))
                .thenExecute(() -> {
                    for (var viewer : f.peers) {
                        var champion = f.team(viewer, f.a);
                        test.assertValueEqual(champion.getPlayerPrefix().getString(), "★2 ", "The champion's star counts the wins");
                        test.assertValueEqual(champion.getColor(), Optional.of(TeamColor.GOLD), "The champion's name is gold");
                        var past = f.team(viewer, f.b);
                        test.assertValueEqual(past.getPlayerPrefix().getString(), "★ ", "A single win is a bare star");
                        test.assertValueEqual(past.getColor(), Optional.<TeamColor>empty(), "A past winner keeps the plain name");
                        var record = f.team(viewer, f.c);
                        test.assertValueEqual(record.getColor(), Optional.of(TeamColor.AQUA), "The record holder's name is aqua");
                    }
                })
                // The champion's outline: every flag byte a camp viewer receives for the champion carries the glow bit.
                .thenWaitUntil(() -> f.await(f.lastFlags(f.c, f.a.player(), 0).map(bits -> (bits & GLOW_BIT) != 0).orElse(false),
                        "The champion's outline reaches a viewer"))
                .thenWaitUntil(() -> f.await(f.lastFlags(f.a, f.a.player(), 0).map(bits -> (bits & GLOW_BIT) != 0).orElse(false),
                        "The champion sees the outline on themselves"))
                .thenExecute(() -> {
                    // A server-side replay shows a viewer what it was sent a second time (ObserverView): nothing changes.
                    var viewer = f.b.player();
                    var subject = f.a.player();
                    var flags = SharedFlagsAccessor.hardrush$sharedFlags();
                    List<Packet<?>> shown = List.of(
                            new ClientboundSetEntityDataPacket(subject.getId(),
                                    List.of(SynchedEntityData.DataValue.create(flags, subject.getEntityData().get(flags)))),
                            new ClientboundBundlePacket(List.of(new ClientboundAddEntityPacket(subject.getId(), subject.getUUID(),
                                    subject.getX(), subject.getY(), subject.getZ(), subject.getXRot(), subject.getYRot(),
                                    EntityTypes.PLAYER, 0, Vec3.ZERO, subject.getYHeadRot()))),
                            ClientboundSetPlayerTeamPacket.createPlayerPacket(f.server.getScoreboard().getPlayerTeam(REAL_TEAM), f.c.client.name(),
                                    ClientboundSetPlayerTeamPacket.Action.ADD));
                    for (var packet : shown) {
                        var once = ObserverView.rewrite(viewer, packet);
                        test.assertTrue(once != packet, "The camp view changes " + packet.getClass().getSimpleName());
                        test.assertValueEqual(PacketBytes.of(f.server, ObserverView.rewrite(viewer, once)), PacketBytes.of(f.server, once),
                                "A second camp view keeps " + packet.getClass().getSimpleName());
                    }
                    refs.data = f.c.client.packets(ClientboundSetEntityDataPacket.class).size();
                    f.a.player().setSprinting(true);
                })
                .thenWaitUntil(() -> f.await(f.lastFlags(f.c, f.a.player(), refs.data).map(bits -> (bits & SPRINT_BIT) != 0).orElse(false),
                        "Sprinting resends the flags"))
                .thenExecute(() -> {
                    test.assertTrue((f.lastFlags(f.c, f.a.player(), refs.data).orElseThrow() & GLOW_BIT) != 0, "Still outlined while sprinting");
                    test.assertTrue(f.lastFlags(f.a, f.a.player(), 0).map(bits -> (bits & (GLOW_BIT | SPRINT_BIT)) == (GLOW_BIT | SPRINT_BIT)).orElse(false),
                            "The champion's own client keeps the outline through its sprint echo");
                    refs.data = f.c.client.packets(ClientboundSetEntityDataPacket.class).size();
                    f.a.player().setSprinting(false);
                    f.a.player().setShiftKeyDown(true);
                })
                .thenWaitUntil(() -> f.await(f.lastFlags(f.c, f.a.player(), refs.data).map(bits -> (bits & SNEAK_BIT) != 0).orElse(false),
                        "Sneaking resends the flags"))
                .thenExecute(() -> {
                    test.assertTrue((f.lastFlags(f.c, f.a.player(), refs.data).orElseThrow() & GLOW_BIT) != 0, "Still outlined while sneaking");
                    f.a.player().setShiftKeyDown(false);
                    test.assertFalse(f.a.player().hasGlowingTag() || f.a.player().isCurrentlyGlowing(), "The server never sets the real glow");
                    // The operator takes the record holder out of the team and puts it back while the honour shows.
                    var scoreboard = f.server.getScoreboard();
                    refs.teams = f.c.client.packets(ClientboundSetPlayerTeamPacket.class).size();
                    scoreboard.removePlayerFromTeam(f.c.client.name(), scoreboard.getPlayerTeam(REAL_TEAM));
                    scoreboard.addPlayerToTeam(f.c.client.name(), scoreboard.getPlayerTeam(REAL_TEAM));
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    for (var viewer : f.peers) {
                        test.assertTrue(viewer.client.connected(), "The viewer stays connected: " + viewer.client.name());
                        f.client(viewer); // replaying throws where the native client would disconnect
                        test.assertValueEqual(f.team(viewer, f.c).getColor(), Optional.of(TeamColor.AQUA), "Still in the honour team");
                    }
                    var operatorPackets = f.c.client.packets(ClientboundSetPlayerTeamPacket.class);
                    test.assertTrue(operatorPackets.subList(refs.teams, operatorPackets.size()).stream()
                            .filter(p -> p.getName().equals(REAL_TEAM)).allMatch(p -> p.getPlayers().isEmpty()),
                            "The operator's join and leave reach the viewer without the honoured name");
                    refs.data = f.c.client.packets(ClientboundSetEntityDataPacket.class).size();
                    f.roll(second);
                })
                // The title moves: the old champion's outline goes, the new one's comes.
                .thenWaitUntil(() -> f.await(f.honours().current().equals(second)
                        && f.lastFlags(f.c, f.a.player(), refs.data).map(bits -> (bits & GLOW_BIT) == 0).orElse(false)
                        && f.lastFlags(f.c, f.b.player(), refs.data).map(bits -> (bits & GLOW_BIT) != 0).orElse(false),
                        "The outline follows the title"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.team(f.c, f.a).getColor(), Optional.<TeamColor>empty(), "The former champion's name is plain");
                    test.assertValueEqual(f.team(f.c, f.a).getPlayerPrefix().getString(), "★2 ", "But keeps the wins");
                    test.assertValueEqual(f.team(f.c, f.b).getColor(), Optional.of(TeamColor.GOLD), "The new champion's name is gold");
                    f.roll(first);
                    // The record holder glides: sparks at its feet for the camp.
                    f.glide(f.c);
                    refs.data = f.b.client.packets(ClientboundLevelParticlesPacket.class).size();
                })
                .thenWaitUntil(() -> f.await(f.gliding(f.c) && f.honours().current().equals(first) && f.b.client.packets(ClientboundLevelParticlesPacket.class)
                        .stream().skip(refs.data).anyMatch(p -> p.particle().getType() == ParticleTypes.ELECTRIC_SPARK), "Sparks of a gliding record holder"))
                .thenExecute(() -> {
                    f.c.player().stopFallFlying();
                    f.place(f.c, Landing.CENTRAL);
                    f.place(f.a, Landing.RESTORE_READY);
                    f.place(f.c, Landing.RESTORE_READY);
                })
                // A real hardcore round: the champion and the record holder enter.
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.ready(f.c) && f.idle(), "Both prepare"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && f.idle()
                        && !PlayerProfiles.isLocked(f.a.player()) && !PlayerProfiles.isLocked(f.c.player())
                        && !LobbyWorld.isLobby(f.c.player().level()), "Both admitted"))
                .thenIdle(2)
                .thenExecute(() -> {
                    // Out of camp, the viewer's client is back to the server's own teams.
                    var client = f.client(f.c);
                    test.assertTrue(client.getPlayerTeams().stream().noneMatch(t -> t.getName().startsWith(CampHonourDisplay.TEAM_PREFIX)),
                            "No honour team is left on a round player's client");
                    test.assertValueEqual(name(client.getPlayersTeam(f.c.client.name())), REAL_TEAM, "Joined back to the operator's team");
                    refs.teams = f.c.client.packets(ClientboundSetPlayerTeamPacket.class).size();
                    // The camp still sees the round players' stars, without colour.
                    var champion = f.team(f.b, f.a);
                    test.assertValueEqual(champion.getPlayerPrefix().getString(), "★2 ", "The champion's star in the camp's TAB");
                    test.assertValueEqual(champion.getColor(), Optional.<TeamColor>empty(), "No gold out of camp");
                    test.assertValueEqual(f.team(f.b, f.c).getColor(), Optional.of(TeamColor.RED), "Out of camp the operator's colour shows");
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    var later = f.c.client.packets(ClientboundSetPlayerTeamPacket.class);
                    test.assertTrue(later.subList(refs.teams, later.size()).stream().noneMatch(p -> p.getName().startsWith(CampHonourDisplay.TEAM_PREFIX)),
                            "No honour team reaches a round player");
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
                    var seen = f.team(f.b, f.a);
                    test.assertValueEqual(seen.getPlayerPrefix().getString(), "★2 ", "A camp monster keeps its star in the TAB list");
                    test.assertTrue(PlayerProfiles.campHonourBody(monster), "But it is still in camp, where honours show");
                    test.assertValueEqual(seen.getColor(), Optional.of(TeamColor.GOLD), "And its gold name");
                    test.assertTrue(f.clientFlags(f.b, monster).map(bits -> (bits & GLOW_BIT) != 0).orElse(false), "And its outline: " + f.trace(f.b, monster));
                    test.assertTrue(f.team(f.a, f.a) != null, "The monster, back in the camp world, sees the stars again");
                })
                .thenSucceed();
    }

    private static String name(PlayerTeam team) { return team == null ? null : team.getName(); }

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
            a = new Peer("ShowChamp"); b = new Peer("ShowPast"); c = new Peer("ShowRecord");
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
                var boundary = dev.hardrush.core.round.RoundEngine.class.getDeclaredField("boundary"); boundary.setAccessible(true); boundary.set(engine, clock.get());
                var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true); field.set(session, (MonotonicClock) clock::get);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }

        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) { lastStage = stage; stageStarted = server.getTickCount(); System.out.println("Camp honour display stage: " + stage); }
            if (!condition && server.getTickCount() - stageStarted > 5000)
                throw new IllegalStateException("Camp honour display stage timed out: " + stage + "; " + RoundRuntime.status(server));
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }

        RoundSnapshot round() { return session.snapshot().orElseThrow(); }
        boolean idle() { return !session.mutationPending(); }
        dev.hardrush.core.round.Participant participant(Peer peer) { return round().participants().get(peer.id()); }
        boolean ready(Peer peer) { var p = participant(peer); return p != null && p.ready(); }
        CampHonourRoll honours() { return LobbyInteractions.get(server).orElseThrow().honours(); }
        void roll(HonourRoll roll) { honours().useSource(() -> CompletableFuture.completedFuture(roll)); }
        void place(Peer peer, Landing landing) { profiles.placeInLobby(peer.player(), landing); peer.client.acknowledge(); }

        /** Reports the body airborne, as a jumping client does, then asks to glide as the native client does. */
        void glide(Peer peer) {
            peer.client.move(Vec3.ZERO, peer.player().getYRot(), 0, false);
            var player = peer.player();
            player.connection.handlePlayerCommand(new ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
        }

        /** Keeps the body in the air: a glide may land between two spark checks. Always true, for chaining. */
        boolean gliding(Peer peer) {
            if (!peer.player().isFallFlying()) glide(peer);
            return true;
        }

        /**
         * The viewer's client scoreboard: every team packet it received, applied as the native client's
         * {@code handleSetPlayerTeamPacket} does. A removal from a team the name is not in throws here, as it would
         * disconnect the native client.
         */
        Scoreboard client(Peer viewer) {
            var scoreboard = new Scoreboard();
            for (var packet : viewer.client.packets(ClientboundSetPlayerTeamPacket.class)) {
                PlayerTeam team;
                if (packet.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.ADD) {
                    team = scoreboard.getPlayerTeam(packet.getName());
                    if (team == null) team = scoreboard.addPlayerTeam(packet.getName());
                } else {
                    team = scoreboard.getPlayerTeam(packet.getName());
                    if (team == null) continue;
                }
                var target = team;
                packet.getParameters().ifPresent(p -> {
                    target.setColor(p.color());
                    target.setPlayerPrefix(p.playerPrefix());
                    target.setPlayerSuffix(p.playerSuffix());
                });
                if (packet.getPlayerAction() == ClientboundSetPlayerTeamPacket.Action.ADD) {
                    for (var name : packet.getPlayers()) scoreboard.addPlayerToTeam(name, team);
                } else if (packet.getPlayerAction() == ClientboundSetPlayerTeamPacket.Action.REMOVE) {
                    for (var name : packet.getPlayers()) scoreboard.removePlayerFromTeam(name, team);
                }
                if (packet.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.REMOVE) scoreboard.removePlayerTeam(team);
            }
            return scoreboard;
        }

        /** The honour team the viewer's client puts {@code subject}'s name in, or null. */
        PlayerTeam team(Peer viewer, Peer subject) {
            var team = client(viewer).getPlayersTeam(subject.client.name());
            return team != null && team.getName().startsWith(CampHonourDisplay.TEAM_PREFIX) ? team : null;
        }

        /** The last shared flag byte the viewer received for the entity, among its entity data packets from {@code from} on. */
        Optional<Byte> lastFlags(Peer viewer, ServerPlayer subject, int from) {
            var id = SharedFlagsAccessor.hardrush$sharedFlags().id();
            var data = viewer.client.packets(ClientboundSetEntityDataPacket.class);
            Optional<Byte> last = Optional.empty();
            for (var packet : data.subList(Math.min(from, data.size()), data.size())) {
                if (packet.id() != subject.getId()) continue;
                for (var value : packet.packedItems()) if (value.id() == id && value.value() instanceof Byte bits) last = Optional.of(bits);
            }
            return last;
        }

        /**
         * The flag byte the viewer's client holds for the entity now: vanilla keeps a player's entity id across a
         * respawn, and every spawn of the id makes the client build a fresh entity, so only the flags since the last
         * spawn count (none sent means the default, 0). Empty while the client does not have the entity.
         */
        Optional<Byte> clientFlags(Peer viewer, ServerPlayer subject) {
            var flagsId = SharedFlagsAccessor.hardrush$sharedFlags().id();
            Optional<Byte> flags = Optional.empty();
            for (var packet : viewer.client.packets()) {
                if (packet instanceof ClientboundAddEntityPacket add && add.getId() == subject.getId()) flags = Optional.of((byte) 0);
                else if (packet instanceof ClientboundRemoveEntitiesPacket remove && remove.entityIds().contains(subject.getId())) flags = Optional.empty();
                else if (packet instanceof ClientboundSetEntityDataPacket data && data.id() == subject.getId() && flags.isPresent())
                    for (var value : data.packedItems()) if (value.id() == flagsId && value.value() instanceof Byte bits) flags = Optional.of(bits);
            }
            return flags;
        }

        /** What the viewer was told about the entity, for a failure message. */
        String trace(Peer viewer, ServerPlayer subject) {
            var out = new StringBuilder();
            var flagsId = SharedFlagsAccessor.hardrush$sharedFlags().id();
            for (var packet : viewer.client.packets()) {
                if (packet instanceof ClientboundAddEntityPacket add && add.getId() == subject.getId()) out.append(" add ").append(add.getType());
                else if (packet instanceof ClientboundRemoveEntitiesPacket remove && remove.entityIds().contains(subject.getId())) out.append(" remove");
                else if (packet instanceof ClientboundSetEntityDataPacket data && data.id() == subject.getId())
                    for (var value : data.packedItems()) if (value.id() == flagsId) out.append(" flags=").append(value.value());
            }
            return out.toString();
        }

        void close() {
            LobbyInteractions.get(server).ifPresent(router -> router.honours().useSource(null));
            var real = server.getScoreboard().getPlayerTeam(REAL_TEAM);
            if (real != null) server.getScoreboard().removePlayerTeam(real);
            peers.forEach(peer -> peer.client.close());
        }

        final class Peer {
            final TestClient client;
            Peer(String name) { client = new TestClient(server, new GameProfile(UUID.randomUUID(), name)); }
            UUID id() { return client.id(); }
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
