package dev.rushorrot.lobby;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.gametest.replay.RecordedPackets;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.replay.ReplayMixinPlugin;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.casual.arcade.replay.io.ReplayFormat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders;
import net.casual.arcade.replay.recorder.settings.SimpleRecorderSettings;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundTabListPacket;
import net.minecraft.server.level.ServerLevel;

/**
 * The campReplay suite's scenario for the round runtime's player-list header and footer, which touches Arcade Replay:
 * loaded only by {@link CampReplayGameTest} when the suite runs with the locked ServerReplay beside Rush or Rot. The text
 * is sent to each connection only when it changes, so a snapshot, built from the server's state alone, never has it.
 */
final class TabListReplayScenario {
    private TabListReplayScenario() {}

    /** Every snapshot of a Flashback replay filmed from a camp player holds the header and footer its client was last sent. */
    static void snapshotsKeepThePlayerListTextTheViewerSees(GameTestHelper test) {
        var server = test.getLevel().getServer();
        test.assertTrue(ReplayMixinPlugin.active(), "The compatibility layer is active beside the locked ServerReplay");
        var client = new TestClient(server, new GameProfile(UUID.randomUUID(), "ReplayTab"));
        Path directory = server.getServerDirectory().resolve("camp-replay").resolve(UUID.randomUUID().toString());
        var recorder = new AtomicReference<ReplayRecorder>();
        var removed = new AtomicBoolean();
        TestTeardown.atEnd(test, () -> {
            client.close();
            var started = recorder.get();
            if (started == null) { removed.set(true); return; }
            RecordedPackets.forget(started);
            if (!started.getStopped()) started.stop(false).whenComplete((length, failure) -> CampHonourReplayScenario.delete(directory, removed));
        });
        var sequence = test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(RoundRuntime.sessionState(server).filter(s -> s == RoundSession.State.OPEN).isPresent()
                        && LobbyWorld.open(server).ready(), "Runtime bootstrap"));
        client.login(test, sequence)
                .thenExecute(client::acknowledge)
                .thenWaitUntil(() -> test.assertTrue(client.player() != null && PlayerProfiles.canMoveInLobby(client.player())
                        && LobbyWorld.isLobby((ServerLevel) client.player().level()), "The viewer stands in camp"))
                .thenWaitUntil(() -> test.assertFalse(client.packets(ClientboundTabListPacket.class).isEmpty(),
                        "The viewer's client is sent the round's header and footer"))
                .thenExecute(() -> {
                    recorder.set(ReplayPlayerRecorders.create(client.player(), directory, ReplayFormat.Flashback,
                            SimpleRecorderSettings.Companion.getDEFAULT()));
                    var written = RecordedPackets.watch(recorder.get());
                    test.assertTrue(recorder.get().start(ReplayRecorder.StartingMode.Start), "The recorder starts with its first snapshot");
                    assertRestated(test, written, client, "the first snapshot");
                    written.clear();
                    // Pausing and resuming a Flashback recording opens a new chunk, which begins with a snapshot.
                    test.assertTrue(recorder.get().pause(false), "The recording pauses");
                    test.assertTrue(recorder.get().resume(), "The recording resumes in a new chunk");
                    assertRestated(test, written, client, "a later chunk's snapshot");
                    RecordedPackets.forget(recorder.get());
                    recorder.get().stop(false).whenComplete((length, failure) -> CampHonourReplayScenario.delete(directory, removed));
                })
                .thenWaitUntil(() -> test.assertTrue(removed.get(), "The stopped recording is removed"))
                .thenSucceed();
    }

    /** {@code written} sets the header and footer once, to what the client was last sent. */
    private static void assertRestated(GameTestHelper test, List<Packet<?>> written, TestClient client, String where) {
        var restated = written.stream().filter(ClientboundTabListPacket.class::isInstance).map(ClientboundTabListPacket.class::cast).toList();
        test.assertValueEqual(restated.size(), 1, "Header and footer packets in " + where);
        var held = client.packets(ClientboundTabListPacket.class).getLast();
        test.assertValueEqual(restated.getFirst().header(), held.header(), "The header in " + where + " as the client holds it");
        test.assertValueEqual(restated.getFirst().footer(), held.footer(), "The footer in " + where + " as the client holds it");
    }
}
