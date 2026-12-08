package dev.hardrush.gametest;

import dev.hardrush.core.round.*;
import dev.hardrush.round.RoundRuntime;
import dev.hardrush.round.RoundSession;
import dev.hardrush.world.RoundWorldBundle;
import dev.hardrush.world.RoundWorldPaths;
import dev.hardrush.persistence.SqliteRoundStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;

/** Opt-in real runtime repair and release; closed-world recovery is injected, not a process crash claim. */
public final class RecoveryGameTest {
    @GameTest(maxTicks = 60000)
    public void failedStorageRepairsIntoAnAutomaticVoidAndRetiresLoadedAndAlreadyClosedWorlds(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.RECOVERY)) { test.succeed(); return; }
        var f = new Fixture(test);
        test.startSequence()
            .thenWaitUntil(() -> f.awaitReady(1))
            .thenExecute(() -> {
                f.session = f.service("SESSIONS", RoundSession.class);
                f.first = f.service("WORLDS", RoundWorldBundle.class);
                f.old = f.round();
                f.oldLevels = List.of(f.first.level(Level.OVERWORLD), f.first.level(Level.NETHER), f.first.level(Level.END));
                f.task = f.sql("CREATE TRIGGER fault_refuse_audit BEFORE INSERT ON admin_audits BEGIN SELECT RAISE(ABORT,'Injected recovery storage failure'); END");
            })
            .thenWaitUntil(() -> f.awaitIo())
            .thenExecute(() -> f.session.updateNextMode(f.old.rules().mode(), "fixture", "注入真实SQLite写入故障", f.reply::set))
            .thenWaitUntil(() -> f.awaitReply(false))
            .thenExecute(() -> {
                test.assertValueEqual(f.session.state(), RoundSession.State.FAILED, "Write failure freezes the real runtime");
                test.assertTrue(f.first.ready(), "Storage failure retains the three actual worlds");
            })
            // The server rechecks the storage on its own; the audit refusal still in place fails that recheck.
            .thenWaitUntil(() -> f.awaitStalled())
            .thenExecute(() -> {
                test.assertValueEqual(f.round().roundId(), f.old.roundId(), "An unrepaired storage never retires the round");
                f.task = f.sql("DROP TRIGGER fault_refuse_audit");
            })
            .thenWaitUntil(() -> f.awaitIo())
            // The next automatic recheck passes and the quarantined round it leaves is voided at once.
            .thenWaitUntil(() -> f.awaitReady(2))
            .thenExecute(() -> {
                f.assertReleased(f.first, f.oldLevels, f.old.roundId());
                f.second = f.service("WORLDS", RoundWorldBundle.class);
                f.closed = f.round();
                f.closedLevels = List.of(f.second.level(Level.OVERWORLD), f.second.level(Level.NETHER), f.second.level(Level.END));
                f.task = f.sql("CREATE TRIGGER fault_refuse_audit BEFORE INSERT ON admin_audits BEGIN SELECT RAISE(ABORT,'Injected recovery storage failure'); END");
            })
            .thenWaitUntil(() -> f.awaitIo())
            .thenExecute(() -> f.session.adapterFailure("模拟上一进程已关闭世界", new IllegalStateException("closed-world recovery fixture")))
            // Held failed by the refused recheck while the worlds close, as a previous process would have left them.
            .thenWaitUntil(() -> f.awaitStalled())
            .thenExecute(() -> f.task = f.second.saveAndClose().toCompletableFuture())
            .thenWaitUntil(() -> { f.second.tick(); f.awaitIo(); })
            .thenExecute(() -> {
                // Model the previous process's closed worlds without pretending this is a forced JVM exit.
                f.removeWorldService();
                f.task = f.sql("DROP TRIGGER fault_refuse_audit");
            })
            .thenWaitUntil(() -> { f.assertUnloaded(f.closedLevels); f.awaitIo(); })
            .thenWaitUntil(() -> { f.assertUnloaded(f.closedLevels); f.awaitReady(3); })
            .thenExecute(() -> {
                f.assertReleased(f.second, f.closedLevels, f.closed.roundId());
                f.task = CompletableFuture.runAsync(() -> {
                    try (var store = new SqliteRoundStore(f.database, "test")) {
                        var audits = store.audits(null, 10, 0);
                        test.assertValueEqual(audits.stream().map(a -> a.action()).toList(),
                                List.of("AUTO_VOID_RECOVERY", "RECHECK_STORAGE", "AUTO_VOID_RECOVERY", "RECHECK_STORAGE"),
                                "Only the server's two successful rechecks and two voids are audited");
                        test.assertValueEqual(store.history(10, 0).size(), 2, "Each retired round owns exactly one aborted history");
                        for (var row : store.history(10, 0)) {
                            test.assertValueEqual(row.result(), new RoundResult(RoundResult.Kind.ABORTED, null, RoundResult.UNRESUMABLE),
                                    "Unfinished rounds are voided by the server, never completed");
                            test.assertTrue(row.timingUncertain(), "Retired unfinished rounds remain uncertain");
                        }
                    } catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
                });
            })
            .thenWaitUntil(() -> f.awaitIo())
            .thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test; final MinecraftServer server; final Path root, database;
        final AtomicReference<RoundSession.Reply> reply = new AtomicReference<>();
        RoundSession session; RoundWorldBundle first, second; RoundSnapshot old, closed;
        List<ServerLevel> oldLevels, closedLevels; CompletableFuture<?> task;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            root = server.getWorldPath(LevelResource.ROOT); database = root.resolve(dev.hardrush.storage.RoundStoragePaths.DATABASE);
        }
        RoundSnapshot round() { return session.snapshot().orElseThrow(); }
        boolean awaitReady(long sequence) {
            pace();
            var s = service("SESSIONS", RoundSession.class);
            if (s != null && s.state() == RoundSession.State.FAILED) throw new IllegalStateException(RoundRuntime.status(server));
            test.assertTrue(s != null && s.state() == RoundSession.State.OPEN, "Runtime opens: " + RoundRuntime.status(server));
            var r = s.snapshot().orElseThrow();
            test.assertTrue(r.sequence() == sequence && r.phase() == RoundPhase.WAITING && !s.mutationPending(), "Expected round is prepared");
            return true;
        }
        boolean awaitReply(boolean success) {
            pace(); test.assertTrue(reply.get() != null, "IO reply completed");
            if (reply.get().success() != success) throw new IllegalStateException("Unexpected recovery result: " + reply.get().message());
            return true;
        }
        boolean awaitStalled() {
            pace(); test.assertTrue(session.state() == RoundSession.State.FAILED && dev.hardrush.storage.RecoveryRuntime.autoVoidStalled(server),
                    "The automatic storage recheck was refused: " + RoundRuntime.status(server));
            return true;
        }
        boolean awaitIo() {
            pace(); if (task.isCompletedExceptionally()) task.join(); test.assertTrue(task.isDone(), "Native/SQLite IO completed"); return true;
        }
        CompletableFuture<Void> sql(String sql) {
            return CompletableFuture.runAsync(() -> {
                try (var c = DriverManager.getConnection("jdbc:sqlite:" + database); var s = c.createStatement()) { s.execute(sql); }
                catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
            });
        }
        void assertUnloaded(List<ServerLevel> levels) {
            for (var level : levels) test.assertTrue(server.getLevel(level.dimension()) == null, "Previous native dimension is never reopened");
        }
        void assertReleased(RoundWorldBundle bundle, List<ServerLevel> levels, UUID id) {
            assertUnloaded(levels);
            test.assertValueEqual(bundle.state(), RoundWorldBundle.State.CLOSED, "Native world bundle closed");
            test.assertTrue(Files.isRegularFile(bundle.manifestPath()), "Retirement retains the original manifest");
            for (String dimension : List.of("overworld", "nether", "end")) {
                test.assertTrue(Files.isDirectory(RoundWorldPaths.world(root, id, dimension)), "Retirement retains the original world directory");
            }
        }
        <T> T service(String name, Class<T> type) {
            try { var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true); return type.cast(((Map<?, ?>) field.get(null)).get(server)); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void removeWorldService() {
            try { var field = RoundRuntime.class.getDeclaredField("WORLDS"); field.setAccessible(true); ((Map<?, ?>) field.get(null)).remove(server); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
    }
    private static void pace() {
        try { Thread.sleep(2); } catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }
}
