package dev.rushorrot.gametest;

import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;

/** Real server lifecycle and Brigadier wiring, with no game client or world entry. */
public final class RoundLifecycleGameTest {
    @GameTest(maxTicks = 400)
    public void lobbyLifecycleAndCommandWiring(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var command = server.getCommands().getDispatcher().getRoot().getChild("ror");
        test.assertTrue(command != null, "Competition command registered by mod initialization");
        for (String entry : new String[]{"status", "admin"}) {
            test.assertTrue(command.getChild(entry) != null, "Competition command entry exists: " + entry);
        }
        // Players enter by standing in the assembly circle; typed participation commands must not come back.
        for (String removed : new String[]{"join", "ready", "unready", "revive"}) {
            test.assertTrue(command.getChild(removed) == null, "No typed participation command: " + removed);
        }
        test.assertTrue(command.getChild("config") == null && command.getChild("retry-world") == null,
                "Operator entries live under /ror admin only");
        test.assertValueEqual(dispatch(server.createCommandSourceStack(), "ror status"), 1,
                "Read-only status dispatches on a real server");
        if (!RushOrRotProperties.competitionEnabled()) {
            test.assertTrue(RoundRuntime.sessionState(server).isEmpty(), "A switched-off runtime has no session");
            test.assertTrue(RoundRuntime.snapshot(server).isEmpty(), "Disabled runtime has no competition round");
            test.assertTrue(RoundRuntime.status(server).contains("已被服务端启动参数"), "Disabled status is explicit");
            test.succeed();
            return;
        }
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(
                        RoundRuntime.sessionState(server).orElseThrow() == RoundSession.State.OPEN,
                        "Enabled lifecycle durably opens the initial round: " + RoundRuntime.status(server)))
                .thenWaitUntil(() -> test.assertTrue(!RoundRuntime.mutationPending(server), "Initial durable writes drained"))
                .thenWaitUntil(() -> test.assertTrue(!RoundRuntime.snapshot(server).orElseThrow().cleanShutdown(),
                        "The first runtime tick durably marks the running process dirty"))
                .thenExecute(() -> {
                    var round = RoundRuntime.snapshot(server).orElseThrow();
                    test.assertTrue(round.phase() == RoundPhase.PREPARING || round.phase() == RoundPhase.WAITING
                            || round.phase() == RoundPhase.RECOVERY_REQUIRED, "Initial round prepares, waits, or retains an earlier crash marker");
                    test.assertTrue(!round.cleanShutdown(), "Running process was marked dirty before runtime opened");
                    test.assertValueEqual(round.challengeNanos(), 0L, "Worldless foundation has no race time");
                    test.assertTrue(round.participants().isEmpty(), "Worldless foundation has no participants");
                    test.assertValueEqual(dispatch(server.createCommandSourceStack(), "ror status"), 1,
                            "Status is available once the round opened");
                })
                .thenSucceed();
    }

    private static int dispatch(CommandSourceStack source, String command) {
        try { return source.getServer().getCommands().getDispatcher().execute(command, source); }
        catch (Exception error) { throw new IllegalStateException("GameTest command failed: " + command, error); }
    }
}
