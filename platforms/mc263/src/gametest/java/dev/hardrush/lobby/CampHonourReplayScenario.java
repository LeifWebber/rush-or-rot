package dev.hardrush.lobby;

import com.mojang.authlib.GameProfile;
import dev.hardrush.core.record.HonourRoll;
import dev.hardrush.disguise.mixin.SharedFlagsAccessor;
import dev.hardrush.gametest.TestClient;
import dev.hardrush.gametest.TestTeardown;
import dev.hardrush.gametest.replay.RecordedPackets;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.replay.ReplayMixinPlugin;
import dev.hardrush.round.RoundRuntime;
import dev.hardrush.round.RoundSession;
import dev.hardrush.world.LobbyWorld;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.casual.arcade.replay.io.ReplayFormat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders;
import net.casual.arcade.replay.recorder.settings.SimpleRecorderSettings;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.scores.TeamColor;

/**
 * The campHonourReplay suite's scenario, which touches Arcade Replay: loaded only by {@link CampHonourReplayGameTest}
 * when the suite runs with the locked ServerReplay beside HardRush.
 */
final class CampHonourReplayScenario {
    private static final String REAL_TEAM = "hrtest_replay_real_team";
    private static final int GLOW_BIT = 1 << 6;

    private CampHonourReplayScenario() {}

    /**
     * Every snapshot of a Flashback replay filmed from a camp viewer puts the honoured names in the honour teams the
     * viewer's client is shown, with the look it was last sent, after the rejoin's own teams, which lose those names
     * for the viewer. Once the honour is gone from the viewer's client, a later snapshot has no honour team, and the
     * name is back in its operator team.
     */
    static void snapshotsKeepTheHonoursTheViewerSees(GameTestHelper test) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var client = new TestClient(server, new GameProfile(UUID.randomUUID(), "ReplayChamp"));
        var name = client.name();
        var honourTeam = CampHonourDisplay.TEAM_PREFIX + name;
        Path directory = server.getServerDirectory().resolve("camp-honour-replay").resolve(UUID.randomUUID().toString());
        var recorder = new AtomicReference<ReplayRecorder>();
        var removed = new AtomicBoolean();
        var shown = new AtomicReference<ClientboundSetPlayerTeamPacket.Parameters>();
        TestTeardown.atEnd(test, () -> {
            LobbyInteractions.get(server).ifPresent(router -> router.honours().useSource(null));
            var real = server.getScoreboard().getPlayerTeam(REAL_TEAM);
            if (real != null) server.getScoreboard().removePlayerTeam(real);
            client.close();
            var started = recorder.get();
            if (started == null) { removed.set(true); return; }
            RecordedPackets.forget(started);
            if (!started.getStopped()) started.stop(false).whenComplete((length, failure) -> delete(directory, removed));
        });
        var sequence = test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(RoundRuntime.sessionState(server).filter(s -> s == RoundSession.State.OPEN).isPresent()
                        && LobbyWorld.open(server).ready(), "Runtime bootstrap"));
        client.login(test, sequence)
                .thenExecute(client::acknowledge)
                .thenWaitUntil(() -> test.assertTrue(client.player() != null && PlayerProfiles.canMoveInLobby(client.player())
                        && LobbyWorld.isLobby((ServerLevel) client.player().level()), "The viewer stands in camp"))
                .thenExecute(() -> {
                    var scoreboard = server.getScoreboard();
                    var real = scoreboard.addPlayerTeam(REAL_TEAM);
                    real.setColor(Optional.of(TeamColor.RED));
                    scoreboard.addPlayerToTeam(name, real);
                    // The reigning champion, who sees their own gold name and star in camp.
                    roll(server, new HonourRoll(Map.of(client.id(), 1L), Optional.of(new HonourRoll.Crown(client.id(), UUID.randomUUID())), Set.of()));
                })
                .thenWaitUntil(() -> {
                    var parameters = lastParameters(client.packets(ClientboundSetPlayerTeamPacket.class), honourTeam);
                    test.assertTrue(parameters.map(p -> p.color().equals(Optional.of(TeamColor.GOLD))).orElse(false),
                            "The viewer's client is shown its gold honour team");
                    shown.set(parameters.orElseThrow());
                })
                .thenExecute(() -> {
                    recorder.set(ReplayPlayerRecorders.create(client.player(), directory, ReplayFormat.Flashback,
                            SimpleRecorderSettings.Companion.getDEFAULT()));
                    var written = RecordedPackets.watch(recorder.get());
                    test.assertTrue(recorder.get().start(ReplayRecorder.StartingMode.Start), "The recorder starts with its first snapshot");
                    assertHonoured(test, written, name, shown.get(), "the first snapshot");
                    // The outline needs nothing of the snapshot: its entity data passes the camp's rewrite like any other.
                    test.assertTrue(written.stream().anyMatch(p -> p instanceof ClientboundSetEntityDataPacket data
                            && data.id() == client.player().getId() && glows(data)), "The champion is outlined in the first snapshot");
                    written.clear();
                    // Pausing and resuming a Flashback recording opens a new chunk, which begins with a snapshot.
                    test.assertTrue(recorder.get().pause(false), "The recording pauses");
                    test.assertTrue(recorder.get().resume(), "The recording resumes in a new chunk");
                    assertHonoured(test, written, name, shown.get(), "a later chunk's snapshot");
                    roll(server, HonourRoll.EMPTY);
                })
                .thenWaitUntil(() -> test.assertTrue(client.packets(ClientboundSetPlayerTeamPacket.class).stream()
                        .anyMatch(p -> p.getName().equals(honourTeam) && p.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.REMOVE),
                        "The honour is taken back from the viewer's client"))
                .thenExecute(() -> {
                    var written = RecordedPackets.watch(recorder.get());
                    written.clear();
                    test.assertTrue(recorder.get().pause(false), "The recording pauses");
                    test.assertTrue(recorder.get().resume(), "The recording resumes in a new chunk");
                    var teams = teams(written);
                    test.assertTrue(teams.stream().noneMatch(p -> p.getName().startsWith(CampHonourDisplay.TEAM_PREFIX)),
                            "A snapshot after the honour was taken back has no honour team");
                    test.assertTrue(teams.stream().anyMatch(p -> p.getName().equals(REAL_TEAM) && p.getPlayers().contains(name)),
                            "And the rejoin puts the name back in its operator team");
                    RecordedPackets.forget(recorder.get());
                    recorder.get().stop(false).whenComplete((length, failure) -> delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    private static void roll(net.minecraft.server.MinecraftServer server, HonourRoll roll) {
        LobbyInteractions.get(server).orElseThrow().honours().useSource(() -> CompletableFuture.completedFuture(roll));
    }

    /**
     * {@code written} holds the operator's team without {@code name}, and after it exactly one honour team adding
     * {@code name} with the look the viewer's client was sent.
     */
    private static void assertHonoured(GameTestHelper test, List<Packet<?>> written, String name,
            ClientboundSetPlayerTeamPacket.Parameters shown, String where) {
        int lastReal = -1;
        int honour = -1;
        int honours = 0;
        for (int i = 0; i < written.size(); i++) {
            if (!(written.get(i) instanceof ClientboundSetPlayerTeamPacket team)) continue;
            if (team.getName().equals(REAL_TEAM)) {
                test.assertFalse(team.getPlayers().contains(name), "The operator's team in " + where + " leaves out the honoured name");
                lastReal = i;
            } else if (team.getName().equals(CampHonourDisplay.TEAM_PREFIX + name)) {
                test.assertTrue(team.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.ADD && team.getPlayers().contains(name),
                        "The honour team in " + where + " is created with the honoured name in it");
                test.assertValueEqual(team.getParameters().orElse(null), shown, "The honour team's look in " + where);
                honour = i;
                honours++;
            }
        }
        test.assertTrue(lastReal >= 0, "The operator's team is written into " + where);
        test.assertValueEqual(honours, 1, "Honour teams written into " + where);
        test.assertTrue(honour > lastReal, "The honour team comes after the operator's teams in " + where);
    }

    private static boolean glows(ClientboundSetEntityDataPacket data) {
        var flags = SharedFlagsAccessor.hardrush$sharedFlags().id();
        return data.packedItems().stream().anyMatch(value -> value.id() == flags && value.value() instanceof Byte bits && (bits & GLOW_BIT) != 0);
    }

    private static List<ClientboundSetPlayerTeamPacket> teams(List<Packet<?>> packets) {
        return packets.stream().filter(ClientboundSetPlayerTeamPacket.class::isInstance).map(ClientboundSetPlayerTeamPacket.class::cast).toList();
    }

    /** The look {@code team} was last given among {@code packets}, while it has not been removed since. */
    private static Optional<ClientboundSetPlayerTeamPacket.Parameters> lastParameters(List<ClientboundSetPlayerTeamPacket> packets, String team) {
        Optional<ClientboundSetPlayerTeamPacket.Parameters> last = Optional.empty();
        for (var packet : packets) {
            if (!packet.getName().equals(team)) continue;
            if (packet.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.REMOVE) last = Optional.empty();
            else if (packet.getParameters().isPresent()) last = packet.getParameters();
        }
        return last;
    }

    private static void delete(Path directory, AtomicBoolean removed) {
        try {
            if (Files.exists(directory)) {
                try (var paths = Files.walk(directory)) {
                    for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
                }
            }
            removed.set(true);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }
}
