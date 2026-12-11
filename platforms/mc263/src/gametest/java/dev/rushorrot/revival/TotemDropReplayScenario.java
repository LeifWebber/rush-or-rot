package dev.rushorrot.revival;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.LooseTotem;
import dev.rushorrot.core.round.PauseReason;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.TotemPlace;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.gametest.replay.RecordedPackets;
import dev.rushorrot.replay.ReplayMixinPlugin;
import dev.rushorrot.round.RoundSession;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.casual.arcade.replay.io.ReplayFormat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders;
import net.casual.arcade.replay.recorder.settings.SimpleRecorderSettings;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.TeamColor;

/**
 * The replayCompat suite's scenario for the floor totems' glow team, which touches Arcade Replay: loaded only by
 * {@code ReplayCompatGameTest} when the suite runs with the locked ServerReplay beside Rush or Rot. The round runtime is
 * scripted through {@link TotemDrops.Access}, as in {@code TotemDropGameTest}: the suite runs no competition runtime.
 */
public final class TotemDropReplayScenario {
    private TotemDropReplayScenario() {}

    /**
     * Every snapshot of a Flashback replay filmed from a player the glow team was sent to holds that team as the
     * player's client holds it, gold, with the floor totems outlined so far; the server scoreboard never has it. A new
     * round sends the client the team anew without the old drops, and so does the next snapshot; once nothing keeps the
     * floor totems, a snapshot has no glow team at all.
     */
    public static void snapshotsKeepTheGlowTeamTheViewerHolds(GameTestHelper test) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var client = TestClient.named(server, "Totem");
        var filmed = client.place(test);
        var access = new Script();
        TotemDrops.configure(server, access);
        Path directory = server.getServerDirectory().resolve("replay-compat").resolve(UUID.randomUUID().toString());
        var started = new AtomicReference<ReplayRecorder>();
        var removed = new AtomicBoolean();
        var at = test.absoluteVec(new Vec3(1.5, 2, 1.5));
        var token = UUID.randomUUID();
        access.registry.put(token, new LooseTotem(UUID.randomUUID(), 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), 0,
                TotemDrops.corePlace(new TotemDrops.Place(test.getLevel(), at))));
        var drop = new ItemEntity[1];
        TestTeardown.atEnd(test, () -> {
            TotemDrops.unconfigure(server);
            if (drop[0] != null) drop[0].discard();
            var recorder = started.get();
            if (recorder == null) { removed.set(true); return; }
            RecordedPackets.forget(recorder);
            if (!recorder.getStopped()) recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
        });
        test.startSequence()
                .thenExecute(() -> {
                    TotemDrops.tick(server);
                    drop[0] = TotemDrops.spawn(new TotemDrops.Place(test.getLevel(), at), token, access.roundId);
                    drop[0].setNoGravity(true);
                    // The patrol puts the registered drop in the glow team, telling every client that has the team.
                    TotemDrops.patrol(server);
                    var member = drop[0].getStringUUID();
                    test.assertValueEqual(teams(client.packets()), Map.of(TotemDrops.TEAM, Set.of(member)),
                            "The filmed player's client holds the glow team with the drop in it");
                    test.assertTrue(server.getScoreboard().getPlayerTeam(TotemDrops.TEAM) == null, "The server scoreboard never has the team");
                    // Created only now: a created recorder takes the player's packets, and throws on them until started.
                    var recorder = ReplayPlayerRecorders.create(filmed, directory, ReplayFormat.Flashback, SimpleRecorderSettings.Companion.getDEFAULT());
                    started.set(recorder);
                    var written = RecordedPackets.watch(recorder);
                    test.assertTrue(recorder.start(ReplayRecorder.StartingMode.Start), "The recorder starts with its first snapshot");
                    assertRestated(test, written, client, "the first snapshot");
                    test.assertTrue(teams(written).get(TotemDrops.TEAM).contains(member), "The drop is outlined in the first snapshot");
                    written.clear();
                    // Pausing and resuming a Flashback recording opens a new chunk, which begins with a snapshot.
                    test.assertTrue(recorder.pause(false), "The recording pauses");
                    test.assertTrue(recorder.resume(), "The recording resumes in a new chunk");
                    assertRestated(test, written, client, "a later chunk's snapshot");

                    // A new round: the client is sent the team anew, without the last round's drop.
                    access.roundId = UUID.randomUUID();
                    access.registry.clear();
                    TotemDrops.tick(server);
                    test.assertValueEqual(teams(client.packets()), Map.of(TotemDrops.TEAM, Set.<String>of()),
                            "A new round leaves the client an empty glow team");
                    written.clear();
                    test.assertTrue(recorder.pause(false), "The recording pauses");
                    test.assertTrue(recorder.resume(), "The recording resumes in a new chunk");
                    assertRestated(test, written, client, "a new round's snapshot");

                    // Nothing keeps the floor totems any more: nothing to restate.
                    TotemDrops.unconfigure(server);
                    written.clear();
                    test.assertTrue(recorder.pause(false), "The recording pauses");
                    test.assertTrue(recorder.resume(), "The recording resumes in a new chunk");
                    test.assertTrue(teams(written).isEmpty(), "Without floor totems a snapshot has no glow team");
                    RecordedPackets.forget(recorder);
                    recorder.stop(false).whenComplete((length, failure) -> delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    /** {@code written} creates the glow team once, gold, with the members the client holds. */
    private static void assertRestated(GameTestHelper test, List<Packet<?>> written, TestClient client, String where) {
        var packets = written.stream().filter(p -> p instanceof ClientboundSetPlayerTeamPacket team && team.getName().equals(TotemDrops.TEAM))
                .map(ClientboundSetPlayerTeamPacket.class::cast).toList();
        test.assertValueEqual(packets.size(), 1, "Glow team packets in " + where);
        var team = packets.getFirst();
        test.assertTrue(team.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.ADD
                && team.getParameters().flatMap(ClientboundSetPlayerTeamPacket.Parameters::color).equals(Optional.of(TeamColor.GOLD)),
                "The glow team is created gold in " + where);
        test.assertValueEqual(teams(written), teams(client.packets()), "The glow team in " + where + " as the client holds it");
    }

    /** The glow team as {@code packets} leave it, with its members; absent once removed. */
    private static Map<String, Set<String>> teams(List<Packet<?>> packets) {
        var teams = new LinkedHashMap<String, Set<String>>();
        for (var packet : packets) {
            if (!(packet instanceof ClientboundSetPlayerTeamPacket team) || !team.getName().equals(TotemDrops.TEAM)) continue;
            if (team.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.REMOVE) { teams.remove(team.getName()); continue; }
            if (team.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.ADD) teams.put(team.getName(), new LinkedHashSet<>(team.getPlayers()));
            if (team.getPlayerAction() == ClientboundSetPlayerTeamPacket.Action.ADD) teams.get(team.getName()).addAll(team.getPlayers());
            if (team.getPlayerAction() == ClientboundSetPlayerTeamPacket.Action.REMOVE) teams.get(team.getName()).removeAll(team.getPlayers());
        }
        return teams;
    }

    /** A running round whose registry is {@link #registry}, and nothing else. */
    private static final class Script implements TotemDrops.Access {
        UUID roundId = UUID.randomUUID();
        final Map<UUID, LooseTotem> registry = new LinkedHashMap<>();

        @Override public Optional<RoundSnapshot> view() {
            return Optional.of(new RoundSnapshot(roundId, 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 0, 0,
                    Map.of(), false, false, null, new LinkedHashMap<>(registry), false, 0));
        }
        @Override public boolean open() { return true; }
        @Override public boolean collects(ServerPlayer player) { return false; }
        @Override public boolean hunts(ServerPlayer player) { return false; }
        @Override public void refresh(ServerPlayer player) {}
        @Override public void requestPickup(UUID round, UUID token, UUID player, int life, int sortie, Consumer<RoundSession.Reply> reply) {
            reply.accept(new RoundSession.Reply(false, "scripted"));
        }
        @Override public boolean saveInFlight(UUID token) { return false; }
        @Override public void relocate(UUID round, UUID token, TotemPlace place) {}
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
