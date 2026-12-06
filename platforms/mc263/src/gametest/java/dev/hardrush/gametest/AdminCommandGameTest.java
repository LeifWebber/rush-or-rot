package dev.hardrush.gametest;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.hardrush.core.config.GameMode;
import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.round.Participant;
import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.PauseReason;
import dev.hardrush.core.round.RoundPhase;
import dev.hardrush.core.round.RoundResult;
import dev.hardrush.core.round.RoundSnapshot;
import dev.hardrush.core.round.RoundSnapshotCodec;
import dev.hardrush.round.RoundSession;
import dev.hardrush.admin.AdminCommands;
import dev.hardrush.persistence.SnapshotWrite;
import dev.hardrush.persistence.SqliteRoundStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;

/** Headless native Brigadier permissions plus isolated SQLite direct execution. */
public final class AdminCommandGameTest {
    @GameTest(maxTicks = 100)
    public void registeredNativeCommandTreeSeparatesPlayerReadOperationsAndThreeOperatorLevels(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var source = server.createCommandSourceStack().withSuppressedOutput();
        var player = permission(source, 0);
        var reader = permission(source, 2);
        var admin = permission(source, 3);
        var owner = permission(source, 4);
        for (String command : new String[]{"hardrush status", "hardrush history"}) {
            parses(test, dispatcher, player, command, true);
        }
        for (String command : new String[]{"hardrush admin status", "hardrush admin rules",
                "hardrush admin audit current", "hardrush verify 1"}) {
            parses(test, dispatcher, player, command, false);
            parses(test, dispatcher, reader, command, true);
        }
        for (String command : new String[]{"hardrush admin start 测试原因", "hardrush admin abort 测试原因",
                "hardrush admin start", "hardrush admin next-mode normal",
                "hardrush admin retry-world 测试原因", "hardrush admin next-mode normal 测试原因",
                "hardrush admin recheck-storage 测试原因",
                "hardrush admin give Tester totem 3 测试补偿", "hardrush admin take Tester coins 2",
                "hardrush admin give all-monsters coins 5", "hardrush admin take Tester totem all",
                "hardrush admin take all-players totem all 清空", "hardrush admin take Monster coins all", "hardrush admin skip", "hardrush admin timer 10 调试",
                "hardrush admin pause", "hardrush admin resume 继续", "hardrush admin cooldown all-monsters clear",
                "hardrush admin cooldown Monster 30", "hardrush admin unlock Monster all",
                "hardrush admin unlock Monster Tester 原因", "hardrush admin shelter Tester end",
                "hardrush admin pull Tester", "hardrush admin disqualify Tester", "hardrush admin bounty Tester 5",
                "hardrush admin bounty all-humans 1 调试", "hardrush admin bounty Tester unlock"}) {
            parses(test, dispatcher, player, command, false);
            parses(test, dispatcher, reader, command, false);
            parses(test, dispatcher, admin, command, true);
            parses(test, dispatcher, owner, command, true);
        }
        for (String command : new String[]{"hardrush admin correct 1 5000 none 测试原因",
                "hardrush admin validate 1 测试原因", "hardrush admin void 1", "hardrush admin void 1 录像有问题",
                "hardrush admin unvoid 1", "hardrush admin season new 正式赛开始", "hardrush admin close-recovery 测试原因",
                "hardrush admin close-recovery", "hardrush admin recovery",
                "hardrush admin recovery yes " + UUID.randomUUID(), "hardrush admin recovery no " + UUID.randomUUID()}) {
            parses(test, dispatcher, player, command, false);
            parses(test, dispatcher, reader, command, false);
            parses(test, dispatcher, admin, command, false);
            parses(test, dispatcher, owner, command, true);
        }
        parses(test, dispatcher, owner, "hardrush admin confirm " + UUID.randomUUID(), false);
        parses(test, dispatcher, owner, "hardrush admin validate 1", true);
        // Retired duplicates: operator entries live under /hardrush admin only.
        for (String command : new String[]{"hardrush admin grant-revival Tester 3 测试补偿",
                "hardrush retry-world 测试原因", "hardrush config next-mode normal 测试原因",
                "hardrush admin give Tester totem 0", "hardrush admin give Tester totem all", "hardrush admin timer -1",
                "hardrush admin bounty Tester 0", "hardrush admin bounty Tester 6",
                // Ending a round or a season cannot be undone, so their reasons are mandatory.
                "hardrush admin abort", "hardrush admin season new"}) {
            parses(test, dispatcher, owner, command, false);
        }
        test.succeed();
    }

    @GameTest(maxTicks = 200)
    public void storageRepairAndRecoveryCloseExecuteDirectlyWithPermissionsAndAudit(GameTestHelper test) throws Exception {
        var server = test.getLevel().getServer();
        Path database = Files.createTempDirectory("hardrush-recovery-command-").toRealPath().resolve("rounds.sqlite");
        seedHistoricalFixture(database);
        var callbacks = new LinkedBlockingQueue<Runnable>(); var output = new RecordingSource();
        try (var session = RuntimeFixtures.session(database, () -> 0, callbacks::add)) {
            pumpUntil(test, callbacks, () -> session.state() == RoundSession.State.OPEN && !session.mutationPending());
            var commands = new AdminCommands(ignored -> session, ignored -> Optional.empty(), (ignored, failure) -> {});
            var dispatcher = new CommandDispatcher<CommandSourceStack>();
            dispatcher.register(commands.attach(Commands.literal("hardrush")));
            var source = server.createCommandSourceStack().withSource(output);
            var reader = permission(source, 2); var admin = permission(source, 3); var owner = permission(source, 4);
            session.adapterFailure("测试存储故障", new IllegalStateException("retain"));
            parses(test, dispatcher, reader, "hardrush admin recheck-storage 越权", false);
            test.assertValueEqual(session.state(), RoundSession.State.FAILED, "Denied repair leaves the failure intact");
            execute(dispatcher, admin, "hardrush admin recheck-storage 存储已修复");
            test.assertValueEqual(session.state(), RoundSession.State.RECHECKING, "One repair command starts rechecking directly");
            pumpUntil(test, callbacks, () -> session.state() != RoundSession.State.RECHECKING);
            test.assertValueEqual(session.snapshot().orElseThrow().phase(), RoundPhase.RECOVERY_REQUIRED, "Successful repair never resumes competition");
            test.assertTrue(session.competitionLocked(), "Repaired state remains quarantined");
            parses(test, dispatcher, admin, "hardrush admin close-recovery 越权", false);
            execute(dispatcher, owner, "hardrush admin close-recovery 审查后结束恢复轮");
            pumpUntil(test, callbacks, () -> !session.mutationPending());
            test.assertValueEqual(session.snapshot().orElseThrow().phase(), RoundPhase.ROTATING, "Decision awaits the separate world release gate");
            test.assertValueEqual(session.snapshot().orElseThrow().sequence(), 2L, "Decision alone does not create another round");
            execute(dispatcher, owner, "hardrush admin close-recovery 重复请求");
            test.assertValueEqual(query(test, callbacks, session.audits(null, 20, 0)).size(), 2, "Exactly repair and close are audited");
            test.assertFalse(output.hasTicketAfter(0), "Recovery commands never request confirmation");
        }
        test.succeed();
    }

    @GameTest(maxTicks = 200)
    public void rulesAndHistoryExecuteDirectlyWithPermissionsAndDurableResults(GameTestHelper test) throws Exception {
        var server = test.getLevel().getServer();
        Path database = Files.createTempDirectory("hardrush-admin-command-test-").toRealPath().resolve("rounds.sqlite");
        UUID historyId = seedHistoricalFixture(database);
        var callbacks = new LinkedBlockingQueue<Runnable>(); var output = new RecordingSource();
        try (var session = RuntimeFixtures.session(database, () -> 0, callbacks::add)) {
            pumpUntil(test, callbacks, () -> session.state() == RoundSession.State.OPEN && !session.mutationPending());
            var commands = new AdminCommands(ignored -> session, ignored -> Optional.empty(), (ignored, failure) -> {});
            var dispatcher = new CommandDispatcher<CommandSourceStack>();
            dispatcher.register(commands.attach(Commands.literal("hardrush")));
            var source = server.createCommandSourceStack().withSource(output);
            var reader = permission(source, 2); var admin = permission(source, 3); var owner = permission(source, 4);
            var oldRules = session.nextRules().orElseThrow();
            GameMode target = oldRules.mode() == GameMode.NORMAL ? GameMode.HARDCORE : GameMode.NORMAL;
            String targetName = target == GameMode.NORMAL ? "normal" : "hardcore";
            parses(test, dispatcher, reader, "hardrush admin next-mode " + targetName + " 越权", false);
            test.assertValueEqual(commands.nextMode(reader, targetName, "越权"), 0, "Alias handler also checks current permission");
            test.assertValueEqual(commands.nextMode(admin, targetName, " "), 0, "Blank reason remains invalid without tickets");
            test.assertValueEqual(session.nextRules().orElseThrow(), oldRules, "Denied requests preserve next rules");
            test.assertFalse(session.mutationPending(), "Denied requests start no SQLite mutation");
            execute(dispatcher, admin, "hardrush admin next-mode " + targetName + " 直接修改下轮");
            test.assertValueEqual(session.nextRules().orElseThrow(), oldRules, "Rules publish only after SQLite acknowledgement");
            execute(dispatcher, admin, "hardrush admin next-mode " + targetName + " 提交中重复请求");
            test.assertTrue(output.last().contains("上一项状态仍在提交"), "Concurrent rule command cannot duplicate pending write");
            pumpUntil(test, callbacks, () -> !session.mutationPending() && session.nextRules().orElseThrow().mode() == target);
            var rulesAudits = query(test, callbacks, session.audits(null, 20, 0));
            test.assertValueEqual(rulesAudits.size(), 1, "One direct rule command commits one audit");
            test.assertValueEqual(rulesAudits.getFirst().action(), "NEXT_RULES", "Actual execution persists its action");
            var original = query(test, callbacks, session.history(historyId)).orElseThrow();
            long oldEdition = original.edition(); UUID historicalPlayer = original.result().winner();
            test.assertFalse(original.trustedWinner(), "The fixture's winner has no first-dragon evidence");
            parses(test, dispatcher, admin, "hardrush admin correct " + historyId + " 5000 none 越权", false);
            int beforeCorrection = output.messages.size();
            // The runtime looks for every camp player's report again on this signal, so a new edition reaches them.
            var recordsChanged = new java.util.concurrent.atomic.AtomicInteger();
            session.onRecordsChanged(recordsChanged::incrementAndGet);
            execute(dispatcher, owner, "hardrush admin correct " + historyId + " 5000 none 直接修订成绩");
            pumpUntil(test, callbacks, () -> output.messages.size() > beforeCorrection
                    && output.last().contains("已持久化") && !session.mutationPending() && recordsChanged.get() >= 1);
            var struck = query(test, callbacks, session.history(historyId)).orElseThrow();
            test.assertValueEqual(struck.edition(), oldEdition + 1, "One correction directly persists a new book edition");
            test.assertValueEqual(struck.challengeMillis(), 5000L, "Correction commits its exact requested duration");
            test.assertFalse(struck.timingUncertain(), "An owner's correction states its time outright");
            test.assertTrue(struck.effectiveWinner().isEmpty() && !struck.leaderboardEligible(), "A correction to nobody crowns and ranks nobody");
            // The store refuses a winner who never took part, before anything is written.
            int beforeStranger = output.messages.size();
            execute(dispatcher, owner, "hardrush admin correct " + historyId + " 4000 " + UUID.randomUUID() + " 指定局外人");
            pumpUntil(test, callbacks, () -> output.messages.size() > beforeStranger && !session.mutationPending());
            test.assertValueEqual(query(test, callbacks, session.history(historyId)).orElseThrow().edition(), oldEdition + 1,
                    "A non-participant winner is refused");
            int beforeNamed = output.messages.size();
            execute(dispatcher, owner, "hardrush admin correct " + historyId + " 4000 " + historicalPlayer + " 人工核对录像");
            pumpUntil(test, callbacks, () -> output.messages.size() > beforeNamed
                    && output.last().contains("已持久化") && !session.mutationPending());
            var crowned = query(test, callbacks, session.history(historyId)).orElseThrow();
            test.assertValueEqual(crowned.edition(), oldEdition + 2, "The named correction persists the next edition");
            test.assertValueEqual(crowned.effectiveWinner(), Optional.of(historicalPlayer), "A named correction establishes its winner");
            test.assertTrue(!crowned.timingUncertain() && crowned.leaderboardEligible(), "An established, certain clear ranks");
            var board = query(test, callbacks, session.leaderboard(10, 0));
            test.assertTrue(board.size() == 1 && board.getFirst().round().roundId().equals(historyId)
                    && board.getFirst().challengeMillis() == 4000L, "The corrected clear is on the server-wide board");
            parses(test, dispatcher, admin, "hardrush admin validate " + historyId + " 越权", false);
            int beforeValidation = output.messages.size();
            execute(dispatcher, owner, "hardrush admin validate " + historyId + " 无可信首龙证据");
            pumpUntil(test, callbacks, () -> output.messages.size() > beforeValidation && !session.mutationPending());
            test.assertTrue(output.last().contains("不符合原始证据"), "Validation still refuses an original without first-dragon evidence");
            test.assertValueEqual(query(test, callbacks, session.history(historyId)).orElseThrow().edition(), oldEdition + 2,
                    "Rejected validation leaves the book edition unchanged");
            test.assertValueEqual(query(test, callbacks, session.audits(null, 20, 0)).size(), 3,
                    "Only the successful rule and correction writes are audited");
            // A void sets the clear aside: nobody's title, nothing on the board, the round itself kept.
            parses(test, dispatcher, admin, "hardrush admin void " + historyId + " 越权", false);
            int beforeVoid = output.messages.size();
            execute(dispatcher, owner, "hardrush admin void " + historyId);
            pumpUntil(test, callbacks, () -> output.messages.size() > beforeVoid && output.last().contains("已作废") && !session.mutationPending());
            var voided = query(test, callbacks, session.history(historyId)).orElseThrow();
            test.assertTrue(voided.voided() && voided.edition() == oldEdition + 3 && voided.effectiveWinner().isEmpty(),
                    "The void is the next edition and crowns nobody");
            test.assertTrue(query(test, callbacks, session.leaderboard(10, 0)).isEmpty(), "A voided clear leaves the board");
            test.assertTrue(query(test, callbacks, session.history(10, 0)).stream().anyMatch(r -> r.roundId().equals(historyId)),
                    "A voided round stays among the rounds");
            int beforeTwice = output.messages.size();
            execute(dispatcher, owner, "hardrush admin void " + historyId + " 再作废一次");
            pumpUntil(test, callbacks, () -> output.messages.size() > beforeTwice && !session.mutationPending());
            test.assertTrue(output.last().contains("已经作废"), "A voided round cannot be voided again");
            int beforeUnvoid = output.messages.size();
            execute(dispatcher, owner, "hardrush admin unvoid " + historyId + " 误操作");
            pumpUntil(test, callbacks, () -> output.messages.size() > beforeUnvoid && output.last().contains("已恢复") && !session.mutationPending());
            var restored = query(test, callbacks, session.history(historyId)).orElseThrow();
            test.assertTrue(!restored.voided() && restored.effectiveWinner().equals(Optional.of(historicalPlayer))
                    && restored.challengeMillis() == 4000L, "Restoring lands on the edition the void set aside");
            test.assertValueEqual(query(test, callbacks, session.leaderboard(10, 0)).size(), 1, "The restored clear ranks again");
            var voidAudits = query(test, callbacks, session.audits(historyId, 20, 0)).stream().map(a -> a.action()).toList();
            test.assertTrue(voidAudits.contains("VOID_RECORD") && voidAudits.contains("UNVOID_RECORD"), "Void and restore are audited");
            // A new season starts boards and titles afresh without losing a round.
            long first = dev.hardrush.core.record.Season.firstRoundStartedDuring(session.snapshot().orElseThrow());
            parses(test, dispatcher, admin, "hardrush admin season new 越权", false);
            int beforeSeason = output.messages.size();
            execute(dispatcher, owner, "hardrush admin season new 测试赛季");
            pumpUntil(test, callbacks, () -> output.messages.size() > beforeSeason && output.last().contains("赛季已开始") && !session.mutationPending());
            var seasons = query(test, callbacks, session.seasons());
            test.assertTrue(seasons.size() == 2 && seasons.getLast().firstSequence() == first, "The second season starts at the chosen round");
            test.assertTrue(query(test, callbacks, session.leaderboard(2, 10, 0)).isEmpty(), "The new season's board starts empty");
            test.assertValueEqual(query(test, callbacks, session.leaderboard(1, 10, 0)).size(), 1, "The old season's board is kept");
            test.assertFalse(output.hasTicketAfter(0), "Rule, correction and validation commands never request confirmation");
        }
        test.succeed();
    }

    @GameTest(maxTicks = 200)
    public void startAndAbortExecuteDirectlyAndStillRequireReadyAdapters(GameTestHelper test) throws Exception {
        var server = test.getLevel().getServer();
        Path database = Files.createTempDirectory("hardrush-start-abort-command-").toRealPath().resolve("rounds.sqlite");
        UUID player = UUID.randomUUID();
        var rules = RulesConfig.defaults().withMode(GameMode.NORMAL);
        var initial = new RoundSnapshot(UUID.randomUUID(), 1, 123, 0, rules, RoundPhase.WAITING, PauseReason.NOT_RUNNING,
                0, 0, Map.of(player, new Participant(player, "Human", ParticipantRole.LOBBY, true, true, 0, -1, 0, false)), true, false, null);
        try (var store = new SqliteRoundStore(database, "test")) {
            store.savePendingRules(rules.encode().getBytes(java.nio.charset.StandardCharsets.UTF_8), UUID.randomUUID(), "fixture");
            store.commit(new SnapshotWrite(initial.roundId(), -1, 0, RoundSnapshotCodec.encode(initial), UUID.randomUUID(), "ROUND_CREATED"));
        }
        var callbacks = new LinkedBlockingQueue<Runnable>(); var output = new RecordingSource();
        try (var session = RuntimeFixtures.session(database, () -> 0, callbacks::add)) {
            pumpUntil(test, callbacks, () -> session.state() == RoundSession.State.OPEN && !session.mutationPending());
            var commands = new AdminCommands(ignored -> session, ignored -> Optional.empty(), (ignored, failure) -> {});
            var dispatcher = new CommandDispatcher<CommandSourceStack>();
            dispatcher.register(commands.attach(Commands.literal("hardrush")));
            var source = server.createCommandSourceStack().withSource(output); var admin = permission(source, 3);
            execute(dispatcher, admin, "hardrush admin start 适配器未就绪");
            test.assertFalse(session.mutationPending(), "Unready adapters reject direct start");
            test.assertValueEqual(session.snapshot().orElseThrow().phase(), RoundPhase.WAITING, "Rejected start preserves phase");
            session.adaptersReady(initial.roundId()); pumpUntil(test, callbacks, () -> !session.mutationPending());
            session.onOnline(player, "Human", true); pumpUntil(test, callbacks, () -> !session.mutationPending());
            execute(dispatcher, admin, "hardrush admin start 直接提前开赛");
            pumpUntil(test, callbacks, () -> !session.mutationPending());
            test.assertValueEqual(session.snapshot().orElseThrow().phase(), RoundPhase.RUNNING, "One start command begins the round");
            execute(dispatcher, admin, "hardrush admin abort 直接中止");
            test.assertTrue(session.competitionLocked(), "Abort locks competition at command acceptance");
            pumpUntil(test, callbacks, () -> !session.mutationPending());
            test.assertValueEqual(session.snapshot().orElseThrow().phase(), RoundPhase.ROTATING, "One abort command starts safe rotation");
            var audits = query(test, callbacks, session.audits(initial.roundId(), 20, 0));
            test.assertValueEqual(audits.size(), 2, "Start and abort each commit one audit");
            test.assertFalse(output.hasTicketAfter(0), "Start and abort never request confirmation");
        }
        test.succeed();
    }

    @GameTest(maxTicks = 200)
    public void retryWorldExecutesDirectlyAfterItsAuditAndPreservesRoundIdentity(GameTestHelper test) throws Exception {
        var server = test.getLevel().getServer();
        Path database = Files.createTempDirectory("hardrush-retry-command-").toRealPath().resolve("rounds.sqlite");
        seedHistoricalFixture(database);
        var callbacks = new LinkedBlockingQueue<Runnable>(); var output = new RecordingSource();
        var retries = new java.util.concurrent.atomic.AtomicInteger();
        try (var session = RuntimeFixtures.session(database, () -> 0, callbacks::add)) {
            pumpUntil(test, callbacks, () -> session.state() == RoundSession.State.OPEN && !session.mutationPending());
            var round = session.snapshot().orElseThrow();
            var commands = new AdminCommands(ignored -> session, ignored -> Optional.of("测试世界准备失败"),
                    (ignored, failure) -> retries.incrementAndGet());
            var dispatcher = new CommandDispatcher<CommandSourceStack>();
            dispatcher.register(commands.attach(Commands.literal("hardrush")));
            var source = server.createCommandSourceStack().withSource(output); var admin = permission(source, 3);
            test.assertValueEqual(commands.current(permission(source, 2), dev.hardrush.core.admin.AdminAction.RETRY, "越权"), 0,
                    "Legacy retry handler also checks permission");
            execute(dispatcher, admin, "hardrush admin retry-world 直接重试原世界");
            test.assertValueEqual(retries.get(), 0, "Adapter cannot retry before the durable audit callback");
            pumpUntil(test, callbacks, () -> !session.mutationPending());
            test.assertValueEqual(retries.get(), 1, "One retry command directly invokes the adapter once");
            test.assertValueEqual(session.snapshot().orElseThrow().roundId(), round.roundId(), "Retry preserves round identity");
            test.assertValueEqual(session.snapshot().orElseThrow().seed(), round.seed(), "Retry preserves seed");
            test.assertValueEqual(query(test, callbacks, session.audits(round.roundId(), 20, 0)).getFirst().action(), "RETRY_WORLD",
                    "Retry records its durable intent");
            test.assertFalse(output.hasTicketAfter(0), "Retry never requests confirmation");
        }
        test.succeed();
    }

    @GameTest(maxTicks = 200)
    public void revivalGrantAppliesDirectlyWithPermissionAndAtomicAudit(GameTestHelper test) throws Exception {
        var server = test.getLevel().getServer();
        Path database = Files.createTempDirectory("hardrush-admin-revival-").toRealPath().resolve("rounds.sqlite");
        UUID roundId = UUID.randomUUID(), target = UUID.randomUUID(), human = UUID.randomUUID();
        var rules = RulesConfig.defaults().withMode(GameMode.HARDCORE);
        var initial = new RoundSnapshot(roundId, 1, 123, 0, rules, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                0, 0, Map.of(target, new Participant(target, "Monster", ParticipantRole.MONSTER_LOBBY, false, false, 0, 0, 1, false),
                        human, new Participant(human, "Human", ParticipantRole.HUMAN_ACTIVE, false, false, 0, 0, 1, false)),
                true, false, null);
        try (var store = new SqliteRoundStore(database, "test")) {
            store.savePendingRules(rules.encode().getBytes(java.nio.charset.StandardCharsets.UTF_8), UUID.randomUUID(), "fixture");
            store.commit(new SnapshotWrite(roundId, -1, 0, RoundSnapshotCodec.encode(initial), UUID.randomUUID(), "ROUND_CREATED"));
        }
        var callbacks = new LinkedBlockingQueue<Runnable>();
        var output = new RecordingSource();
        try (var session = RuntimeFixtures.session(database, () -> 0, callbacks::add)) {
            pumpUntil(test, callbacks, () -> session.state() == RoundSession.State.OPEN && !session.mutationPending());
            session.adaptersReady(roundId);
            pumpUntil(test, callbacks, () -> !session.mutationPending());
            var commands = new AdminCommands(ignored -> session, ignored -> Optional.empty(), (ignored, failure) -> {});
            var dispatcher = new CommandDispatcher<CommandSourceStack>();
            dispatcher.register(commands.attach(Commands.literal("hardrush")));
            var source = server.createCommandSourceStack().withSource(output);
            var admin = permission(source, 3);
            var reader = permission(source, 2);
            parses(test, dispatcher, admin, "hardrush admin give Monster totem 0 测试", false);
            parses(test, dispatcher, admin, "hardrush admin give Monster totem -1 测试", false);
            execute(dispatcher, admin, "hardrush admin give Unknown totem 1 测试");
            test.assertTrue(output.last().contains("玩家不存在"), "Unknown target is rejected");
            parses(test, dispatcher, reader, "hardrush admin give Monster totem 3 越权", false);
            int firstMessage = output.messages.size();
            execute(dispatcher, admin, "hardrush admin give Monster totem 3 管理补偿");
            test.assertFalse(output.hasTicketAfter(firstMessage), "Grant command never issues a confirmation ticket");
            test.assertValueEqual(session.snapshot().orElseThrow().participants().get(target).revivalCharges(), 0,
                    "Credits publish only after the SQLite callback");
            execute(dispatcher, admin, "hardrush admin give Monster totem 3");
            test.assertTrue(output.last().contains("上一项状态仍在提交"), "Concurrent grant cannot duplicate a pending write");
            pumpUntil(test, callbacks, () -> !session.mutationPending());
            test.assertValueEqual(session.snapshot().orElseThrow().participants().get(target).revivalCharges(), 3,
                    "One command directly grants exact credits to an offline monster");
            test.assertTrue(output.last().contains("Monster") && output.last().contains("已发放 3 个复生图腾"),
                    "Success identifies the target and committed amount");
            test.assertTrue(session.snapshot().orElseThrow().timingUncertain(), "Admin intervention marks the round uncertain");
            execute(dispatcher, admin, "hardrush admin take Monster totem 4 超额收回");
            test.assertTrue(output.last().contains("不能超过"), "Taking more than the balance is refused");
            execute(dispatcher, admin, "hardrush admin give " + target + " totem 2 追加补偿");
            pumpUntil(test, callbacks, () -> !session.mutationPending());
            test.assertValueEqual(session.snapshot().orElseThrow().participants().get(target).revivalCharges(), 5,
                    "Another direct UUID command adds to the latest balance");
            execute(dispatcher, admin, "hardrush admin take Monster totem 1");
            pumpUntil(test, callbacks, () -> !session.mutationPending());
            test.assertValueEqual(session.snapshot().orElseThrow().participants().get(target).revivalCharges(), 4,
                    "Taking back lowers the balance");
            execute(dispatcher, admin, "hardrush admin take Human totem all");
            test.assertTrue(output.last().contains("Human 身上没有复生图腾"), "Clearing a target holding none is refused");
            execute(dispatcher, admin, "hardrush admin take Monster totem all 清空");
            pumpUntil(test, callbacks, () -> !session.mutationPending());
            test.assertValueEqual(session.snapshot().orElseThrow().participants().get(target).revivalCharges(), 0,
                    "Clearing takes the whole balance without the operator naming it");
            test.assertTrue(output.last().contains("已收回 4 个复生图腾，剩余 0 个"), "Clearing reports the amount it took");
            execute(dispatcher, admin, "hardrush admin take Monster totem all");
            test.assertTrue(output.last().contains("身上没有复生图腾"), "Clearing an empty balance is refused before any write");
            execute(dispatcher, admin, "hardrush admin take all-players totem all");
            test.assertTrue(output.last().contains("分组里没有人持有复生图腾"), "A group holding nothing is refused as a whole");
            test.assertFalse(output.hasTicketAfter(firstMessage), "No adjustment requires confirm");
            var audits = query(test, callbacks, session.audits(roundId, 20, 0));
            test.assertValueEqual(audits.size(), 4, "Only the four successful adjustments are audited");
            test.assertTrue(audits.stream().allMatch(a -> a.action().equals("REVIVAL_ADJUST") && a.afterValue().contains("player=" + target)),
                    "Audit records the target and resulting balance");
            test.assertTrue(audits.stream().anyMatch(a -> a.reason().equals(AdminCommands.DEFAULT_REASON)),
                    "A command without a reason is audited with the default one");
        }
        test.succeed();
    }

    /** docs/plan/管理员命令与面板.md 2: coins, cooldowns, locks, pause and phase refusals, and a group batch. */
    @GameTest(maxTicks = 300)
    public void raceAdjustmentsCommitWithAuditAndGroupsRunOneCommitPerTick(GameTestHelper test) throws Exception {
        var server = test.getLevel().getServer();
        Path database = Files.createTempDirectory("hardrush-admin-adjust-").toRealPath().resolve("rounds.sqlite");
        UUID roundId = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID(), human = UUID.randomUUID();
        var rules = RulesConfig.defaults().withMode(GameMode.HARDCORE);
        long lock = 45_000_000_000L;
        var initial = new RoundSnapshot(roundId, 1, 123, 0, rules, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                0, 0, Map.of(first, monster(first, "First", Map.of(human, lock)), second, monster(second, "Second", Map.of()),
                        human, new Participant(human, "Human", ParticipantRole.HUMAN_ACTIVE, false, false, 0, 0, 1, false)),
                true, false, null);
        try (var store = new SqliteRoundStore(database, "test")) {
            store.savePendingRules(rules.encode().getBytes(java.nio.charset.StandardCharsets.UTF_8), UUID.randomUUID(), "fixture");
            store.commit(new SnapshotWrite(roundId, -1, 0, RoundSnapshotCodec.encode(initial), UUID.randomUUID(), "ROUND_CREATED"));
        }
        var callbacks = new LinkedBlockingQueue<Runnable>();
        var output = new RecordingSource();
        var session = RuntimeFixtures.session(database, () -> 0, callbacks::add);
        pumpUntil(test, callbacks, () -> session.state() == RoundSession.State.OPEN && !session.mutationPending());
        session.adaptersReady(roundId);
        pumpUntil(test, callbacks, () -> !session.mutationPending());
        var commands = new AdminCommands(ignored -> session, ignored -> Optional.empty(), (ignored, failure) -> {});
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.register(commands.attach(Commands.literal("hardrush")));
        var admin = permission(server.createCommandSourceStack().withSource(output), 3);
        java.util.function.Function<UUID, Participant> now = id -> session.snapshot().orElseThrow().participants().get(id);
        java.util.function.Consumer<String> run = command -> {
            execute(dispatcher, admin, command);
            try { pumpUntil(test, callbacks, () -> !session.mutationPending()); } catch (Exception e) { throw new IllegalStateException(e); }
        };

        run.accept("hardrush admin give First coins 5");
        test.assertValueEqual(now.apply(first).wallet().coins(), 15, "Coins are credited");
        run.accept("hardrush admin take First coins 20 超额");
        test.assertTrue(output.last().contains("不能超过"), "Taking more coins than held is refused");
        run.accept("hardrush admin give Human coins 1");
        test.assertTrue(output.last().contains("只有怪物"), "Humans hold no coins");
        run.accept("hardrush admin cooldown First clear");
        test.assertValueEqual(now.apply(first).monsterCooldownNanos(), 0L, "Deployment cooldown cleared");
        run.accept("hardrush admin unlock First all");
        test.assertTrue(now.apply(first).huntLocks().isEmpty(), "Defeat locks lifted");
        run.accept("hardrush admin unlock Second all");
        test.assertTrue(output.last().contains("没有对应的击败锁定"), "Nothing to lift is refused");
        run.accept("hardrush admin shelter Human end");
        test.assertTrue(output.last().contains("没有初入荒野"), "An opening entrant has no shelter to end");
        run.accept("hardrush admin bounty Human 4 调试");
        test.assertValueEqual(now.apply(human).threat().lockedStars(), 4, "The bounty is locked");
        run.accept("hardrush admin bounty First 3");
        test.assertTrue(output.last().contains("只有挑战中的人类"), "A monster has no bounty");
        run.accept("hardrush admin bounty Human unlock");
        test.assertFalse(now.apply(human).threat().locked(), "The lock is lifted");
        run.accept("hardrush admin bounty Human unlock");
        test.assertTrue(output.last().contains("没有锁定"), "Nothing to lift is refused");
        run.accept("hardrush admin skip");
        test.assertTrue(output.last().contains("abort"), "A running race has nothing to skip and points to abort");
        run.accept("hardrush admin timer 10");
        test.assertTrue(output.last().contains("没有可以调整的倒计时"), "A running race has no phase timer");
        run.accept("hardrush admin pause 调试");
        test.assertTrue(session.snapshot().orElseThrow().adminPaused(), "Paused");
        run.accept("hardrush admin pause");
        test.assertTrue(output.last().contains("已经处于暂停"), "Pausing twice is refused");
        run.accept("hardrush admin resume");
        test.assertFalse(session.snapshot().orElseThrow().adminPaused(), "Resumed");
        test.assertTrue(session.snapshot().orElseThrow().timingUncertain(), "Race adjustments mark the record for review");

        // A group commits one participant at a time, each on a later tick than the previous commit.
        execute(dispatcher, admin, "hardrush admin give all-monsters coins 2 分组补偿");
        pumpUntil(test, callbacks, () -> !session.mutationPending());
        test.runAfterDelay(20, () -> {
            try {
                pumpUntil(test, callbacks, () -> now.apply(second).wallet().coins() == 12 && !session.mutationPending());
                test.assertValueEqual(now.apply(first).wallet().coins(), 17, "The group reached the first monster");
                var audits = query(test, callbacks, session.audits(roundId, 50, 0));
                test.assertValueEqual(audits.stream().filter(a -> a.action().equals("COINS_ADJUST")).count(), 3L,
                        "One audit per committed coin adjustment");
                test.assertTrue(audits.stream().anyMatch(a -> a.action().equals("PAUSE"))
                        && audits.stream().anyMatch(a -> a.action().equals("RESUME"))
                        && audits.stream().anyMatch(a -> a.action().equals("DEPLOY_COOLDOWN"))
                        && audits.stream().anyMatch(a -> a.action().equals("HUNT_UNLOCK")), "Every adjustment is audited");
                test.assertValueEqual(audits.stream().filter(a -> a.action().equals("BOUNTY_LOCK")).count(), 2L,
                        "Locking and lifting a bounty are both audited");
                var page = text(dev.hardrush.admin.AdminPages.audit("本轮管理审计", "current", audits, 1, "main", actor -> "Admin",
                        session.snapshot().orElseThrow()));
                test.assertTrue(page.contains("锁定悬赏（Human 悬赏 ★☆☆☆☆→★★★★☆）"), "The audit page tells whose bounty moved and how: " + page);
                execute(dispatcher, admin, "hardrush admin take First coins all");
                pumpUntil(test, callbacks, () -> !session.mutationPending());
                test.assertValueEqual(now.apply(first).wallet().coins(), 0, "A named clear empties the wallet");
                // Clearing a group takes each member's own balance at its own step and skips an empty one.
                execute(dispatcher, admin, "hardrush admin take all-monsters coins all 清空");
                pumpUntil(test, callbacks, () -> !session.mutationPending());
            } catch (Exception error) { throw new IllegalStateException(error); }
            test.runAfterDelay(20, () -> {
                try {
                    pumpUntil(test, callbacks, () -> now.apply(second).wallet().coins() == 0 && !session.mutationPending());
                    test.assertTrue(output.messages.stream().anyMatch(m -> m.equals("First：身上已经没有怪物币，已跳过。")),
                            "The group skips the empty wallet and says so");
                    var audits = query(test, callbacks, session.audits(roundId, 50, 0));
                    test.assertValueEqual(audits.stream().filter(a -> a.action().equals("COINS_ADJUST")).count(), 5L,
                            "Only the wallets actually emptied are audited");
                    session.close();
                } catch (Exception error) { throw new IllegalStateException(error); }
                test.succeed();
            });
        });
    }

    /** Every panel dialog encodes through the vanilla packet codec a client decodes, in each state it can show. */
    @GameTest
    public void panelDialogsEncodeAsAVanillaClientReceivesThem(GameTestHelper test) {
        var server = test.getLevel().getServer();
        UUID roundId = UUID.randomUUID(), human = UUID.randomUUID(), monster = UUID.randomUUID(), late = UUID.randomUUID();
        var rules = RulesConfig.defaults().withMode(GameMode.HARDCORE);
        var players = new java.util.LinkedHashMap<UUID, Participant>();
        players.put(human, new Participant(human, "Human", ParticipantRole.HUMAN_ACTIVE, true, false, 0, 0, 1, false));
        players.put(late, new Participant(late, "Late", ParticipantRole.HUMAN_ACTIVE, true, false, 0, 50, 1, false));
        players.put(monster, monster(monster, "Monster", Map.of(human, 45_000_000_000L)));
        var live = new RoundSnapshot(roundId, 1, 123, 0, rules, RoundPhase.RUNNING, PauseReason.NONE, 5, 0, players, false, true, null);
        var rescue = new RoundSnapshot(roundId, 1, 123, 0, rules, RoundPhase.RESCUE, PauseReason.ADMIN, 5, 30_000_000_000L,
                players, false, true, null, Map.of(), true, 0);
        var dialogs = new ArrayList<net.minecraft.server.dialog.Dialog>();
        for (var round : java.util.List.of(live, rescue)) {
            dialogs.add(dev.hardrush.admin.AdminPages.main(main(round, Optional.empty(), true)));
            dialogs.add(dev.hardrush.admin.AdminPages.timer(round));
            dialogs.add(dev.hardrush.admin.AdminPages.players(round, p -> p.id() != late));
            for (var p : round.participants().values()) {
                dialogs.add(dev.hardrush.admin.AdminPages.player(round, round, p, true, p.id().equals(human)));
            }
            dialogs.add(dev.hardrush.admin.AdminPages.bounty(round, round.participants().get(human)));
        }
        test.assertTrue(labels(dev.hardrush.admin.AdminPages.player(live, live, players.get(human), true, false)).contains("悬赏星级…")
                && !labels(dev.hardrush.admin.AdminPages.player(live, live, players.get(monster), true, false)).contains("悬赏星级…"),
                "Only a racing human offers its bounty");
        test.assertFalse(labels(dev.hardrush.admin.AdminPages.bounty(live, players.get(human))).contains("解除锁定"), "Nothing to lift yet");
        var lockedPlayers = new java.util.LinkedHashMap<>(players);
        lockedPlayers.put(human, new Participant(human, "Human", ParticipantRole.HUMAN_ACTIVE, true, false, 0, 0, 1, 0,
                dev.hardrush.core.round.MonsterRole.ZOMBIE, dev.hardrush.core.round.MonsterDimension.OVERWORLD, 0, 0, Map.of(),
                dev.hardrush.core.round.MonsterWallet.EMPTY, 0, false, new dev.hardrush.core.round.HumanThreat(1, 0, 0, java.util.Set.of(), 5)));
        var locked = new RoundSnapshot(roundId, 1, 123, 0, rules, RoundPhase.RUNNING, PauseReason.NONE, 5, 0, lockedPlayers, false, true, null);
        var lockedPage = dev.hardrush.admin.AdminPages.bounty(locked, lockedPlayers.get(human));
        test.assertTrue(labels(lockedPage).contains("解除锁定") && text(lockedPage).contains("★★★★★（已锁定）"),
                "A locked bounty can be lifted: " + text(lockedPage));
        test.assertTrue(text(dev.hardrush.admin.AdminPages.player(locked, locked, lockedPlayers.get(human), true, false))
                .contains("悬赏 ★★★★★ · 威胁 0 · 已锁定 · 头号悬赏"), "The player page shows the lock");
        dialogs.add(lockedPage);
        var waiting = new RoundSnapshot(roundId, 1, 123, 0, rules, RoundPhase.WAITING, PauseReason.NOT_RUNNING, 0, 0,
                Map.of(human, new Participant(human, "Human", ParticipantRole.LOBBY, true, false, 0, -1, 0, false)), false, false, null);
        dialogs.add(dev.hardrush.admin.AdminPages.main(main(waiting, Optional.empty(), false)));
        dialogs.add(dev.hardrush.admin.AdminPages.player(waiting, waiting, waiting.participants().get(human), true, false));
        // 二期: every fault the panel can show, each recovery step, and the new confirmation and record pages.
        var quarantined = new RoundSnapshot(roundId, 1, 123, 0, rules, RoundPhase.RECOVERY_REQUIRED, PauseReason.NONE, 5, 0, players, false, true, null);
        var faults = new java.util.ArrayList<Optional<dev.hardrush.admin.AdminFaults.Fault>>();
        faults.add(dev.hardrush.admin.AdminFaults.of(dev.hardrush.round.RoundSession.State.FAILED, "管理写入失败：磁盘已满。", live, "", Optional.empty(), false));
        faults.add(dev.hardrush.admin.AdminFaults.of(dev.hardrush.round.RoundSession.State.OPEN, "", quarantined, "崩溃前尚未形成完整保存点，无法自动续局", Optional.empty(), false));
        faults.add(dev.hardrush.admin.AdminFaults.of(dev.hardrush.round.RoundSession.State.OPEN, "", waiting, "", Optional.of("区块生成超时"), false));
        faults.add(dev.hardrush.admin.AdminFaults.of(dev.hardrush.round.RoundSession.State.RECHECKING, "", quarantined, "", Optional.empty(), false));
        faults.add(dev.hardrush.admin.AdminFaults.of(dev.hardrush.round.RoundSession.State.OPEN, "", quarantined, "", Optional.empty(), true));
        test.assertTrue(faults.stream().allMatch(Optional::isPresent), "Every fault case is recognised");
        test.assertTrue(dev.hardrush.admin.AdminFaults.of(dev.hardrush.round.RoundSession.State.OPEN, "", live, "已从完整保存点恢复本轮",
                Optional.empty(), false).isEmpty(), "A resumed round is not a fault");
        for (var fault : faults) {
            for (var recovery : dev.hardrush.admin.AdminPages.Recovery.values()) {
                for (boolean owner : new boolean[] {true, false}) {
                    dialogs.add(dev.hardrush.admin.AdminPages.main(new dev.hardrush.admin.AdminPages.Main(quarantined, quarantined, fault, "", recovery, owner)));
                }
            }
        }
        var ownerFrozen = labels(dev.hardrush.admin.AdminPages.main(new dev.hardrush.admin.AdminPages.Main(live, live, faults.get(0), "",
                dev.hardrush.admin.AdminPages.Recovery.NONE, true)));
        test.assertTrue(ownerFrozen.containsAll(java.util.List.of("恢复到存档继续本轮…", "放弃本轮，开始新一轮…", "重新核验存储")),
                "A frozen round offers recovery, giving up and a storage recheck: " + ownerFrozen);
        var adminFrozen = labels(dev.hardrush.admin.AdminPages.main(new dev.hardrush.admin.AdminPages.Main(live, live, faults.get(0), "",
                dev.hardrush.admin.AdminPages.Recovery.NONE, false)));
        test.assertTrue(!adminFrozen.contains("恢复到存档继续本轮…") && adminFrozen.contains("重新核验存储"),
                "A level-3 operator can recheck storage but not decide the round: " + adminFrozen);
        test.assertTrue(labels(dev.hardrush.admin.AdminPages.main(new dev.hardrush.admin.AdminPages.Main(waiting, waiting, faults.get(2), "",
                dev.hardrush.admin.AdminPages.Recovery.NONE, false))).contains("重试世界准备"), "A world failure offers a retry");
        long now = System.currentTimeMillis();
        dialogs.add(dev.hardrush.admin.AdminPages.recoverSearching());
        dialogs.add(dev.hardrush.admin.AdminPages.recoverOffer(now - 400_000, 1, UUID.randomUUID().toString(), now));
        dialogs.add(dev.hardrush.admin.AdminPages.recoverUnavailable("没有通过核验的本轮保存点", true));
        dialogs.add(dev.hardrush.admin.AdminPages.recoverRestoring());
        dialogs.add(dev.hardrush.admin.AdminPages.recoverRestored(now - 60_000));
        dialogs.add(dev.hardrush.admin.AdminPages.recoverFailed("世界载入超时", true, true));
        dialogs.add(dev.hardrush.admin.AdminPages.recoverFailed("世界载入超时", false, true));
        dialogs.add(dev.hardrush.admin.AdminPages.giveUp(quarantined));
        dialogs.add(dev.hardrush.admin.AdminPages.abort(live));
        var won = new RoundSnapshot(roundId, 1, 123, 0, rules, RoundPhase.SETTLING, PauseReason.NONE, 5, 0, players, false, true,
                new dev.hardrush.core.round.RoundResult(dev.hardrush.core.round.RoundResult.Kind.COMPLETED, human, "dragon"));
        var audits = java.util.List.of(
                new dev.hardrush.core.record.AdminAudit(UUID.randomUUID(), roundId, "entity:" + human, "REVIVAL_ADJUST", "补发",
                        "round=" + roundId + ",player=" + human + ",revivalCharges=1", "round=" + roundId + ",player=" + human + ",revivalCharges=3", now),
                new dev.hardrush.core.record.AdminAudit(UUID.randomUUID(), roundId, "console:Server", "PAUSE", "管理员操作", "", "", now));
        test.assertTrue(won.timingUncertain() && dev.hardrush.admin.AdminPages.reviewable(won)
                && labels(dev.hardrush.admin.AdminPages.main(main(won, Optional.empty(), true))).contains("复核本轮成绩…")
                && !labels(dev.hardrush.admin.AdminPages.main(main(won, Optional.empty(), false))).contains("复核本轮成绩…"),
                "An owner can confirm a settled clear whose timing is in doubt");
        dialogs.add(dev.hardrush.admin.AdminPages.main(main(won, Optional.empty(), true)));
        var review = dev.hardrush.admin.AdminPages.review(won, audits, actor -> actor.startsWith("console:") ? "控制台" : "Human");
        test.assertTrue(text(review).contains("调整复生图腾（Human 图腾 1→3） · 补发") && text(review).contains("暂停比赛"),
                "The review lists what the operators did: " + text(review));
        dialogs.add(review);
        dialogs.add(dev.hardrush.admin.AdminPages.audit("本轮管理审计", "current", audits, 1, "main", actor -> "Human", live));
        dialogs.add(dev.hardrush.admin.AdminPages.audit("本轮管理审计", "current", java.util.List.of(), 2, "main", actor -> "Human", live));
        // 战绩管理: the list, its filters and seasons, a round's page in each state, and every confirmation.
        var seasons = java.util.List.of(dev.hardrush.core.record.Season.FIRST, new dev.hardrush.core.record.Season(2, 3, now));
        var completed = new RoundResult(RoundResult.Kind.COMPLETED, human, "dragon");
        var valid = history(1, completed, false, true, false);
        var pending = history(2, completed, true, false, false);
        var voided = history(3, completed, false, true, true);
        var aborted = history(4, new RoundResult(RoundResult.Kind.ABORTED, null, "admin"), false, false, false);
        var roster = java.util.List.of(new dev.hardrush.core.record.ParticipantRecord(human, "Human", 0, 60_000_000_000L, 0, 0, 3,
                1_000_000_000L, ParticipantRole.HUMAN_ACTIVE, java.util.Set.of(), null, 0, null, null, 0, null));
        var rows = java.util.List.of(valid, pending, voided, aborted).stream()
                .map(r -> new dev.hardrush.core.record.RoundListing(r, r.effectiveWinner().map(w -> roster.getFirst()))).toList();
        var all = new dev.hardrush.admin.RecordPages.ListState(2, false, 1);
        var listing = dev.hardrush.admin.RecordPages.list(all, seasons, rows);
        test.assertTrue(labels(listing).containsAll(java.util.List.of("第 1 轮", "第 4 轮", "只看待核实", "切换赛季…", "开新赛季…")),
                "The list shows each round, the pending filter, the seasons and a new season: " + labels(listing));
        var pendingOnly = labels(dev.hardrush.admin.RecordPages.list(new dev.hardrush.admin.RecordPages.ListState(2, true, 1), seasons, rows));
        test.assertTrue(pendingOnly.contains("第 2 轮") && !pendingOnly.contains("第 1 轮") && pendingOnly.contains("查看全部"),
                "The pending filter keeps only rounds waiting for review: " + pendingOnly);
        test.assertTrue(!labels(dev.hardrush.admin.RecordPages.list(new dev.hardrush.admin.RecordPages.ListState(1, false, 1),
                java.util.List.of(dev.hardrush.core.record.Season.FIRST), java.util.List.of())).contains("切换赛季…"),
                "A single season needs no season switch");
        dialogs.add(listing);
        dialogs.add(dev.hardrush.admin.RecordPages.list(new dev.hardrush.admin.RecordPages.ListState(2, true, 1), seasons, java.util.List.of()));
        dialogs.add(dev.hardrush.admin.RecordPages.seasons(seasons, 2));
        Function<String, String> actor = a -> "Human";
        var validPage = labels(dev.hardrush.admin.RecordPages.detail(seasons, valid, roster, audits, actor, all));
        test.assertTrue(validPage.containsAll(java.util.List.of("作废成绩…", "修正冠军和用时…")) && !validPage.contains("复核通过")
                && !validPage.contains("恢复成绩…"), "A valid clear can be voided or corrected: " + validPage);
        test.assertTrue(labels(dev.hardrush.admin.RecordPages.detail(seasons, pending, roster, audits, actor, all)).contains("复核通过"),
                "A pending clear can be verified");
        var voidedPage = labels(dev.hardrush.admin.RecordPages.detail(seasons, voided, roster, audits, actor, all));
        test.assertTrue(voidedPage.contains("恢复成绩…") && !voidedPage.contains("作废成绩…") && !voidedPage.contains("修正冠军和用时…"),
                "A voided clear can only be restored: " + voidedPage);
        var abortedPage = labels(dev.hardrush.admin.RecordPages.detail(seasons, aborted, roster, java.util.List.of(), actor, all));
        test.assertTrue(abortedPage.equals(java.util.List.of("返回列表")), "A round nobody cleared has nothing to repair: " + abortedPage);
        for (var round : java.util.List.of(valid, pending, voided, aborted)) {
            dialogs.add(dev.hardrush.admin.RecordPages.detail(seasons, round, roster, audits, actor, all));
        }
        dialogs.add(dev.hardrush.admin.RecordPages.voiding(valid, seasons));
        dialogs.add(dev.hardrush.admin.RecordPages.unvoiding(voided, seasons));
        var correcting = dev.hardrush.admin.RecordPages.correcting(pending, seasons, roster);
        test.assertTrue(labels(correcting).containsAll(java.util.List.of("冠军：Human", "不设冠军")), "Correcting picks the champion: " + labels(correcting));
        dialogs.add(correcting);
        var refused = dev.hardrush.admin.RecordPages.correcting(pending, seasons, roster, "abc", "录像核对");
        test.assertTrue(refused.common().inputs().stream().map(i -> ((net.minecraft.server.dialog.input.TextInput) i.control()).initial())
                .toList().equals(java.util.List.of("abc", "录像核对")), "A refused correction keeps what was typed");
        dialogs.add(refused);
        test.assertTrue(dev.hardrush.admin.RecordPages.detail(seasons, valid, roster, audits, actor, all).common().inputs().isEmpty()
                        && !dev.hardrush.admin.RecordPages.detail(seasons, pending, roster, audits, actor, all).common().inputs().isEmpty(),
                "A round's page asks for a reason only when it offers verification");
        dialogs.add(dev.hardrush.admin.RecordPages.newSeason(seasons, live));
        var confirm = dev.hardrush.admin.RecordPages.confirmSeason(seasons, waiting, "正式开赛");
        test.assertTrue(labels(confirm).contains("确定开始第 3 赛季"), "The second confirmation names the season: " + labels(confirm));
        dialogs.add(confirm);
        for (var dialog : dialogs) {
            test.assertValueEqual(((net.minecraft.server.dialog.MultiActionDialog) dialog).common().afterAction(),
                    net.minecraft.server.dialog.DialogAction.NONE, "The panel stays until the server answers");
        }
        for (var dialog : dialogs) {
            var buffer = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), server.registryAccess());
            var packet = new net.minecraft.network.protocol.common.ClientboundShowDialogPacket(net.minecraft.core.Holder.direct(dialog));
            net.minecraft.network.protocol.common.ClientboundShowDialogPacket.STREAM_CODEC.encode(buffer, packet);
            var decoded = net.minecraft.network.protocol.common.ClientboundShowDialogPacket.STREAM_CODEC.decode(buffer);
            test.assertValueEqual(decoded.dialog().value(), dialog, "The panel dialog round-trips through the packet codec");
        }
        test.succeed();
    }

    private static dev.hardrush.admin.AdminPages.Main main(RoundSnapshot round, Optional<dev.hardrush.admin.AdminFaults.Fault> fault, boolean owner) {
        return new dev.hardrush.admin.AdminPages.Main(round, round, fault, "", dev.hardrush.admin.AdminPages.Recovery.NONE, owner);
    }

    private static dev.hardrush.core.record.RoundHistory history(long sequence, RoundResult result, boolean uncertain, boolean trusted,
            boolean voided) {
        return new dev.hardrush.core.record.RoundHistory(UUID.randomUUID(), sequence, 42, RulesConfig.defaults(), result,
                3_000_000_000_000L, uncertain, trusted, voided ? 2 : 1, java.util.Set.of(), voided, false);
    }

    private static java.util.List<String> labels(net.minecraft.server.dialog.MultiActionDialog dialog) {
        return dialog.actions().stream().map(b -> b.button().label().getString()).toList();
    }

    private static String text(net.minecraft.server.dialog.MultiActionDialog dialog) {
        return dialog.common().body().stream().map(b -> ((net.minecraft.server.dialog.body.PlainMessage) b).contents().getString())
                .reduce("", (a, b) -> a + "\n" + b);
    }

    private static Participant monster(UUID id, String name, Map<UUID, Long> locks) {
        return new Participant(id, name, ParticipantRole.MONSTER_LOBBY, false, false, 0, 0, 1, 0,
                dev.hardrush.core.round.MonsterRole.ZOMBIE, dev.hardrush.core.round.MonsterDimension.OVERWORLD,
                45_000_000_000L, 0, Map.of(), dev.hardrush.core.round.MonsterWallet.EMPTY.credit(10), 0, false,
                dev.hardrush.core.round.HumanThreat.NONE, locks);
    }

    private static CommandSourceStack permission(CommandSourceStack source, int level) {
        return source.withPermission(LevelBasedPermissionSet.forLevel(PermissionLevel.byId(level)));
    }

    private static void parses(GameTestHelper test, CommandDispatcher<CommandSourceStack> dispatcher,
            CommandSourceStack source, String command, boolean expected) {
        var parsed = dispatcher.parse(command, source);
        boolean complete = !parsed.getReader().canRead() && parsed.getContext().getCommand() != null;
        test.assertValueEqual(complete, expected, "Native permission parsing for " + command);
        if (!expected) {
            try {
                dispatcher.execute(parsed);
                test.fail("Permission-denied native command must not execute: " + command);
            } catch (CommandSyntaxException denied) {
                // Brigadier must reject before invoking application code, including the legacy aliases.
            }
        }
    }

    private static int execute(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command) {
        try { return dispatcher.execute(command, source); }
        catch (CommandSyntaxException error) { throw new IllegalStateException("Fixture command failed: " + command, error); }
    }

    private static <T> T query(GameTestHelper test, LinkedBlockingQueue<Runnable> callbacks, CompletableFuture<T> future)
            throws Exception {
        pumpUntil(test, callbacks, future::isDone);
        return future.get();
    }

    private static void pumpUntil(GameTestHelper test, LinkedBlockingQueue<Runnable> callbacks, BooleanSupplier complete)
            throws Exception {
        long started = System.nanoTime();
        while (!complete.getAsBoolean() && System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5)) {
            Runnable callback = callbacks.poll(20, TimeUnit.MILLISECONDS);
            if (callback != null) callback.run();
        }
        test.assertTrue(complete.getAsBoolean(), "Isolated SQLite callbacks complete within the headless test budget");
    }

    /** Synthetic historical completion only; this fixture neither simulates dragon causality nor enters a world. */
    private static UUID seedHistoricalFixture(Path database) throws Exception {
        UUID history = UUID.randomUUID(), player = UUID.randomUUID();
        var rules = RulesConfig.defaults().withMode(GameMode.NORMAL);
        var participant = new Participant(player, "Historical Player", ParticipantRole.HUMAN_ACTIVE,
                false, false, 9_000_000_000L, 0, 1, false);
        var running = new RoundSnapshot(history, 1, 123, 0, rules, RoundPhase.RUNNING, PauseReason.NO_ONLINE_HUMANS,
                9_000_000_000L, 0, Map.of(player, participant), false, false, null);
        var settled = new RoundSnapshot(history, 1, 123, 1, rules, RoundPhase.SETTLING, PauseReason.SETTLED,
                9_000_000_000L, 600_000_000_000L, running.participants(), true, false,
                new RoundResult(RoundResult.Kind.COMPLETED, player, "synthetic historical completion without dragon evidence"));
        var current = new RoundSnapshot(UUID.randomUUID(), 2, 456, 0, rules, RoundPhase.PREPARING,
                PauseReason.SERVER_STOPPED, 0, 0, Map.of(), true, false, null);
        try (var store = new SqliteRoundStore(database, "test")) {
            store.commit(new SnapshotWrite(history, -1, 0, RoundSnapshotCodec.encode(running), UUID.randomUUID(), "ROUND_CREATED"));
            store.commit(new SnapshotWrite(history, 0, 1, RoundSnapshotCodec.encode(settled), UUID.randomUUID(), "FINISH"));
            store.commit(new SnapshotWrite(current.roundId(), -1, 0, RoundSnapshotCodec.encode(current), UUID.randomUUID(), "ROUND_CREATED"));
        }
        return history;
    }

    private static final class RecordingSource implements CommandSource {
        final ArrayList<String> messages = new ArrayList<>();
        @Override public void sendSystemMessage(Component message) { messages.add(message.getString()); }
        @Override public boolean acceptsSuccess() { return true; }
        @Override public boolean acceptsFailure() { return true; }
        @Override public boolean shouldInformAdmins() { return false; }
        String last() { return messages.getLast(); }
        boolean hasTicketAfter(int first) {
            return messages.subList(first, messages.size()).stream().anyMatch(value -> value.contains("/hardrush admin confirm "));
        }
    }
}
